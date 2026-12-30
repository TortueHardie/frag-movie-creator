package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.CropRegion
import dev.highlights.core.model.KillPicture
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.serialization.Durations
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.isRegularFile
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val log = KotlinLogging.logger {}

/**
 * Voit-on l'ennemi au moment du kill ? Mesure la place que prend son contour coloré autour du réticule ([KillPicture]) :
 * nulle derrière une fumée, un mur ou un flash, faible quand la cible est minuscule. Un quart des kills d'une partie
 * VALORANT ne montrent rien de lisible, et rien ne les empêchait d'ouvrir le montage ou de tomber sur la drop.
 *
 * Chaque pixel compte selon sa distance au réticule : la flamme de l'arme, un viseur rouge, un mur orangé ou l'ultime
 * d'un coéquipier remplissaient la zone sans que l'ennemi y soit. L'image la plus parlante l'emporte, pas la médiane :
 * l'effet d'un skin cache la cible dès qu'elle tombe.
 *
 * Mesuré sur 181 kills de dix enregistrements classés à l'œil, réglé sur cinq et vérifié sur les cinq autres : un kill
 * bien visible y passe devant un kill caché 96 fois sur 100 (86 avec la médiane de toute la zone).
 */
class PictureInspector(private val ffmpeg: FfmpegService, private val cache: InspectionCache? = null) {

    suspend fun inspect(groups: List<KillGroup>, settings: MontageSettings, progress: ProgressReporter = ProgressReporter.NONE): List<KillGroup> {
        val picture = settings.picture
        if (!picture.enabled || groups.isEmpty()) return groups.also { progress.complete() }
        val total = groups.sumOf { it.kills.size }
        val done = AtomicInteger()
        val present = groups.map { it.media.path }.distinct().filter { it.isRegularFile() }.toSet()
        val semaphore = Semaphore(SourceFrames.PARALLELISM)
        val result = coroutineScope {
            groups.map { g ->
                async {
                    if (g.media.path !in present || g.media.video == null) return@async g
                    val traits = g.kills.map { kill ->
                        val share = cache?.picture(g.media, kill, picture) ?: semaphore.withPermit { measure(g.media, kill, picture) }
                            ?.also { cache?.putPicture(g.media, kill, picture, it) }
                        progress.update(done.incrementAndGet().toDouble() / total, tr("progress.kill", "done" to done.get(), "total" to total))
                        g.traitsOf(kill).copy(view = share?.let { view(it, picture) })
                    }
                    KillGrouping.withTraits(g, g.kills, traits, settings.killStyle)
                }
            }.awaitAll()
        }
        cache?.flush()
        progress.complete()
        val views = result.flatMap { g -> g.traits.mapNotNull { it.view } }
        log.info { "Image des kills : ${views.size} regardés, ${views.count { it >= 0.5 }} lisibles, ${views.count { it == 0.0 }} où l'ennemi ne se voit pas" }
        return result
    }

    /** Contour visible (pour mille, voir [outline]) : la plus parlante des images autour du kill ; null si la capture ne se lit pas. */
    private suspend fun measure(media: MediaInfo, kill: Duration, picture: KillPicture): Double? {
        val start = (kill - BEFORE).coerceAtLeast(Duration.ZERO)
        val r = picture.region
        fun n(v: Double) = String.format(Locale.ROOT, "%.4f", v)
        val weights = weights(r, media.video?.let { it.width.toDouble() / it.height } ?: (16.0 / 9))
        val shares = mutableListOf<Double>()
        try {
            ffmpeg.run(
                FfmpegCommand(
                    listOf(
                        "-ss", Durations.ffmpegSecondsPrecise(start), "-t", Durations.ffmpegSeconds(LENGTH), "-i", media.path.toString(), "-an",
                        "-vf", "fps=$FPS,crop=iw*${n(r.width)}:ih*${n(r.height)}:iw*${n(r.x)}:ih*${n(r.y)},scale=$WIDTH:$HEIGHT:flags=area,format=rgb24",
                        "-f", "rawvideo", "pipe:1",
                    ),
                    "lisibilité du kill ${Durations.format(kill)}",
                ),
                StdoutHandler.Binary { input ->
                    val bytes = input.readAllBytes()
                    val size = WIDTH * HEIGHT * 3
                    for (f in 0 until bytes.size / size) shares += outline(bytes, f * size, picture.hue, weights)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Image du kill ${Durations.format(kill)} de ${media.path.fileName} illisible : ${e.message}" }
        }
        return lasting(shares)
    }

    companion object {
        /** Images lues autour du kill : juste avant (la cible debout) et juste après (elle tombe). */
        private val BEFORE = 250.milliseconds
        private val LENGTH = 450.milliseconds
        private const val FPS = 10

        /** Contour (pour mille) au-dessus duquel l'image médiane montre quelque chose. */
        private const val LASTING = 0.1

        /**
         * Contour retenu des images [shares] : la plus parlante, si le rouge s'y voit dans la moitié des images au moins ;
         * zéro sinon. Un ennemi debout reste à l'écran ; une flamme, une fumée rougie ou un éclat n'en teinte qu'une ou deux.
         * Sur les 181 kills : 39 des 43 cachés à zéro au lieu de 34 (26 sur 27 dans les parties jamais vues au réglage),
         * pour 4 des 98 bien visibles au lieu de 3.
         */
        internal fun lasting(shares: List<Double>): Double? {
            if (shares.isEmpty()) return null
            return if (shares.sorted()[shares.size / 2] < LASTING) 0.0 else shares.max()
        }

        /** Zone lue réduite à cette taille : le contour d'un ennemi éloigné y fait encore quelques pixels. */
        private const val WIDTH = 310
        private const val HEIGHT = 340

        /** Couleur franche et assez claire : le contour, pas un mur orangé ou une ombre. */
        private const val MIN_VALUE = 110
        private const val MIN_SATURATION = 0.7

        /** Étendue de la cible autour du réticule (écart type, en hauteurs d'écran) : la même en 16:9 et en 21:9. */
        private const val SPREAD = 0.07

        /** Poids de chaque pixel de la zone [region] lue : en cloche autour du réticule (centre de l'écran), de somme 1. */
        internal fun weights(region: CropRegion, aspect: Double, width: Int = WIDTH, height: Int = HEIGHT): DoubleArray {
            fun bell(d: Double) = exp(-(d / SPREAD) * (d / SPREAD) / 2)
            val xs = DoubleArray(width) { bell((region.x + (it + 0.5) / width * region.width - 0.5) * aspect) }
            val ys = DoubleArray(height) { bell(region.y + (it + 0.5) / height * region.height - 0.5) }
            val sum = xs.sum() * ys.sum()
            return DoubleArray(width * height) { xs[it % width] * ys[it / width] / sum }
        }

        /** Part (pour mille, pondérée par [weights]) des pixels de la couleur du contour, de teinte [hue] à [HUE_TOLERANCE] degrés près. */
        internal fun outline(pixels: ByteArray, from: Int, hue: Double, weights: DoubleArray): Double {
            var share = 0.0
            for (p in weights.indices) {
                val i = from + 3 * p
                val r = pixels[i].toInt() and 0xFF
                val g = pixels[i + 1].toInt() and 0xFF
                val b = pixels[i + 2].toInt() and 0xFF
                val max = maxOf(r, g, b)
                if (max <= MIN_VALUE) continue
                val delta = (max - minOf(r, g, b)).toDouble()
                if (delta <= MIN_SATURATION * max) continue
                val h = 60 * when (max) {
                    r -> (g - b) / delta
                    g -> 2 + (b - r) / delta
                    else -> 4 + (r - g) / delta
                }
                if (abs((h - hue + 540).mod(360.0) - 180) < HUE_TOLERANCE) share += weights[p]
            }
            return share * 1000
        }

        private const val HUE_TOLERANCE = 10.0

        /**
         * Sans les groupes où l'ennemi ne se voit à aucun kill, quand assez d'autres restent : sur 181 kills classés à
         * l'œil, 4 des 98 bien visibles étaient dans ce cas, 39 des 43 cachés. Sinon les moins bons servent, les
         * derniers au classement : un montage trop court vaut moins. Ce que l'utilisateur garde ou marque reste toujours.
         */
        fun withoutHidden(groups: List<KillGroup>, picture: KillPicture): List<KillGroup> {
            if (!picture.enabled || picture.dropHiddenAbove <= 0) return groups
            val kept = groups.filter { g -> g.kept || g.marked || g.traits.isEmpty() || g.traits.any { it.view != 0.0 } }
            return if (kept.size >= picture.dropHiddenAbove) kept else groups
        }

        /** Lisibilité (0 à 1) d'un contour de [share] pour mille, en échelle logarithmique : de 2 à 4 compte autant que de 1 à 2. */
        internal fun view(share: Double, picture: KillPicture): Double =
            if (share <= picture.from) 0.0 else (ln(share / picture.from) / ln(picture.to / picture.from)).coerceIn(0.0, 1.0).let { (it * 100).roundToInt() / 100.0 }
    }
}
