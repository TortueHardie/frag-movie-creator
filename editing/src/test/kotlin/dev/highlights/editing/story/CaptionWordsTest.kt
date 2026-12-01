package dev.highlights.editing.story

import dev.highlights.core.model.CaptionSettings
import dev.highlights.core.model.TimeRange
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.milliseconds

class CaptionWordsTest : FunSpec({
    fun ms(start: Long, end: Long) = TimeRange(start.milliseconds, end.milliseconds)

    /** Mots d'un segment, chacun « mot@début-fin ». */
    fun segment(vararg words: String): Caption {
        val list = words.map { w ->
            val (text, times) = w.split("@")
            val (a, b) = times.split("-").map { it.toLong() }
            CaptionWord(ms(a, b), text)
        }
        return Caption(ms(list.first().range.start.inWholeMilliseconds, list.last().range.end.inWholeMilliseconds), list.joinToString(" ") { it.text }, words = list)
    }

    test("phrases : coupées au tiret d'une autre voix et sur la ponctuation finale, jamais en morceaux de 18 caractères") {
        // Piste Discord de la partie du 22/11 : « - Bien joué les gars ! - Ils font la même chose qu'en défense. »
        val lines = CaptionWords.sentences(
            listOf(
                segment("-@0-0", "Bien@820-1000", "joué@1000-1500", "les@2000-2400", "gars !@2460-3000", "-@3340-3340", "Ils@3440-3700", "font@4240-4400",
                    "la@4460-4600", "même@4620-4900", "chose@4910-5400", "qu'en@5470-5800", "défense.@5800-6400", "Mort.@6500-6800"),
            ),
        )
        lines.map { it.text } shouldBe listOf("Bien joué les gars !", "Ils font la même chose qu'en défense.", "Mort.")
        lines[0].range shouldBe ms(820, 3000)
        lines[1].words.first().text shouldBe "Ils"
    }

    test("phrases : une pause de plus de 0,7 s finit la phrase, un mot collé au tiret aussi") {
        val lines = CaptionWords.sentences(listOf(segment("On@0-200", "y@200-300", "va@300-500", "go@1500-1700", "-Ok@2000-2300")))
        lines.map { it.text } shouldBe listOf("On y va", "go", "Ok")
    }

    test("phrases : au-delà de 14 mots, coupée à la virgule la plus centrale") {
        val words = (0 until 18).map { i -> "m$i${if (i == 8) "," else ""}@${i * 200}-${i * 200 + 150}" }
        val lines = CaptionWords.sentences(listOf(segment(*words.toTypedArray())))
        lines shouldHaveSize 2
        lines[0].words.last().text shouldBe "m8,"
    }

    test("filtre de FFmpeg sans instants par mot : mots répartis au prorata de leur longueur") {
        // Segment bien plus long que la phrase (filtre de FFmpeg) : un mot ne dure pas plus de 400 ms.
        CaptionWords.spread(Caption(ms(0, 8000), "Merci.")).single().range.end shouldBe 400.milliseconds
        val words = CaptionWords.spread(Caption(ms(0, 600), "ab abcd"))
        words.map { it.text } shouldBe listOf("ab", "abcd")
        words[0].range.start shouldBe 0.milliseconds
        words[1].range.end shouldBe 600.milliseconds
    }

    test("nettoyage : phrase dite sur le silence écartée, son entre astérisques retiré, réplique du jeu écartée") {
        val speech = listOf(ms(0, 2000))
        val lines = listOf(
            segment("Je@100-300", "*Bruit@300-400", "de@400-500", "feu*@500-600", "rush@700-900"),
            segment("Sous-titrage@5000-6000", "Société@6000-7000"),
            segment("Merci@3000-3500", "beaucoup@3500-4000"),
            segment("Enemies@1000-1300", "spotted@1300-1600"),
        )
        val clean = CaptionWords.clean(lines, speech, ignore = listOf("spotted"))
        clean.map { it.text } shouldBe listOf("Je rush")
    }

    test("orthographe : forme entendue remplacée, instants gardés") {
        val line = CaptionWords.respell(listOf(segment("Le@0-100", "Tero,@100-400", "court@400-500")), mapOf("Tejo" to listOf("Tero")))
        line.single().text shouldBe "Le Tejo, court"
        line.single().words[1].range shouldBe ms(100, 400)
    }

    test("affichage : la phrase reste 0,6 s après son dernier mot, au moins 1,2 s, sans déborder sur la suivante") {
        val timed = CaptionWords.timed(listOf(segment("Nice@0-200"), segment("Bien@3000-3200", "joué@3200-3600"), segment("Go@3800-4000")))
        timed[0].range shouldBe ms(0, 1200)
        timed[1].range shouldBe ms(3000, 3800)
        timed[2].range shouldBe ms(3800, 5000)
    }

    test("dessin mot à mot : un texte par mot, chacun apparaît à son instant, la phrase finit ensemble") {
        val caption = segment("Bien@1000-1200", "joué@1300-1600").copy(range = ms(1000, 2200))
        val parts = Captions.drawText(caption, CaptionSettings(emphasis = emptyList()), 1920, 1080, 0.78)
        parts shouldHaveSize 2
        parts[0] shouldContain "text='BIEN'"
        parts[0] shouldContain "between(t\\,1.000\\,2.200)"
        parts[1] shouldContain "text='JOUÉ'"
        parts[1] shouldContain "between(t\\,1.240\\,2.200)"
    }

    test("couleur : blanc pour le joueur, la couleur de sa voix pour un ami reconnu, sinon la couleur commune") {
        val settings = CaptionSettings()
        Captions.colorOf(Caption(ms(0, 1), "a"), settings) shouldBe "white"
        Captions.colorOf(Caption(ms(0, 1), "a", speaker = Speaker.FRIEND), settings) shouldBe settings.friendColor
        Captions.colorOf(Caption(ms(0, 1), "a", speaker = Speaker.FRIEND, voice = 1), settings) shouldBe settings.speakers.colors[1]
    }

    test("plan : mots ramenés au début du plan, ceux d'avant la coupe visibles dès son début") {
        val caption = segment("A@500-700", "B@1500-1700").copy(range = ms(500, 2300))
        val shown = Captions.inShot(listOf(caption), ms(1000, 3000)).single()
        shown.words.map { it.range.start } shouldBe listOf(0.milliseconds, 500.milliseconds)
        CaptionWords.clean(emptyList(), emptyList()).shouldBeEmpty()
    }

    test("instants repris : mots collés au même instant étalés jusqu'au mot suivant, début recalé sur la voix") {
        // Partie du 22/11 : « Quel est le main ? » quatre mots à 25,000 s, « Enfin » à 26,000 s ; la voix commence à 25,3 s.
        val line = segment("Quel@25000-25000", "est@25000-25000", "le@25000-25000", "main@25000-25000", "Enfin@26000-26300")
        val fixed = CaptionWords.retimed(listOf(line), listOf(ms(25300, 27000))).single()
        fixed.words.map { it.range.start.inWholeMilliseconds } shouldBe listOf(25300L, 25505L, 25670L, 25794L, 26000L)
        fixed.range.start shouldBe 25300.milliseconds
    }

    test("plan : un ami relevé et le joueur dits au même instant restent tous les deux") {
        val player = Caption(ms(1000, 2500), "Oh putain")
        val friend = Caption(ms(1000, 2500), "Ah oui", speaker = Speaker.FRIEND, raised = true)
        Captions.inShot(listOf(player, friend), ms(0, 5000)).map { it.text } shouldBe listOf("Oh putain", "Ah oui")
    }
})
