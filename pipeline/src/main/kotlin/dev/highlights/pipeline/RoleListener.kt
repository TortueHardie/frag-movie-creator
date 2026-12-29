package dev.highlights.pipeline

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.HeardRoles
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.serialization.Durations
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Vérifie à l'écoute les noms des pistes d'une capture qui se trompent souvent ([HeardRoles.doubtful]) et note sur chaque
 * piste le rôle qu'elle tient à chaque moment ([dev.highlights.core.model.AudioStream.spans]). Toute autre capture sort telle quelle, sans écoute.
 *
 * [LENGTH] toutes les [EVERY], en stéréo : même réponse sur 890 passages de 896 qu'en écoutant le double, pour une demi-seconde
 * de lecture par passage. Un échange de pistes est ensuite cerné par dichotomie à [PRECISION] près.
 */
class RoleListener(private val ffmpeg: FfmpegService) {
    suspend fun listen(media: MediaInfo): MediaInfo {
        val named = HeardRoles.doubtful(media.audio) ?: return media
        if (media.duration < LENGTH) return media
        val spans = try {
            val starts = starts(media.duration)
            val gate = Semaphore(PARALLELISM)
            val cues = coroutineScope { starts.map { async { gate.withPermit { cues(media, it) } } }.awaitAll() }
            val path = HeardRoles.decode(named, cues)
            val layouts = ArrayList<Pair<Duration, List<AudioRole>>>()
            path.forEachIndexed { i, roles ->
                if (i == 0) layouts += Duration.ZERO to roles
                else if (roles != path[i - 1]) layouts += change(media, starts[i - 1], starts[i], path[i - 1], roles) to roles
            }
            HeardRoles.spans(named, layouts, media.duration)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Vérification des pistes de ${media.path.fileName} impossible, rôles d'après les titres : ${e.message}" }
            return media
        }
        if (spans.all { it.isEmpty() }) {
            log.info { "Pistes de ${media.path.fileName} : noms confirmés à l'écoute" }
            return media
        }
        log.info { "Pistes de ${media.path.fileName} mal nommées : " + media.audio.indices.joinToString { k -> "${media.audio[k].label} = ${spans[k].joinToString(" puis ") { "${it.role} dès ${it.range.start}" }}" } }
        return media.copy(audio = media.audio.mapIndexed { k, s -> s.copy(spans = spans[k]) })
    }

    /** Instant de l'échange de [before] à [after], entre deux passages qui ne s'accordent pas. */
    private suspend fun change(media: MediaInfo, from: Duration, to: Duration, before: List<AudioRole>, after: List<AudioRole>): Duration {
        var low = from
        var high = to
        while (high - low > PRECISION) {
            val middle = low + (high - low) / 2
            val heard = cues(media, middle)
            val gain = HeardRoles.fit(after, heard) - HeardRoles.fit(before, heard)
            // Passage qui n'apprend rien : inutile de chercher plus près, le milieu est la moins mauvaise réponse.
            if (gain == 0.0) return middle
            if (gain > 0) high = middle else low = middle
        }
        return low + (high - low) / 2
    }

    private suspend fun cues(media: MediaInfo, start: Duration): List<HeardRoles.Cue> {
        val count = media.audio.size
        val chains = media.audio.withIndex().joinToString(";") { (i, s) -> "[0:a:${s.audioIndex}]aresample=${HeardRoles.RATE},aformat=sample_fmts=flt:channel_layouts=stereo[s$i]" }
        val merge = (0 until count).joinToString("") { "[s$it]" } + "amerge=inputs=$count[out]"
        var samples = FloatArray(0)
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-ss", Durations.ffmpegSecondsPrecise(start), "-t", Durations.ffmpegSeconds(LENGTH), "-i", media.path.toString(),
                    "-filter_complex", "$chains;$merge", "-map", "[out]", "-vn", "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1",
                ),
                "vérification des pistes audio",
            ),
            StdoutHandler.Binary { input ->
                val bytes = input.readAllBytes()
                samples = FloatArray(bytes.size / 4).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            },
        )
        return HeardRoles.cues(samples, count)
    }

    companion object {
        val LENGTH = 4.seconds
        val EVERY = 40.seconds
        val PRECISION = 5.seconds
        private const val PARALLELISM = 4

        internal fun starts(duration: Duration): List<Duration> =
            generateSequence(Duration.ZERO) { it + EVERY }.takeWhile { it + LENGTH <= duration }.toList()
    }
}
