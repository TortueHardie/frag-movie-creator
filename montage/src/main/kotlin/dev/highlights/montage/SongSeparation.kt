package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

private val log = KotlinLogging.logger {}

/** Le programme et le modèle whisper qui lisent les paroles d'un morceau. */
data class LyricsReader(val cli: Path, val model: Path)

/**
 * Sépare un morceau en pistes la première fois qu'un montage s'en sert, et range le résultat dans [store] : les montages
 * suivants le relisent. Les paroles demandent whisper ([LyricsReader]) ; sans lui, le morceau est séparé sans elles, et elles
 * s'ajoutent d'elles-mêmes le jour où il est là.
 */
class SongSeparation(
    private val ffmpeg: FfmpegService,
    private val store: SongPartsStore,
    private val open: (Path) -> PartSplitter = { SongSplitter(it) },
) {
    /** Un morceau à la fois : la séparation prend déjà la moitié du processeur, et deux plans peuvent demander le même. */
    private val turn = Mutex()

    /** Morceaux dont la séparation ou les paroles ont échoué : pas retentés avant le prochain lancement. */
    private val failed = ConcurrentHashMap.newKeySet<Path>()

    /** Reste-t-il quelque chose à écouter dans [music] ? */
    fun needed(music: Path, model: Path?, lyrics: LyricsReader?): Boolean =
        music !in failed && (if (store.has(music)) lyrics != null && !words(music).exists() else model != null)

    private fun words(music: Path) = store.folderOf(music).resolve(WORDS)

    /**
     * Prépare [music]. [progress] : part faite. Un échec est noté et n'arrête pas le montage, qui se fait alors sans les
     * pistes (ou sans les paroles) ; une annulation, si.
     */
    suspend fun prepare(music: Path, model: Path?, lyrics: LyricsReader?, progress: (Double) -> Unit) = turn.withLock {
        if (!needed(music, model, lyrics)) return@withLock
        val share = if (store.has(music)) 0.0 else if (lyrics == null) 1.0 else SPLIT_SHARE
        try {
            if (!store.has(music)) separate(music, model!!) { progress(it * share) }
            if (lyrics != null) read(music, lyrics) { progress(share + it * (1 - share)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed.add(music)
            log.warn(e) { "Morceau « ${music.name} » non séparé ou paroles non lues : montage sans" }
        } catch (e: OutOfMemoryError) {
            failed.add(music)
            log.warn(e) { "Mémoire épuisée en séparant « ${music.name} » : montage sans" }
        }
    }

    private suspend fun separate(music: Path, model: Path, progress: (Double) -> Unit) = withContext(Dispatchers.Default) {
        val song = decode(music)
        require(song.size >= SongParts.RATE) { "morceau vide ou illisible" }
        require(song.size <= LONGEST) { "morceau de plus de ${LONGEST / SongParts.RATE / 60} minutes" }
        val folder = store.folderOf(music)
        // Un dossier à moitié écrit passerait pour un morceau séparé : il n'est nommé qu'une fois complet.
        val work = folder.resolveSibling(folder.name + ".partiel").createDirectories()
        try {
            val files = SongPart.entries.associateWith { work.resolve("${it.file}.pcm") }
            val outputs = files.mapValues { BufferedOutputStream(Files.newOutputStream(it.value), 1 shl 16) }
            val job = currentCoroutineContext()
            try {
                val splitter = open(model)
                try {
                    splitter.split(song, { job.ensureActive(); progress(it) }) { parts -> for ((part, sound) in parts) outputs.getValue(part).pcm(sound) }
                } finally {
                    (splitter as? AutoCloseable)?.close()
                }
            } finally {
                outputs.values.forEach { it.close() }
            }
            for ((part, pcm) in files) {
                ffmpeg.run(FfmpegCommand(listOf("-v", "error", "-y", "-f", "s16le", "-ar", "${SongParts.RATE}", "-ac", "2", "-i", "$pcm", work.resolve("${part.file}.flac").toString()), "piste ${part.file}"))
                pcm.deleteIfExists()
            }
            Files.move(work, folder, StandardCopyOption.ATOMIC_MOVE)
            log.info { "Morceau séparé en pistes : $folder" }
        } finally {
            clear(work)
        }
    }

    private suspend fun decode(music: Path): Stereo {
        var song = Stereo(FloatArray(0), FloatArray(0))
        ffmpeg.run(
            FfmpegCommand(listOf("-i", "$music", "-vn", "-ac", "2", "-ar", "${SongParts.RATE}", "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1"), "morceau ${music.name}"),
            StdoutHandler.Binary { input -> song = stereo(input) },
        )
        return song
    }

    /** Morceaux de 5 à 11 s coupés dans les creux : sur un morceau entier, whisper perd le fil des paroles. */
    private suspend fun read(music: Path, lyrics: LyricsReader, progress: (Double) -> Unit) = withContext(Dispatchers.IO) {
        val folder = store.folderOf(music)
        val work = folder.resolve("paroles.partiel").createDirectories()
        try {
            var voice = ShortArray(0)
            val source = listOf("flac", "wav").map { folder.resolve("${SongPart.VOCALS.file}.$it") }.first { it.exists() }
            ffmpeg.run(
                FfmpegCommand(listOf("-i", "$source", "-ac", "1", "-ar", "$VOICE_RATE", "-f", "s16le", "-acodec", "pcm_s16le", "pipe:1"), "voix ${music.name}"),
                StdoutHandler.Binary { input -> voice = input.readBytes().let { b -> ShortArray(b.size / 2).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) } } },
            )
            val pieces = pieces(voice).mapIndexed { i, (from, to) ->
                val file = work.resolve("%03d.wav".format(i))
                Files.newOutputStream(file).use { it.write(wav(voice.copyOfRange(from, to))) }
                from.toDouble() / VOICE_RATE to file
            }
            if (pieces.isNotEmpty()) whisper(lyrics, pieces.map { it.second }, work, progress)
            val said = pieces.flatMap { (start, file) -> shifted(file.resolveSibling("${file.name}.json").readBytes(), start) }
            val ready = folder.resolve("$WORDS.partiel")
            ready.writeText(JsonObject(mapOf("transcription" to JsonArray(said))).toString())
            Files.move(ready, folder.resolve(WORDS), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            clear(work)
        }
    }

    private suspend fun whisper(lyrics: LyricsReader, files: List<Path>, work: Path, progress: (Double) -> Unit) {
        val journal = work.resolve("whisper.log")
        val command = listOf("${lyrics.cli}", "-m", "${lyrics.model}", "-l", "auto", "-t", "${SongSplitter.threads()}", "-ac", "$CONTEXT", "-ojf", "-sns", "-mc", "0") + files.map { "$it" }
        val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(journal.toFile()).start()
        try {
            while (process.isAlive) {
                progress(files.count { it.resolveSibling("${it.name}.json").exists() }.toDouble() / files.size)
                delay(POLL)
            }
        } finally {
            // Annulé : attendre sa fin, sinon Windows garde ses fichiers ouverts et le dossier ne s'efface pas.
            if (process.isAlive) process.destroyForcibly().waitFor()
        }
        if (process.exitValue() != 0) throw IOException("whisper-cli a échoué (code ${process.exitValue()}) : ${String(journal.readBytes()).lines().filter { it.isNotBlank() }.takeLast(3).joinToString(" | ")}")
    }

    /** Efface un dossier de travail : des fichiers seulement, tous écrits ici. */
    private fun clear(work: Path) {
        if (!work.exists()) return
        runCatching { Files.list(work).use { it.toList() }.forEach { it.deleteIfExists() }; work.deleteIfExists() }
            .onFailure { log.warn { "Dossier de travail non effacé ($work) : ${it.message}" } }
    }

    companion object {
        private const val WORDS = "words.json"
        private const val VOICE_RATE = 16000

        /** Au-delà (mix, album d'un bloc), la séparation prendrait des dizaines de minutes et trop de mémoire. */
        private const val LONGEST = 12 * 60 * SongParts.RATE

        /** Part du temps prise par la séparation quand les paroles suivent. */
        private const val SPLIT_SHARE = 0.4
        /**
         * Fenêtre d'écoute de whisper : 768 pas de 20 ms, 15 s au lieu de 30, assez pour des morceaux de 11 s. Mesuré sur
         * quatre passages de « Bleed It Out » (large-v3, processeur) : 33 s au lieu de 54, paroles au moins aussi justes.
         */
        private const val CONTEXT = 768
        private val POLL = 300.milliseconds
        private val json = Json { ignoreUnknownKeys = true }

        private fun OutputStream.pcm(sound: Stereo) {
            val bytes = ByteBuffer.allocate(sound.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until sound.size) {
                bytes.putShort(short(sound.left[i]))
                bytes.putShort(short(sound.right[i]))
            }
            write(bytes.array())
        }

        private fun short(x: Float): Short = (x * 32768f).roundToInt().coerceIn(-32768, 32767).toShort()

        /** Son stéréo f32 lu au fil de l'eau : les octets d'un morceau entier, gardés à côté, doubleraient la mémoire. */
        internal fun stereo(input: InputStream): Stereo {
            var left = FloatArray(1 shl 20)
            var right = FloatArray(1 shl 20)
            var size = 0
            val bytes = ByteArray(1 shl 16)
            val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            while (true) {
                val frames = input.readNBytes(bytes, 0, bytes.size) / 8
                if (frames == 0) break
                if (size + frames > left.size) {
                    left = left.copyOf(left.size + left.size / 2)
                    right = right.copyOf(left.size)
                }
                for (i in 0 until frames) {
                    left[size + i] = floats.get(2 * i)
                    right[size + i] = floats.get(2 * i + 1)
                }
                size += frames
            }
            return Stereo(left.copyOf(size), right.copyOf(size))
        }

        /** Morceaux de [voice] (16 kHz) à transcrire, coupés aux instants les plus calmes ; ceux sans voix sont écartés. */
        internal fun pieces(voice: ShortArray): List<Pair<Int, Int>> {
            val step = VOICE_RATE / 100
            val span = VOICE_RATE / 20
            if (voice.size <= span) return emptyList()
            val level = DoubleArray((voice.size - span - 1) / step + 1) { k ->
                var sum = 0.0
                for (i in k * step until k * step + span) sum += voice[i].toDouble() * voice[i]
                sqrt(sum / span)
            }
            val cuts = mutableListOf(0)
            while (cuts.last() + 11 * VOICE_RATE < voice.size) {
                val from = cuts.last() / step + 500
                val to = minOf(cuts.last() / step + 1100, level.size)
                cuts += (from until to).minBy { level[it] } * step + span / 2
            }
            cuts += voice.size
            val floor = SongSignal.quantile(level, 0.95) * 0.15
            return cuts.zipWithNext().filter { (a, b) ->
                val window = (a / step until minOf(b / step, level.size))
                window.count { level[it] > floor } > 0.1 * maxOf(1, window.count())
            }
        }

        private fun wav(samples: ShortArray): ByteArray {
            val data = samples.size * 2
            val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            b.putInt(VOICE_RATE).putInt(VOICE_RATE * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data)
            for (s in samples) b.putShort(s)
            return b.array()
        }

        /** Segments d'une transcription, leurs jetons décalés de [start] secondes. Un jeton peut couper un caractère : remplacé. */
        internal fun shifted(transcription: ByteArray, start: Double): List<JsonElement> =
            json.parseToJsonElement(String(transcription, Charsets.UTF_8)).jsonObject["transcription"]?.jsonArray.orEmpty().map { segment ->
                val tokens = segment.jsonObject["tokens"]?.jsonArray.orEmpty().map { token ->
                    val offsets = token.jsonObject.getValue("offsets").jsonObject.mapValues { JsonPrimitive(it.value.jsonPrimitive.double + start * 1000) }
                    JsonObject(token.jsonObject + ("offsets" to JsonObject(offsets)))
                }
                JsonObject(segment.jsonObject + ("tokens" to JsonArray(tokens)))
            }
    }
}
