package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.TimeRange
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.serialization.Durations
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Kill attendu dans la vidéo : [at] dans la capture [source], [planned] dans le montage. */
data class ExpectedKill(val clip: Int, val source: Path, val at: Duration, val planned: Duration)

/**
 * Ce que la vidéo rendue montre à l'instant prévu d'un kill. [similarity] : ressemblance (0..1) de l'image du montage avec
 * la meilleure image de la capture autour du kill ; [offset] : retard du kill à l'image sur l'instant prévu (négatif : il
 * est déjà passé), null quand l'image n'est pas celle du kill. [approach]/[aftermath] : le même plan se voit encore
 * [MontageCheck.AROUND] avant et après le kill.
 */
data class ShownKill(val kill: ExpectedKill, val similarity: Double, val offset: Duration?, val approach: Boolean, val aftermath: Boolean) {
    val hidden: Boolean get() = offset == null
    fun off(tolerance: Duration): Boolean = offset != null && offset.absoluteValue > tolerance
}

/**
 * Relit un montage rendu et cherche, à l'instant prévu de chaque kill, l'image de la capture qui s'y trouve vraiment. Le plan
 * et son rapport ne prouvent rien : le 31/12, 24 kills sur 138 n'étaient jamais à l'image (le plan suivant s'ouvrait trop
 * tôt) alors que le rapport les disait tous à l'heure.
 *
 * Comparaison sur un carré au centre de l'image, en gris et à la moyenne près (l'étalonnage ne compte pas), à plusieurs
 * agrandissements et décalages (punch-in, secousse). L'image doit remplir la hauteur, comme en 16:9 et au format source.
 */
class MontageCheck(private val ffmpeg: FfmpegService) {

    suspend fun check(video: Path, fps: Int, kills: List<ExpectedKill>, progress: ProgressReporter = ProgressReporter.NONE): List<ShownKill> {
        val semaphore = Semaphore(SourceFrames.PARALLELISM)
        val done = AtomicInteger()
        return coroutineScope {
            kills.map { k ->
                async {
                    semaphore.withPermit { look(video, fps, k) }.also { progress.update(done.incrementAndGet().toDouble() / kills.size) }
                }
            }.awaitAll()
        }
    }

    private suspend fun look(video: Path, fps: Int, kill: ExpectedKill): ShownKill {
        val index = frameAt(kill.planned, fps)
        val around = (AROUND * fps / 1.seconds).toInt()
        val first = (index - around).coerceAtLeast(0)
        // Une demi-image avant la première : le chargement précis garde les images à partir de là.
        val from = ((first - 0.5) / fps).coerceAtLeast(0.0).seconds
        val shown = SourceFrames.read(ffmpeg, video, TimeRange(from, from + ((index + around - first + 1.0) / fps).seconds), fps, listOf(ZONE), "contrôle montage").single()
        val start = (kill.at - SEARCH).coerceAtLeast(Duration.ZERO)
        val source = SourceFrames.read(ffmpeg, kill.source, TimeRange(start, kill.at + SEARCH), SOURCE_FPS, listOf(ZONE), "contrôle capture").single()
        val patches = source.map(PictureMatch::prepare)
        val frame = (index / fps.toDouble()).seconds
        fun expected(at: Duration) = ((kill.at + at - kill.planned - start) / 1.seconds * SOURCE_FPS)
        val best = shown.getOrNull(index - first)?.let { PictureMatch.best(it, patches, expected(frame)) }
        fun sameShot(i: Int): Boolean = shown.getOrNull(i - first)?.let { image ->
            val near = expected((i / fps.toDouble()).seconds)
            PictureMatch.best(image, patches, near)?.let { it.similarity >= SAME && abs(it.index - near) <= SAME_SHOT * SOURCE_FPS } ?: false
        } ?: false
        val offset = best?.takeIf { it.similarity >= SAME }?.let { kill.at - (start + (it.index / SOURCE_FPS.toDouble()).seconds) + (frame - kill.planned) }
        return ShownKill(kill, best?.similarity ?: 0.0, offset, index >= around && sameShot(index - around), sameShot(index + around))
    }

    /** Image du montage à l'instant prévu (à gauche) et image de la capture au kill (à droite), pour en juger à l'œil. */
    suspend fun picture(video: Path, fps: Int, kill: ExpectedKill, target: Path) {
        val at = (frameAt(kill.planned, fps) - 0.5).coerceAtLeast(0.0) / fps
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-ss", Durations.ffmpegSecondsPrecise(at.seconds), "-i", video.toString(),
                    "-ss", Durations.ffmpegSecondsPrecise(kill.at), "-i", kill.source.toString(),
                    "-filter_complex", "[0:v]scale=-2:480[a];[1:v]scale=-2:480[b];[a][b]hstack[out]",
                    "-map", "[out]", "-frames:v", "1", "-update", "1", "-y", target.toString(),
                ),
                "image de contrôle",
            ),
        )
    }

    companion object {
        /** Avant et après le kill, l'instant où le même plan doit encore se voir. */
        val AROUND = 80.milliseconds

        /** Recherche dans la capture autour du kill. */
        private val SEARCH = 500.milliseconds
        private const val SOURCE_FPS = 60

        /**
         * Ressemblance au-dessous de laquelle l'image n'est pas celle du kill. Mesuré le 31/12 sur deux montages (221 kills) :
         * 0,99 sur les bonnes images (0,93 au pire, étalonnage fort sur une image rouge), 0,50 au plus sur un autre plan.
         */
        const val SAME = 0.90

        /** Écart (s) au-delà duquel une image du même endroit n'est plus celle du plan attendu. */
        private const val SAME_SHOT = 0.2

        private val ZONE = FrameZoneSpec("crop=trunc(ih*0.62):trunc(ih*0.62),scale=${PictureMatch.SIDE}:${PictureMatch.SIDE}:flags=area", PictureMatch.SIDE, PictureMatch.SIDE)

        /** Première image du montage à l'instant [at] ou après lui. */
        fun frameAt(at: Duration, fps: Int): Int = ceil(at / 1.seconds * fps - 1e-3).toInt().coerceAtLeast(0)
    }
}

/** Ressemblance de petites images grises, insensible à la luminosité, au contraste, à un léger zoom et à un léger décalage. */
internal object PictureMatch {
    /** Côté des images lues. */
    const val SIDE = 128

    /** Côté des images comparées, et marge laissée au décalage de part et d'autre. */
    private const val SIZE = 48
    private const val MARGIN = 4
    private val ZOOMS = listOf(1.0, 1.04, 1.08, 1.12, 1.17, 1.22, 1.28, 1.35, 1.45)

    /** Deux images presque aussi ressemblantes (plan immobile) : la plus proche de l'instant attendu l'emporte. */
    private const val TIE = 0.001

    data class Match(val index: Int, val similarity: Double)

    /** Les agrandissements d'une image de la capture, prêts à comparer. */
    fun prepare(image: ByteArray): List<FloatArray> = ZOOMS.map { normalized(shrink(image, it), 0, 0) }

    /** L'image de [candidates] la plus ressemblante à [image] ; [expected] départage un plan immobile. */
    fun best(image: ByteArray, candidates: List<List<FloatArray>>, expected: Double): Match? {
        val small = shrink(image, 1.0)
        val shifts = (-MARGIN..MARGIN step 2).flatMap { dy -> (-MARGIN..MARGIN step 2).map { dx -> normalized(small, dx, dy) } }
        val all = candidates.mapIndexed { i, zooms -> Match(i, zooms.maxOf { z -> shifts.maxOf { s -> dot(s, z) } }) }
        val top = all.maxOfOrNull { it.similarity } ?: return null
        return all.filter { it.similarity >= top - TIE }.minBy { abs(it.index - expected) }
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum.toDouble()
    }

    /** Centre de l'image agrandi [zoom] fois, ramené à [SIZE] (chaque point est la moyenne de 3x3 lectures). */
    private fun shrink(image: ByteArray, zoom: Double): FloatArray {
        val span = SIDE / zoom
        val origin = (SIDE - span) / 2
        val step = span / (SIZE * 3)
        val at = IntArray(SIZE * 3) { (origin + (it + 0.5) * step).toInt().coerceIn(0, SIDE - 1) }
        return FloatArray(SIZE * SIZE) { p ->
            var sum = 0
            for (y in 0 until 3) for (x in 0 until 3) sum += image[at[p / SIZE * 3 + y] * SIDE + at[p % SIZE * 3 + x]].toInt() and 0xFF
            sum / 9f
        }
    }

    /** Partie de [image] sans la marge, décalée de ([dx], [dy]), de moyenne nulle et de norme 1 (image unie : zéros). */
    private fun normalized(image: FloatArray, dx: Int, dy: Int): FloatArray {
        val side = SIZE - 2 * MARGIN
        val out = FloatArray(side * side) { p -> image[(MARGIN + dy + p / side) * SIZE + MARGIN + dx + p % side] }
        val mean = out.average().toFloat()
        var norm = 0f
        for (i in out.indices) { out[i] -= mean; norm += out[i] * out[i] }
        val n = sqrt(norm)
        if (n > 1e-3f) for (i in out.indices) out[i] /= n else out.fill(0f)
        return out
    }
}
