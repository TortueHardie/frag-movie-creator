package dev.highlights.export

import dev.highlights.core.model.CaptionSettings
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldEndWith
import io.kotest.matchers.string.shouldStartWith
import kotlin.io.path.Path
import kotlin.io.path.deleteIfExists
import kotlin.io.path.writeText

class WhisperCliTest : FunSpec({
    test("amorce : mots du vocabulaire séparés par des virgules, sans doublon, tronquée entre deux mots") {
        WhisperCli.prompt(listOf("Cypher", " Sova ", "", "Cypher")) shouldBe "Cypher, Sova."
        WhisperCli.prompt(emptyList()) shouldBe null
        val long = WhisperCli.prompt(List(400) { "mot$it" })!!
        long.length shouldBeLessThanOrEqual WhisperCli.MAX_PROMPT
        long shouldStartWith "mot0, mot1"
        long shouldEndWith "."
    }

    test("avancement lu dans le journal de whisper-cli (-pp) : la dernière valeur, rien avant la première") {
        val log = kotlin.io.path.createTempFile("whisper", ".log")
        try {
            log.writeText("whisper_init: chargement\n")
            WhisperCli.lastProgress(log) shouldBe null
            log.writeText("whisper_print_progress_callback: progress =   5%\nwhisper_print_progress_callback: progress =  81%\n")
            WhisperCli.lastProgress(log) shouldBe 0.81
            WhisperCli.arguments(Path("whisper-cli.exe"), Path("a.wav"), Path("a"), CaptionSettings(), Path("m.bin"), null) shouldContain "-pp"
        } finally {
            log.deleteIfExists()
        }
    }

    test("segments du JSON de whisper-cli rendus au format du filtre de FFmpeg") {
        val json = """
            {"systeminfo":"x","transcription":[
              {"timestamps":{"from":"00:00:00,000","to":"00:00:01,200"},"offsets":{"from":0,"to":1200},"text":" Y'a Cypher,"},
              {"timestamps":{"from":"00:00:01,200","to":"00:00:02,000"},"offsets":{"from":1200,"to":2000},"text":" là."}
            ]}
        """.trimIndent()
        WhisperCli.segments(json) shouldBe listOf(
            """{"start":0,"end":1200,"text":"Y'a Cypher,"}""",
            """{"start":1200,"end":2000,"text":"là."}""",
        )
    }

    test("long extrait : sans le texte d'avant en contexte (-mc 0), contre les boucles ; court : contexte gardé") {
        val settings = CaptionSettings()
        WhisperCli.arguments(Path("w.exe"), Path("a.wav"), Path("a"), settings, Path("m.bin"), null, noContext = true) shouldContainInOrder listOf("-mc", "0")
        WhisperCli.arguments(Path("w.exe"), Path("a.wav"), Path("a"), settings, Path("m.bin"), null) shouldNotContain "-mc"
    }

    test("arguments par morceaux : faisceau, amorce, coupe entre deux mots, VAD seulement avec son modèle") {
        val settings = CaptionSettings(beamSize = 5, vocabulary = listOf("Cypher"), maxChars = 18, language = "fr", wordByWord = false)
        val args = WhisperCli.arguments(Path("whisper-cli.exe"), Path("a.wav"), Path("sortie"), settings, Path("m.bin"), Path("vad.bin"))
        args shouldContainInOrder listOf("-bs", "5")
        args shouldContainInOrder listOf("-ml", "18", "-sow")
        args shouldContainInOrder listOf("--prompt", "Cypher.")
        args shouldContainInOrder listOf("--vad", "-vm", Path("vad.bin").toString())
        args shouldContainInOrder listOf("-l", "fr")
        val plain = WhisperCli.arguments(Path("whisper-cli.exe"), Path("a.wav"), Path("sortie"), CaptionSettings(wordByWord = false), Path("m.bin"), null)
        plain shouldNotContain "--vad"
        plain shouldNotContain "--prompt"
        plain shouldContain "-oj"
    }

    test("arguments mot à mot : phrases entières, JSON complet, sans la VAD de whisper-cli (instants par mot faux avec elle)") {
        val args = WhisperCli.arguments(Path("whisper-cli.exe"), Path("a.wav"), Path("sortie"), CaptionSettings(), Path("m.bin"), Path("vad.bin"))
        args shouldContain "-ojf"
        args shouldNotContain "-ml"
        args shouldNotContain "-sow"
        args shouldNotContain "--vad"
    }

    test("mots des jetons : accent coupé entre deux jetons, ponctuation accrochée, jetons spéciaux ignorés, tiret d'une autre voix") {
        fun t(text: String, from: Long, to: Long) = WhisperCli.Companion.Token(text.toByteArray(Charsets.UTF_8), from, to)
        val e = "é".toByteArray(Charsets.UTF_8)
        val tokens = listOf(
            t("[_BEG_]", 0, 0), t(" -", 0, 0), t(" Bien", 820, 1000),
            WhisperCli.Companion.Token(" jou".toByteArray() + e.copyOf(1), 1000, 1500), WhisperCli.Companion.Token(e.copyOfRange(1, 2), 1500, 1760),
            t(" !", 1760, 3000), t(" -", 3340, 3340), t("Ok", 3440, 3600), t(" T", 4000, 4100), t("-", 4100, 4150), t("Row", 4150, 4400),
            t("[_TT_106]", 4400, 4400),
        )
        WhisperCli.words(tokens).map { Triple(it.text, it.start, it.end) } shouldBe listOf(
            Triple("-", 0L, 0L), Triple("Bien", 820L, 1000L), Triple("joué !", 1000L, 1760L), Triple("-Ok", 3340L, 3600L), Triple("T-Row", 4000L, 4400L),
        )
    }

    test("segments du JSON complet : mots datés et texte redécodé en UTF-8 depuis les octets") {
        val raw = """{"transcription":[{"offsets":{"from":0,"to":2000},"text":" Bien joué","tokens":[
            {"text":" Bien","offsets":{"from":100,"to":400}},{"text":" joué","offsets":{"from":400,"to":900}}]}]}"""
        val latin1 = String(raw.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
        WhisperCli.segments(latin1, latin1 = true) shouldBe listOf(
            """{"start":0,"end":2000,"text":"Bien joué","words":[{"start":100,"end":400,"text":"Bien"},{"start":400,"end":900,"text":"joué"}]}""",
        )
    }
})
