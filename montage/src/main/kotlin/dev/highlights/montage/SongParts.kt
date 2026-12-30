package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes

private val log = KotlinLogging.logger {}

/** Les quatre pistes d'un morceau séparé (Demucs). */
enum class SongPart(val file: String) { VOCALS("vocals"), DRUMS("drums"), BASS("bass"), OTHER("other") }

/** Un mot chanté ou rappé : instants en secondes, [sure] la confiance de la transcription (0..1). */
data class SungWord(val text: String, val from: Double, val to: Double, val sure: Double)

/** Un morceau séparé : ses pistes (mono, [RATE] Hz) et ses paroles par phrase, vides si rien n'a été transcrit. */
class SongParts(val tracks: Map<SongPart, FloatArray>, val lines: List<List<SungWord>> = emptyList()) {
    companion object {
        const val RATE = 44100
    }
}

/**
 * Morceaux séparés, une fois chacun ([SongSeparation]) : un dossier par morceau, nommé « titre-taille », avec `vocals`,
 * `drums`, `bass`, `other` en FLAC ou WAV et `words.json` (transcription whisper, absente si elle n'a pas été faite).
 */
class SongPartsStore(val dir: Path) {
    fun folderOf(music: Path): Path = dir.resolve("${music.nameWithoutExtension}-${runCatching { music.fileSize() }.getOrDefault(0)}")

    private fun track(folder: Path, part: SongPart): Path? = listOf("flac", "wav").map { folder.resolve("${part.file}.$it") }.firstOrNull { it.isRegularFile() }

    fun has(music: Path): Boolean = folderOf(music).let { f -> SongPart.entries.all { track(f, it) != null } }

    /** Pistes et paroles de [music] ; null si le morceau n'est pas séparé, ou si ses pistes ne se lisent pas. */
    suspend fun load(ffmpeg: FfmpegService, music: Path): SongParts? {
        if (!has(music)) return null
        val folder = folderOf(music)
        return try {
            SongParts(SongPart.entries.associateWith { decode(ffmpeg, track(folder, it)!!) }, words(folder.resolve("words.json")))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn { "Pistes séparées illisibles ($folder), morceau écouté en entier : ${e.message}" }
            null
        }
    }

    private suspend fun decode(ffmpeg: FfmpegService, file: Path): FloatArray {
        var bytes = ByteArray(0)
        ffmpeg.run(
            FfmpegCommand(listOf("-i", file.toString(), "-vn", "-ac", "2", "-ar", "${SongParts.RATE}", "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1"), "piste ${file.fileName}"),
            StdoutHandler.Binary { input -> bytes = input.readBytes() },
        )
        // Mono par moyenne, faite ici : celle de FFmpeg change de niveau selon le format de sortie.
        val stereo = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(stereo.remaining() / 2) { (stereo.get(2 * it) + stereo.get(2 * it + 1)) / 2 }
    }

    @Serializable
    private data class Offsets(val from: Double, val to: Double)

    @Serializable
    private data class Token(val text: String, val offsets: Offsets, val p: Double = 0.0)

    @Serializable
    private data class Segment(val tokens: List<Token> = emptyList())

    @Serializable
    private data class Transcription(val transcription: List<Segment> = emptyList())

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val LETTER = Regex("[\\p{L}\\p{N}_]")

        /** Phrases d'une transcription whisper (`-ojf`), ses morceaux de mots recollés. */
        internal fun words(file: Path): List<List<SungWord>> {
            if (!file.exists()) return emptyList()
            return json.decodeFromString(Transcription.serializer(), String(file.readBytes(), Charsets.UTF_8)).transcription.mapNotNull { segment ->
                val line = mutableListOf<SungWord>()
                for (t in segment.tokens) {
                    if (t.text.startsWith("[_") || t.text.startsWith("<|")) continue
                    val last = line.lastOrNull()
                    if (t.text.startsWith(" ") || last == null) line += SungWord(t.text.trim(), t.offsets.from / 1e3, t.offsets.to / 1e3, t.p)
                    else line[line.lastIndex] = last.copy(text = last.text + t.text, to = t.offsets.to / 1e3, sure = minOf(last.sure, t.p))
                }
                line.filter { LETTER.containsMatchIn(it.text) }.ifEmpty { null }
            }
        }
    }
}
