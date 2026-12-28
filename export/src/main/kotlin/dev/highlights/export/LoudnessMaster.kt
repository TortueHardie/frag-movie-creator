package dev.highlights.export

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import java.util.Locale
import kotlin.math.abs

private val log = KotlinLogging.logger {}

/** Volume mesuré d'un son : sonie intégrée (LUFS) et crête vraie (dBTP). */
data class Loudness(val lufs: Double, val peakDb: Double)

/**
 * Mise au niveau du son d'une vidéo finie, en deux temps : mesurer, puis corriger d'un seul gain, un limiteur tenant les
 * crêtes. `loudnorm` en une passe devine le volume à mesure qu'il lit : sur 6 montages de décembre 2026, visés à
 * -14 LUFS, il rendait de -12,0 à -12,6 LUFS, crêtes au-dessus de -1,5 dBTP. Un gain fixe garde aussi l'écart voulu
 * entre l'intro et la drop, que la correction en continu réduisait.
 */
object LoudnessMaster {
    /** Codec du son intermédiaire, sans perte : l'AAC n'est encodé qu'une fois, après la mise au niveau. */
    val INTERMEDIATE_AUDIO = listOf("-c:a", "flac", "-strict", "-2")

    /** Crête du limiteur : l'AAC la dépasse un peu en réencodant, la vidéo reste sous -1,5 dBTP. */
    private const val LIMIT_DB = -2.5

    /** Écart de volume qu'on ne corrige plus : inaudible. */
    private const val TOLERANCE = 0.2

    /** Mesures reprises après le limiteur, qui baisse un peu le volume quand il travaille. */
    private const val PASSES = 6

    /** En dessous, c'est du silence : le monter ne ferait que du souffle. */
    private const val SILENCE_LUFS = -50.0

    private const val MAX_GAIN_DB = 30.0

    /**
     * Écrit [output] : la vidéo de [input] recopiée telle quelle, son son amené à [target] LUFS puis encodé en AAC à
     * [bitrate]. [input] n'est pas modifié. Rend le volume mesuré après correction.
     */
    suspend fun apply(ffmpeg: FfmpegService, input: Path, output: Path, target: Double, bitrate: String): Loudness {
        val raw = measure(ffmpeg, input)
        var gain = if (raw.lufs <= SILENCE_LUFS) 0.0 else (target - raw.lufs).coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB)
        var result = measure(ffmpeg, input, chain(gain))
        var tried = gain
        var last = result
        var pass = 1
        while (pass < PASSES && raw.lufs > SILENCE_LUFS && abs(result.lufs - target) > TOLERANCE) {
            tried = (tried + target - last.lufs).coerceIn(-MAX_GAIN_DB, MAX_GAIN_DB)
            last = measure(ffmpeg, input, chain(tried))
            // Pousser un son fait de coups brefs finit par l'écraser et le baisser : le meilleur essai, pas le dernier.
            if (abs(last.lufs - target) >= abs(result.lufs - target)) break
            gain = tried
            result = last
            pass++
        }
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-i", input.toString(), "-map", "0:v", "-map", "0:a", "-c:v", "copy", "-af", chain(gain),
                    "-c:a", "aac", "-b:a", bitrate, "-ar", "48000", "-movflags", "+faststart", "-y", output.toString(),
                ),
                "mise au niveau du son",
            ),
        )
        log.info { "Son mis au niveau : ${f(raw.lufs)} LUFS, crête ${f(raw.peakDb)} dBTP -> ${f(result.lufs)} LUFS, crête ${f(result.peakDb)} dBTP (gain ${f(gain)} dB)" }
        return result
    }

    /** Limiteur à 192 kHz : il voit les crêtes entre les échantillons, que la lecture reconstruit. */
    internal fun chain(gainDb: Double): String {
        val limit = String.format(Locale.ROOT, "%.4f", Math.pow(10.0, LIMIT_DB / 20))
        return "volume=${f(gainDb)}dB,aresample=192000,alimiter=limit=$limit:attack=2:release=60:level=false,aresample=48000"
    }

    /** Volume de la première piste son de [file], passée d'abord par [filters]. */
    suspend fun measure(ffmpeg: FfmpegService, file: Path, filters: String? = null): Loudness {
        val lines = mutableListOf<String>()
        ffmpeg.run(
            FfmpegCommand(
                listOf("-i", file.toString(), "-map", "0:a:0", "-af", listOfNotNull(filters, "ebur128=peak=true:framelog=quiet").joinToString(","), "-f", "null", "-"),
                "mesure du volume",
            ),
            StdoutHandler.Discard,
            onStderrLine = { lines += it },
        )
        return parse(lines)
    }

    /** Résumé du filtre `ebur128` ; silence (aucune crête) : -70 LUFS. */
    internal fun parse(lines: List<String>): Loudness {
        fun last(pattern: Regex) = lines.lastOrNull { pattern.containsMatchIn(it) }?.let { pattern.find(it)!!.groupValues[1].toDoubleOrNull() }
        return Loudness(last(INTEGRATED) ?: -70.0, last(PEAK) ?: -99.0)
    }

    private val INTEGRATED = Regex("""^\s*I:\s*(-?[0-9.]+) LUFS""")
    private val PEAK = Regex("""^\s*Peak:\s*(-?[0-9.]+) dBFS""")

    private fun f(v: Double) = String.format(Locale.ROOT, "%.2f", v)
}
