package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.ColorBoost
import dev.highlights.core.serialization.Durations
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/** Image d'un plan au kill : part de pixels sombres ([dark]) et saturation moyenne des autres ([saturation]), de 0 à 1. */
data class Tone(val dark: Double, val saturation: Double)

/**
 * Couleurs réglées plan par plan. Le même renfort partout (saturation 1,2, contraste 1,12) rendait les ombres de
 * VALORANT toutes noires et ses murs orange fluo : ses images ont déjà 0,33 à 0,40 de saturation et 13 à 17 % de
 * pixels sombres, jusqu'à 27 % sur un plan (trois parties de novembre et décembre 2026).
 */
class ClipTones(private val ffmpeg: FfmpegService) {
    /** Gardées d'un format et d'un aperçu à l'autre. */
    private val known = ConcurrentHashMap<Pair<Path, Duration>, Tone>()

    /** Mesure de chaque plan, dans l'ordre ; null pour un plan illisible (il garde les couleurs du réglage). */
    suspend fun measure(plan: MontagePlan): List<Tone?> {
        val colors = plan.settings.colors
        if (!colors.enabled || !colors.adapt) return emptyList()
        val semaphore = Semaphore(SourceFrames.PARALLELISM)
        return coroutineScope {
            plan.clips.map { c ->
                val file = c.group.media.path
                val at = if (c.showcase) c.start + (c.end - c.start) / 2 else c.anchor
                async { known[file to at] ?: semaphore.withPermit { read(file, at) }?.also { known[file to at] = it } }
            }.awaitAll()
        }
    }

    private suspend fun read(file: Path, at: Duration): Tone? {
        var tone: Tone? = null
        try {
            ffmpeg.run(
                FfmpegCommand(
                    listOf(
                        "-ss", Durations.ffmpegSecondsPrecise(at), "-i", file.toString(), "-an", "-frames:v", "1",
                        "-vf", "scale=$WIDTH:$HEIGHT:flags=area,format=rgb24", "-f", "rawvideo", "pipe:1",
                    ),
                    "couleurs du plan ${Durations.format(at)}",
                ),
                StdoutHandler.Binary { input -> tone = of(input.readAllBytes()) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Couleurs du plan ${Durations.format(at)} de ${file.fileName} non mesurées : ${e.message}" }
        }
        return tone
    }

    companion object {
        private const val WIDTH = 96
        private const val HEIGHT = 40

        /** Luminance (0 à 255) sous laquelle un pixel est une ombre que le contraste rendrait noire. */
        private const val SHADOW = 40

        /** Ombres et saturation à partir desquelles le renfort baisse, et où il n'en reste que le minimum. */
        private const val DARK_FROM = 0.08
        private const val DARK_TO = 0.30
        private const val VIVID_FROM = 0.25
        private const val VIVID_TO = 0.50

        /** Part du renfort gardée sur l'image la plus sombre, ou la plus vive. */
        private const val KEPT = 0.25

        /** Éclaircissement d'un plan très sombre, à la place de l'assombrissement du réglage. */
        private const val LIFT = 0.02

        internal fun of(rgb: ByteArray): Tone? {
            val n = rgb.size / 3
            if (n == 0) return null
            var dark = 0
            var saturation = 0.0
            var colored = 0
            for (i in 0 until n) {
                val r = rgb[3 * i].toInt() and 0xFF
                val g = rgb[3 * i + 1].toInt() and 0xFF
                val b = rgb[3 * i + 2].toInt() and 0xFF
                if (0.3 * r + 0.59 * g + 0.11 * b < SHADOW) dark++
                val max = maxOf(r, g, b)
                if (max > SHADOW) {
                    saturation += (max - minOf(r, g, b)).toDouble() / max
                    colored++
                }
            }
            return Tone(dark.toDouble() / n, if (colored == 0) 0.0 else saturation / colored)
        }

        /** [colors] réglées pour une image [tone] : moins de contraste dans le sombre, moins de couleur dans le vif. */
        fun adapt(colors: ColorBoost, tone: Tone?): ColorBoost {
            if (tone == null || !colors.enabled || !colors.adapt) return colors
            fun share(v: Double, from: Double, to: Double) = ((v - from) / (to - from)).coerceIn(0.0, 1.0)
            val dark = share(tone.dark, DARK_FROM, DARK_TO)
            val vivid = share(tone.saturation, VIVID_FROM, VIVID_TO)
            fun keep(value: Double, neutral: Double, t: Double) = if (value <= neutral) value else neutral + (value - neutral) * (1 - (1 - KEPT) * t)
            return colors.copy(
                contrast = keep(colors.contrast, 1.0, dark),
                brightness = if (colors.brightness < 0) colors.brightness * (1 - dark) + LIFT * dark else colors.brightness,
                saturation = keep(colors.saturation, 1.0, vivid),
                vibrance = keep(colors.vibrance, 0.0, vivid),
            )
        }
    }
}
