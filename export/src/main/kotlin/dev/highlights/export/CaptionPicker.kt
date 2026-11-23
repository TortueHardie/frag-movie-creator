package dev.highlights.export

import dev.highlights.core.model.CaptionPick
import dev.highlights.core.model.TimeRange
import dev.highlights.editing.story.Captions
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val log = KotlinLogging.logger {}

/** Une phrase candidate au sous-titre : numéro, instant dans la capture, qui parle, texte. */
data class PickLine(val id: Int, val at: Duration, val who: String, val text: String, val loud: Boolean = false)

/** Un événement du jeu montré au modèle (kill, mort…) pour juger ce qui est lié à l'action. */
data class PickEvent(val at: Duration, val kind: String)

/** Choix fait : numéros gardés, raison de chacun, et qui a choisi. */
@Serializable
data class PickResult(val kept: List<Int>, val reasons: Map<Int, String>, val source: String, val seconds: Double = 0.0)

/**
 * Choisit les répliques à sous-titrer, comme un monteur de vidéos YouTube : blagues, réactions, annonces qui paient,
 * phrases liées à l'action, et pas toute la conversation (choix du joueur, 23/11 : « seulement ce qui est drôle ou qui
 * compte »). Un modèle de langue local ([CaptionPick.model], Qwen 2.5 7B Instruct en GGUF par défaut) lit la
 * transcription avec les événements du jeu, via le programme `llama-completion` de llama.cpp : tout reste sur la
 * machine. Sa réponse est contrainte par un schéma JSON (numéros et raisons) et gardée en cache : le même export ne le
 * relance pas. Sans programme, sans modèle, en échec ou trop long : une règle simple choisit ([byRule]).
 */
class CaptionPicker {
    suspend fun pick(lines: List<PickLine>, events: List<PickEvent>, max: Int, settings: CaptionPick, emphasis: List<String>, workDir: Path, cacheDir: Path?): PickResult {
        if (lines.isEmpty() || max <= 0) return PickResult(emptyList(), emptyMap(), "none")
        val cli = settings.cli?.let { Path.of(it) }?.takeIf { it.isRegularFile() }
        val model = settings.model?.let { Path.of(it) }?.takeIf { it.isRegularFile() }
        if (settings.enabled && cli != null && model != null) {
            val started = TimeSource.Monotonic.markNow()
            try {
                val prompt = prompt(lines, events, max)
                val schema = schema(max)
                val key = digest(listOf(VERSION, model.name, model.fileSize(), prompt, schema).joinToString("|"))
                val cached = (cacheDir ?: workDir).resolve("pick_$key.json")
                val answer = if (cached.exists()) cached.readText() else run(cli, model, prompt, schema, settings, workDir, key).also {
                    cached.parent.createDirectories(); cached.writeText(it)
                }
                val parsed = parse(answer, lines.map { it.id }.toSet(), max)
                return parsed.copy(source = "model:${model.name}", seconds = started.elapsedNow().inWholeMilliseconds / 1000.0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn(e) { "Choix des répliques par le modèle de langue impossible, règle simple à la place : ${e.message}" }
            }
        } else if (settings.enabled) {
            log.info { "Pas de modèle de langue (programme : ${settings.cli ?: "absent"}, modèle : ${settings.model}) : répliques choisies par la règle simple" }
        }
        return byRule(lines, events, max, emphasis)
    }

    private suspend fun run(cli: Path, model: Path, prompt: String, schema: String, settings: CaptionPick, workDir: Path, key: String): String {
        workDir.createDirectories()
        val promptFile = workDir.resolve("pick_$key.prompt.txt")
        val schemaFile = workDir.resolve("pick_$key.schema.json")
        val out = workDir.resolve("pick_$key.out.txt")
        val err = workDir.resolve("pick_$key.log")
        promptFile.writeText(prompt)
        schemaFile.writeText(schema)
        try {
            // Sur la carte graphique d'abord ; un pilote ou une mémoire qui refuse : sur le processeur seul.
            val layers = if (settings.gpuLayers > 0) listOf(settings.gpuLayers, 0) else listOf(0)
            var last: Exception? = null
            for (gpu in layers) {
                try {
                    return runOnce(arguments(cli, model, promptFile, schemaFile, gpu, contextFor(prompt)), out, err, settings.timeout)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn { "llama-completion en échec (couches sur la carte graphique : $gpu) : ${e.message}" }
                    last = e
                }
            }
            throw last ?: IOException("llama-completion en échec")
        } finally {
            promptFile.deleteIfExists(); schemaFile.deleteIfExists(); out.deleteIfExists(); err.deleteIfExists()
        }
    }

    private suspend fun runOnce(args: List<String>, out: Path, err: Path, timeout: Duration): String {
        out.deleteIfExists()
        val process = ProcessBuilder(args).redirectOutput(out.toFile()).redirectError(err.toFile()).start()
        try {
            val finished = runInterruptible(Dispatchers.IO) { process.waitFor(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS) }
            if (!finished) throw IOException("llama-completion trop long (plus de $timeout)")
            val code = process.exitValue()
            if (code != 0) {
                val tail = runCatching { err.readText().lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" | ") }.getOrDefault("")
                throw IOException("llama-completion a échoué (code $code) : $tail")
            }
            return out.readText()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    companion object {
        /** À incrémenter si la consigne change : les choix en cache sont alors refaits. */
        const val VERSION = 2

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** Événements du jeu montrés au modèle, avec leur sens en clair. */
        val EVENT_WORDS = mapOf(
            "kill" to "ME killed an enemy", "headshot" to "ME got a headshot", "death" to "ME died", "ace" to "ME got an ACE",
            "clutch" to "ME won a clutch", "assist" to "ME got an assist", "round-won" to "round won", "round-lost" to "round lost",
            "ally-death" to "a teammate died", "knock" to "ME knocked an enemy", "elimination" to "ME eliminated an enemy",
        )

        /** Au plus une réplique par [every] de vidéo, au moins une. */
        fun maxLines(video: Duration, every: Duration): Int = maxOf(1, ceil(video / every).toInt())

        fun arguments(cli: Path, model: Path, prompt: Path, schema: Path, gpuLayers: Int, context: Int): List<String> = listOf(
            cli.toString(), "-m", model.toString(), "-f", prompt.toString(), "--json-schema-file", schema.toString(),
            "-n", "1024", "--temp", "0", "-s", "1", "-c", context.toString(), "-ngl", gpuLayers.toString(),
            "-no-cnv", "--no-display-prompt", "--no-warmup",
        )

        /** Contexte du modèle : la consigne (≈ 3 caractères par jeton) et la réponse, sans réserver plus que nécessaire. */
        fun contextFor(prompt: String): Int = (prompt.length / 3 + 1536).coerceIn(4096, 32768)

        /**
         * Consigne au format ChatML (Qwen 2.5) : le rôle de monteur, ce qui mérite un sous-titre et ce qui n'en mérite
         * pas, puis la transcription numérotée, entrecoupée des événements du jeu. En anglais pour le modèle ; les
         * répliques restent dans leur langue.
         */
        fun prompt(lines: List<PickLine>, events: List<PickEvent>, max: Int): String {
            val system = """
                You edit gaming highlight videos like the best French YouTube montages (SMII7I style). In those videos only a few
                lines of the voice chat get a subtitle, the ones that make the viewer laugh or that matter:
                - jokes, banter, friendly insults, absurd or self-mocking remarks;
                - strong reactions: hype, shouting, surprise, despair right after a death;
                - a callout that pays off right away, or a line tied to what happens on screen (a kill, a death, a clutch).
                Never pick: plain position or economy callouts, strategy explanations, half sentences, lines you do not
                understand, lines that only make sense with the ones around them. The transcript is automatic and has
                recognition errors: never pick a line whose words do not make sense together.
                Fewer is better: picking nothing is fine. Do not fill the quota with weak lines.
            """.trimIndent()
            val rows = (lines.map { it.at to "${it.id} [${clock(it.at)}] ${it.who}${if (it.loud) " (shouting)" else ""}: ${it.text}" } +
                events.mapNotNull { e -> EVENT_WORDS[e.kind]?.let { e.at to "   [${clock(e.at)}] ($it)" } })
                .sortedBy { it.first }.joinToString("\n") { it.second }
            // La transcription est insérée après trimIndent : ses lignes ne sont pas indentées.
            val head = """
                ME is the player who recorded the video; FRIEND 1, FRIEND 2... are teammates on voice chat (FRIEND = not recognized).
                Lines in parentheses are game events, not speech.
            """.trimIndent()
            val ask = """
                List at most $max lines by number, best first. Score each from 1 to 10 (10: any YouTube editor would subtitle
                it, 7: clearly worth it, 5 or less: ordinary talk) and give a short reason in English (a few words).
                Only list lines that score 7 or more.
            """.trimIndent()
            val user = "$head\n\n$rows\n\n$ask"
            return "<|im_start|>system\n$system<|im_end|>\n<|im_start|>user\n$user<|im_end|>\n<|im_start|>assistant\n"
        }

        /** Instant lisible pour le modèle : « 3:41 ». */
        private fun clock(at: Duration): String = "%d:%02d".format(at.inWholeSeconds / 60, at.inWholeSeconds % 60)

        /** Réponse attendue : `{"keep": [{"id": 12, "score": 8, "why": "…"}]}`, au plus [max] éléments. */
        fun schema(max: Int): String =
            """{"type":"object","properties":{"keep":{"type":"array","maxItems":$max,"items":{"type":"object","properties":{"id":{"type":"integer"},"score":{"type":"integer"},"why":{"type":"string"}},"required":["id","score","why"]}}},"required":["keep"]}"""

        /** Numéros gardés de la réponse du modèle : seulement des numéros proposés, chacun une fois, au plus [max]. */
        fun parse(answer: String, ids: Set<Int>, max: Int): PickResult {
            val from = answer.indexOf('{')
            val to = answer.lastIndexOf('}')
            if (from < 0 || to <= from) throw IOException("réponse sans JSON : ${answer.take(200)}")
            val keep = json.parseToJsonElement(answer.substring(from, to + 1)).jsonObject["keep"]?.jsonArray.orEmpty()
            val kept = linkedMapOf<Int, String>()
            for (item in keep) {
                val o = item.jsonObject
                val id = o["id"]?.jsonPrimitive?.int ?: continue
                if (id !in ids || id in kept || kept.size >= max) continue
                // Le modèle note parfois sous le seuil qu'on lui a donné : ces répliques-là ne passent pas.
                val score = o["score"]?.jsonPrimitive?.int
                if (score != null && score < MIN_SCORE) continue
                kept[id] = o["why"]?.jsonPrimitive?.content.orEmpty().trim()
            }
            return PickResult(kept.keys.sorted(), kept, "model")
        }

        /** Note minimale (sur 10) d'une réplique gardée. */
        const val MIN_SCORE = 7

        /** Phrase dite à moins de ça d'un événement du jeu : liée à l'action. */
        val NEAR_EVENT = 4.seconds

        /**
         * Règle simple, sans modèle : une phrase criée (3), un mot fort (2, [emphasis]), dite près d'un kill, d'une mort,
         * d'un ace ou d'un clutch (2) ; un mot seul ou une longue phrase perd un point. Gardées : 2 points ou plus, les
         * meilleures d'abord, au plus [max].
         */
        fun byRule(lines: List<PickLine>, events: List<PickEvent>, max: Int, emphasis: List<String>): PickResult {
            val strong = events.filter { it.kind in setOf("kill", "death", "ace", "clutch", "headshot") }
            val scored = lines.map { l ->
                val words = l.text.split(' ').filter { it.isNotBlank() }
                var score = 0
                val why = mutableListOf<String>()
                if (l.loud) { score += 3; why += "shouted" }
                if (Captions.emphasized(words, emphasis).any { it }) { score += 2; why += "strong word" }
                if (strong.any { (it.at - l.at).absoluteValue <= NEAR_EVENT }) { score += 2; why += "near a game event" }
                if (words.size < 2 || words.size > 12) score -= 1
                Triple(l, score, why.joinToString(", "))
            }.filter { it.second >= 2 }.sortedByDescending { it.second }.take(max)
            return PickResult(scored.map { it.first.id }.sorted(), scored.associate { it.first.id to it.third }, "rule")
        }

        private fun digest(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

        /** Instant d'une phrase dans un plan : visible si elle commence dans l'un des [ranges]. */
        fun visible(at: Duration, ranges: List<TimeRange>): Boolean = ranges.any { at >= it.start && at < it.end }
    }
}
