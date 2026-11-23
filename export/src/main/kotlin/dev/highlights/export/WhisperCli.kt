package dev.highlights.export

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.CaptionSettings
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText

/**
 * Transcription par le programme `whisper-cli` de whisper.cpp, là où le filtre `whisper` de FFmpeg ne règle rien :
 * amorce avec le vocabulaire du jeu ([CaptionSettings.vocabulary]), recherche en faisceau ([CaptionSettings.beamSize]),
 * détection de la voix ([CaptionSettings.vadModel]) et coupe des sous-titres entre deux mots (`-sow`, le filtre coupe au
 * milieu : « il y / a un trap »). Mesuré sur une capture VALORANT de 37 s (micro + Discord) : voir
 * `output/revue/sous-titres-precis/LOG.md`. Le programme livré par whisper.cpp pour Windows tourne sur le processeur :
 * plus lent que le filtre (GPU), d'où le cache des transcriptions.
 *
 * Rend les segments dans le format du filtre (`{"start":ms,"end":ms,"text":…}` par ligne), lu par `Captions.parse`.
 */
class WhisperCli(private val ffmpeg: FfmpegService) {
    suspend fun transcribe(
        cli: Path,
        media: MediaInfo,
        range: TimeRange,
        audio: Int,
        settings: CaptionSettings,
        model: Path,
        vad: Path?,
        workDir: Path,
        key: String,
    ): List<String> {
        val wav = workDir.resolve("whisper_$key.wav")
        val base = workDir.resolve("whisper_$key")
        val json = workDir.resolve("whisper_$key.json")
        val log = workDir.resolve("whisper_$key.log")
        try {
            ffmpeg.run(
                FfmpegCommand(
                    listOf(
                        "-v", "error", "-y",
                        "-ss", Durations.ffmpegSecondsPrecise(range.start), "-t", Durations.ffmpegSeconds(range.length),
                        "-i", media.path.toString(), "-map", "0:a:$audio", "-vn", "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le",
                        wav.toString(),
                    ),
                    "audio à transcrire ${media.path.fileName} $range",
                ),
            )
            json.deleteIfExists()
            val process = ProcessBuilder(arguments(cli, wav, base, settings, model, vad))
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start()
            val code = try {
                runInterruptible(Dispatchers.IO) { process.waitFor() }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            if (code != 0 || !json.exists()) {
                val tail = runCatching { log.readText().lines().filter { it.isNotBlank() }.takeLast(5).joinToString(" | ") }.getOrDefault("")
                throw IOException("whisper-cli a échoué (code $code) : $tail")
            }
            // Lu octet par octet : en JSON complet, un jeton peut ne porter que la moitié d'un « é » (UTF-8 coupé).
            return segments(String(json.readBytes(), Charsets.ISO_8859_1), latin1 = true)
        } finally {
            wav.deleteIfExists()
            json.deleteIfExists()
            log.deleteIfExists()
        }
    }

    companion object {
        /** Longueur maximale de l'amorce : whisper n'en garde que 224 jetons (~ 600 caractères de mots courts). */
        const val MAX_PROMPT = 600

        private val json = Json { ignoreUnknownKeys = true }

        fun arguments(cli: Path, wav: Path, base: Path, settings: CaptionSettings, model: Path, vad: Path?): List<String> = buildList {
            add(cli.toString())
            addAll(listOf("-m", model.toString(), "-l", settings.language, "-f", wav.toString()))
            addAll(listOf("-t", threads().toString()))
            addAll(listOf("-bs", settings.beamSize.toString(), "-bo", settings.beamSize.toString()))
            // Mot à mot : segments entiers et un instant par jeton (JSON complet), sans la détection de la voix de
            // whisper-cli, dont les instants par jeton restent ceux de l'audio raccourci (build 1.7.5 : « Ils » rendu à
            // 2,15 s pour un segment qui commence à 3,01 s). Sinon : morceaux de maxChars caractères coupés entre deux mots.
            if (settings.wordByWord) {
                addAll(listOf("-ojf", "-of", base.toString(), "-np"))
            } else {
                addAll(listOf("-ml", settings.maxChars.toString(), "-sow"))
                addAll(listOf("-oj", "-of", base.toString(), "-np"))
            }
            if (!settings.useGpu) add("-ng")
            prompt(settings.vocabulary)?.let { addAll(listOf("--prompt", it)) }
            if (vad != null && !settings.wordByWord) addAll(listOf("--vad", "-vm", vad.toString()))
        }

        /** Le processeur entier, sans dépasser 16 fils : au-delà, whisper.cpp ne va plus plus vite. */
        private fun threads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 16)

        /**
         * Amorce : les mots attendus, séparés par des virgules, comme une phrase déjà entendue. Whisper la prend pour le
         * début de la conversation et écrit « Cypher » quand il entend /saɪfɚ/. Tronquée à [MAX_PROMPT], entre deux mots.
         */
        fun prompt(vocabulary: List<String>): String? {
            val words = vocabulary.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            if (words.isEmpty()) return null
            val text = StringBuilder()
            for (w in words) {
                val next = if (text.isEmpty()) w else ", $w"
                if (text.length + next.length + 1 > MAX_PROMPT) break
                text.append(next)
            }
            return "$text."
        }

        /**
         * Segments du JSON de `whisper-cli -oj` (`transcription[].offsets.from/to`, en ms) au format du filtre de FFmpeg.
         * Avec `-ojf`, chaque segment porte aussi ses mots datés (`words`), assemblés depuis les jetons ([words]).
         * [latin1] : [text] a été lu octet par octet (un caractère par octet), les chaînes sont redécodées en UTF-8.
         */
        fun segments(text: String, latin1: Boolean = false): List<String> {
            fun decode(s: String) = if (latin1) String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) else s
            return json.parseToJsonElement(text).jsonObject["transcription"]?.jsonArray.orEmpty().mapNotNull { seg ->
                val obj = seg.jsonObject
                val offsets = obj["offsets"]?.jsonObject ?: return@mapNotNull null
                val from = offsets["from"]?.jsonPrimitive?.long ?: return@mapNotNull null
                val to = offsets["to"]?.jsonPrimitive?.long ?: return@mapNotNull null
                val words = decode(obj["text"]?.jsonPrimitive?.content.orEmpty()).trim()
                val tokens = obj["tokens"]?.jsonArray?.mapNotNull { t ->
                    val o = t.jsonObject
                    val tt = o["text"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    val off = o["offsets"]?.jsonObject ?: return@mapNotNull null
                    Token(if (latin1) tt.toByteArray(Charsets.ISO_8859_1) else tt.toByteArray(Charsets.UTF_8), off["from"]?.jsonPrimitive?.long ?: return@mapNotNull null, off["to"]?.jsonPrimitive?.long ?: return@mapNotNull null)
                }
                buildJsonObject {
                    put("start", from); put("end", to); put("text", words)
                    if (tokens != null) {
                        put("words", JsonArray(words(tokens).map { w -> buildJsonObject { put("start", w.start); put("end", w.end); put("text", w.text) } }))
                    }
                }.toString()
            }
        }

        /** Jeton de whisper : ses octets (un caractère accentué peut tomber à cheval sur deux jetons) et ses instants, en ms. */
        class Token(val bytes: ByteArray, val from: Long, val to: Long)

        class TimedWord(val start: Long, val end: Long, val text: String)

        /**
         * Mots des jetons : un jeton qui commence par une espace ouvre un mot, les autres complètent le précédent
         * (« jou » + « é »), la ponctuation seule (« ! », « , ») s'accroche au mot d'avant sans allonger sa durée. Les
         * jetons spéciaux (« [_BEG_] », « [_TT_106] ») sautent. Le tiret seul que whisper met devant une autre voix est
         * gardé comme mot « - » : les phrases s'y coupent ([dev.highlights.editing.story.CaptionWords.sentences]).
         */
        fun words(tokens: List<Token>): List<TimedWord> {
            class Building(var bytes: ByteArray, val start: Long, var end: Long)
            val out = mutableListOf<Building>()
            for (t in tokens) {
                val raw = String(t.bytes, Charsets.ISO_8859_1)
                if (raw.startsWith("[_")) continue
                val visible = raw.trim()
                if (visible.isEmpty()) continue
                val punctuation = visible.none { it.isLetterOrDigit() || it.code >= 0x80 } && visible != "-"
                val last = out.lastOrNull()
                if (raw.startsWith(" ") && !punctuation || last == null) {
                    out += Building(t.bytes, t.from, maxOf(t.from, t.to))
                } else {
                    last.bytes += t.bytes
                    if (!punctuation) last.end = maxOf(last.end, t.to)
                }
            }
            return out.map { TimedWord(it.start, it.end, String(it.bytes, Charsets.UTF_8).trim()) }.filter { it.text.isNotEmpty() }
        }
    }
}
