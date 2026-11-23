package dev.highlights.export

import dev.highlights.core.model.CaptionPick
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.io.path.Path
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CaptionPickerTest : FunSpec({
    val lines = listOf(
        PickLine(1, 10.seconds, "FRIEND 1", "Il a chié son truc"),
        PickLine(2, 20.seconds, "ME", "Y'a un trap mid"),
        PickLine(3, 31.seconds, "ME", "Oh putain le one tap !", loud = true),
        PickLine(4, 50.seconds, "FRIEND", "ok"),
    )
    val events = listOf(PickEvent(30.seconds, "kill"), PickEvent(40.seconds, "inconnu"))

    test("au plus une réplique par tranche de vidéo, au moins une") {
        CaptionPicker.maxLines(2.minutes, 12.seconds) shouldBe 10
        CaptionPicker.maxLines(5.seconds, 12.seconds) shouldBe 1
    }

    test("consigne : répliques numérotées avec qui parle, kills en clair, au format ChatML") {
        val prompt = CaptionPicker.prompt(lines, events, 2)
        prompt shouldContain "<|im_start|>system"
        prompt shouldContain "1 [0:10] FRIEND 1: Il a chié son truc"
        prompt shouldContain "3 [0:31] ME (shouting): Oh putain le one tap !"
        prompt shouldContain "(ME killed an enemy)"
        prompt shouldNotContain "inconnu"
        prompt shouldContain "\n\nList at most 2 lines"
        prompt shouldContain "\n1 [0:10]"
        CaptionPicker.schema(2) shouldContain "\"maxItems\":2"
    }

    test("réponse du modèle : numéros proposés seulement, chacun une fois, au plus le maximum, texte autour ignoré") {
        val answer = """bla {"keep":[{"id":3,"why":"hype on the kill"},{"id":9,"why":"?"},{"id":3,"why":"again"},{"id":1,"why":"banter"},{"id":2,"why":"x"}]} [end of text]"""
        val result = CaptionPicker.parse(answer, setOf(1, 2, 3, 4), 2)
        result.kept shouldBe listOf(1, 3)
        result.reasons[3] shouldBe "hype on the kill"
    }

    test("réponse du modèle : une réplique notée sous 7 ne passe pas") {
        val answer = """{"keep":[{"id":1,"score":9,"why":"a"},{"id":2,"score":5,"why":"b"}]}"""
        CaptionPicker.parse(answer, setOf(1, 2), 5).kept shouldBe listOf(1)
    }

    test("règle simple sans modèle : cri, mot fort, phrase près d'un kill ; pas l'annonce banale") {
        val result = CaptionPicker.byRule(lines, events, 3, listOf("putain"))
        result.kept shouldBe listOf(3)
        result.source shouldBe "rule"
    }

    test("sans programme llama.cpp : la règle simple choisit, jamais d'échec") {
        val dir = createTempDirectory("pick")
        val result = CaptionPicker().pick(lines, events, 3, CaptionPick(cli = null, model = "absent.gguf"), listOf("putain"), dir, null)
        result.source shouldBe "rule"
        val broken = CaptionPicker().pick(lines, events, 3, CaptionPick(cli = Path("absent.exe").toString()), listOf("putain"), dir, null)
        broken.kept shouldBe listOf(3)
    }
})
