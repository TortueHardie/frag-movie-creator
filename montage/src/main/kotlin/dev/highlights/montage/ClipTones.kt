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
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sign
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/** Image d'un plan au kill : part de pixels sombres ([dark]) et saturation moyenne des autres ([saturation]), de 0 à 1. */
data class Tone(val dark: Double, val saturation: Double)

/** Image réduite d'un plan au kill ([rgb], trois octets par pixel) et sa mesure. */
class Look(val rgb: ByteArray, val tone: Tone)

/** Ce que l'oeil compare d'un plan à l'autre : lumière moyenne ([luma]) et force des couleurs ([vivid]), de 0 à 1. */
data class Level(val luma: Double, val vivid: Double)

/**
 * Couleurs réglées plan par plan. Le même renfort partout (saturation 1,2, contraste 1,12) rendait les ombres de
 * VALORANT toutes noires et ses murs orange fluo : ses images ont déjà 0,33 à 0,40 de saturation et 13 à 17 % de
 * pixels sombres, jusqu'à 27 % sur un plan (trois parties de novembre et décembre 2026).
 *
 * Puis rapprochées de celles des plans voisins ([match]) : réglé seul, chaque plan gardait la lumière de son coin de
 * carte, du simple au double d'un plan au suivant, et l'image sautait à la coupe (jugé le 29/12).
 */
class ClipTones(private val ffmpeg: FfmpegService) {
    /** Gardées d'un format et d'un aperçu à l'autre. */
    private val known = ConcurrentHashMap<Pair<Path, Duration>, Look>()

    /** Couleurs de chaque plan, dans l'ordre ; un plan illisible garde celles du réglage. Vide : le réglage partout. */
    suspend fun grades(plan: MontagePlan): List<ColorBoost> {
        val colors = plan.settings.colors
        if (!colors.enabled || (!colors.adapt && colors.match == 0.0)) return emptyList()
        return match(colors, looks(plan))
    }

    private suspend fun looks(plan: MontagePlan): List<Look?> {
        val semaphore = Semaphore(SourceFrames.PARALLELISM)
        return coroutineScope {
            plan.clips.map { c ->
                val file = c.group.media.path
                val at = if (c.showcase) c.start + (c.end - c.start) / 2 else c.anchor
                async { known[file to at] ?: semaphore.withPermit { read(file, at) }?.also { known[file to at] = it } }
            }.awaitAll()
        }
    }

    private suspend fun read(file: Path, at: Duration): Look? {
        var look: Look? = null
        try {
            ffmpeg.run(
                FfmpegCommand(
                    listOf(
                        "-ss", Durations.ffmpegSecondsPrecise(at), "-i", file.toString(), "-an", "-frames:v", "1",
                        "-vf", "scale=$WIDTH:$HEIGHT:flags=area,format=rgb24", "-f", "rawvideo", "pipe:1",
                    ),
                    "couleurs du plan ${Durations.format(at)}",
                ),
                StdoutHandler.Binary { input -> look = input.readAllBytes().let { rgb -> of(rgb)?.let { Look(rgb, it) } } },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Couleurs du plan ${Durations.format(at)} de ${file.fileName} non mesurées : ${e.message}" }
        }
        return look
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

        /**
         * Poids d'un plan et de ses voisins, à 1, 2 et 3 plans, dans le niveau visé. Un plan sombre entre deux clairs vise
         * alors le même niveau qu'eux, mais une partie sombre du montage reste plus sombre qu'une partie claire.
         */
        private val NEAR = doubleArrayOf(4.0, 3.0, 2.0, 1.0)

        /** Bornes des corrections : au-delà, une ombre éclaircie devient grise et bruitée, un mur vif devient fluo. */
        private val GAMMA = 0.7..1.6
        /** Large : `eq` éclaircit la luminance sans toucher à la chrominance, un plan éclairci pâlit et il faut la suivre. */
        private val SATURATION = 0.6..2.0

        /** Bissections, au millième des bornes. */
        private const val STEPS = 12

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

        /**
         * Couleurs de chaque plan de [looks] : réglées sur son image ([adapt]), puis sa lumière (tons moyens, sans boucher
         * les noirs ni brûler les blancs) et la force de ses couleurs rapprochées de celles de ses voisins ([NEAR]), de
         * [ColorBoost.match]. La teinte n'est pas touchée : un skin et un mur gardent leur couleur d'un plan à l'autre.
         */
        fun match(colors: ColorBoost, looks: List<Look?>): List<ColorBoost> {
            val own = looks.map { adapt(colors, it?.tone) }
            if (!colors.enabled || colors.match == 0.0) return own
            val levels = looks.mapIndexed { i, look -> look?.let { level(it.rgb, own[i]) } }
            fun near(i: Int, of: (Level) -> Double): Double {
                var sum = 0.0
                var weight = 0.0
                for (j in maxOf(0, i - NEAR.lastIndex)..minOf(looks.lastIndex, i + NEAR.lastIndex)) {
                    val w = NEAR[abs(i - j)]
                    sum += w * of(levels[j] ?: continue)
                    weight += w
                }
                return sum / weight
            }
            return own.mapIndexed { i, c ->
                val look = looks[i] ?: return@mapIndexed c
                val level = levels[i]!!
                // La lumière se compare en rapports : de 40 à 80 saute autant que de 80 à 160.
                val luma = exp(ln(level.luma + 1e-3) * (1 - colors.match) + near(i) { ln(it.luma + 1e-3) } * colors.match)
                val vivid = level.vivid * (1 - colors.match) + near(i) { it.vivid } * colors.match
                val lit = c.copy(gamma = solve(GAMMA) { level(look.rgb, c.copy(gamma = it)).luma < luma })
                lit.copy(saturation = solve(SATURATION) { level(look.rgb, lit.copy(saturation = it)).vivid < vivid })
            }
        }

        /** Valeur de [range] où [low] cesse d'être vrai (ou la borne la plus proche). */
        private fun solve(range: ClosedFloatingPointRange<Double>, low: (Double) -> Boolean): Double {
            var a = range.start
            var b = range.endInclusive
            repeat(STEPS) {
                val m = (a + b) / 2
                if (low(m)) a = m else b = m
            }
            return (a + b) / 2
        }

        /**
         * Niveau de l'image [rgb] une fois [c] appliquées : mêmes calculs que les filtres `vibrance` et `eq` de FFmpeg (la
         * table `lut` et le vignettage n'y sont pas). Force des couleurs : écart entre la composante la plus forte et la plus
         * faible, rapporté à la plus forte, sur toute l'image ; les ombres, sans couleur à l'oeil, comptent peu.
         */
        internal fun level(rgb: ByteArray, c: ColorBoost): Level {
            val n = rgb.size / 3
            var light = 0.0
            var spread = 0.0
            var top = 0.0
            for (i in 0 until n) {
                var r = (rgb[3 * i].toInt() and 0xFF) / 255.0
                var g = (rgb[3 * i + 1].toInt() and 0xFF) / 255.0
                var b = (rgb[3 * i + 2].toInt() and 0xFF) / 255.0
                // vibrance : les poids par défaut du filtre sont ceux-ci, rouge et bleu dans cet ordre.
                val grey = 0.072186 * r + 0.715158 * g + 0.212656 * b
                val k = 1 + c.vibrance * (1 - sign(c.vibrance) * (maxOf(r, g, b) - minOf(r, g, b)))
                r = (grey + (r - grey) * k).coerceIn(0.0, 1.0)
                g = (grey + (g - grey) * k).coerceIn(0.0, 1.0)
                b = (grey + (b - grey) * k).coerceIn(0.0, 1.0)
                // eq : contraste, luminosité puis gamma sur la luminance (16 à 235), saturation sur la chrominance.
                val y = 0.2126 * r + 0.7152 * g + 0.0722 * b
                val u = (b - y) * c.saturation
                val v = (r - y) * c.saturation
                val code = (c.contrast * ((16 + 219 * y) / 255 - 0.5) + 0.5 + c.brightness).coerceIn(0.0, 1.0).pow(1 / c.gamma)
                val y2 = (code * 255 - 16) / 219
                r = (y2 + v).coerceIn(0.0, 1.0)
                b = (y2 + u).coerceIn(0.0, 1.0)
                g = (y2 - (0.2126 * v + 0.0722 * u) / 0.7152).coerceIn(0.0, 1.0)
                light += y2.coerceIn(0.0, 1.0)
                val max = maxOf(r, g, b)
                spread += max - minOf(r, g, b)
                top += max
            }
            return Level(if (n == 0) 0.0 else light / n, if (top == 0.0) 0.0 else spread / top)
        }
    }
}
