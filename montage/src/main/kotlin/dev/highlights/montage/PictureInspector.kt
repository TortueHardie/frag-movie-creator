package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.KillPicture
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.serialization.Durations
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale
import kotlin.io.path.isRegularFile
import kotlin.math.abs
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
 * Mesuré sur 55 kills de la partie du 12/12 classés à l'œil (30 lisibles, 25 non) : un kill lisible a plus de contour
 * qu'un kill illisible 92 fois sur 100. La luminosité et le détail de l'image ne les séparaient pas (47 et 53).
 */
class PictureInspector(private val ffmpeg: FfmpegService, private val cache: InspectionCache? = null) {

    suspend fun inspect(groups: List<KillGroup>, settings: MontageSettings): List<KillGroup> {
        val picture = settings.picture
        if (!picture.enabled || groups.isEmpty()) return groups
        val present = groups.map { it.media.path }.distinct().filter { it.isRegularFile() }.toSet()
        val semaphore = Semaphore(SourceFrames.PARALLELISM)
        val result = coroutineScope {
            groups.map { g ->
                async {
                    if (g.media.path !in present || g.media.video == null) return@async g
                    val traits = g.kills.map { kill ->
                        val share = cache?.picture(g.media, kill, picture) ?: semaphore.withPermit { measure(g.media, kill, picture) }
                            ?.also { cache?.putPicture(g.media, kill, picture, it) }
                        g.traitsOf(kill).copy(view = share?.let { view(it, picture) })
                    }
                    MontagePlanner.withTraits(g, g.kills, traits, settings.killStyle)
                }
            }.awaitAll()
        }
        cache?.flush()
        val views = result.flatMap { g -> g.traits.mapNotNull { it.view } }
        log.info { "Image des kills : ${views.size} regardés, ${views.count { it >= 0.5 }} lisibles, ${views.count { it == 0.0 }} où l'ennemi ne se voit pas" }
        return result
    }

    /** Contour visible (pour mille de la zone) : médiane des images autour du kill ; null si la capture ne se lit pas. */
    private suspend fun measure(media: MediaInfo, kill: Duration, picture: KillPicture): Double? {
        val start = (kill - BEFORE).coerceAtLeast(Duration.ZERO)
        val r = picture.region
        fun n(v: Double) = String.format(Locale.ROOT, "%.4f", v)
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
                    for (f in 0 until bytes.size / size) shares += outline(bytes, f * size, size, picture.hue)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Image du kill ${Durations.format(kill)} de ${media.path.fileName} illisible : ${e.message}" }
        }
        return shares.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
    }

    companion object {
        /** Images lues autour du kill : juste avant (la cible debout) et juste après (elle tombe). */
        private val BEFORE = 250.milliseconds
        private val LENGTH = 450.milliseconds
        private const val FPS = 10

        /** Zone lue réduite à cette taille : le contour d'un ennemi éloigné y fait encore quelques pixels. */
        private const val WIDTH = 310
        private const val HEIGHT = 340

        /** Couleur franche et assez claire : le contour, pas un mur orangé ou une ombre. */
        private const val MIN_VALUE = 110
        private const val MIN_SATURATION = 0.6

        /** Part (pour mille) des pixels de la couleur du contour, de teinte [hue] à [HUE_TOLERANCE] degrés près. */
        internal fun outline(pixels: ByteArray, from: Int, size: Int, hue: Double): Double {
            var count = 0
            for (i in from until from + size step 3) {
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
                if (abs((h - hue + 540).mod(360.0) - 180) < HUE_TOLERANCE) count++
            }
            return count * 3000.0 / size
        }

        private const val HUE_TOLERANCE = 13.0

        /**
         * Sans les groupes où l'ennemi ne se voit à aucun kill, quand assez d'autres restent : sur 55 kills classés à
         * l'œil, aucun des 30 lisibles n'était dans ce cas, 14 des 25 autres si. Sinon les moins bons servent, les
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
