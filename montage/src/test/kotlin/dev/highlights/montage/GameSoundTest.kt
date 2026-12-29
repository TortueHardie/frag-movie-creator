package dev.highlights.montage

import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.MediaInfo
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes

class GameSoundTest : FunSpec({
    fun media(vararg titles: String?) = MediaInfo(
        path = Path.of("partie.mp4"), sizeBytes = 0, duration = 10.minutes, audio = titles.mapIndexed { i, t -> AudioStream(i + 1, i, "aac", 2, 48000, t) },
    )

    /** Pistes d'une seconde, stéréo entrelacées : « jeu » (les deux côtés diffèrent), « voix » (identiques), « muet ». */
    fun samples(vararg kinds: String): FloatArray {
        val out = FloatArray(16000 * kinds.size * 2)
        for (f in 0 until 16000) kinds.forEachIndexed { k, kind ->
            val a = (0.2 * sin(2 * PI * 440 * f / 16000)).toFloat()
            val b = (0.2 * sin(2 * PI * 620 * f / 16000)).toFloat()
            val at = (f * kinds.size + k) * 2
            when (kind) {
                "jeu" -> { out[at] = a; out[at + 1] = b }
                "voix" -> { out[at] = a; out[at + 1] = a }
            }
        }
        return out
    }

    test("la piste du jeu est celle en stéréo, quel que soit son nom") {
        // Partie du 13/12 02:55 : le jeu est sur la piste « Chat », « Gaming » porte une voix.
        GameSound.choose(GameSound.widths(samples("voix", "jeu", "voix"), 3), named = 0) shouldBe 1
        GameSound.choose(GameSound.widths(samples("jeu", "muet", "voix"), 3), named = 0) shouldBe 0
    }

    test("deux pistes en stéréo : celle que son nom désigne") {
        GameSound.choose(GameSound.widths(samples("jeu", "jeu"), 2), named = 1) shouldBe 1
    }

    test("bribes de stéréo sur la piste nommée « jeu » : le vrai jeu, bien plus large, l'emporte") {
        GameSound.choose(listOf(GameSound.Width(0.9, 5.0), GameSound.Width(0.3, 0.05)), named = 1) shouldBe 0
    }

    test("que des voix ou du silence : aucune piste, plutôt qu'une voix") {
        GameSound.choose(GameSound.widths(samples("voix", "muet"), 2), named = 0) shouldBe null
    }

    test("jeu enregistré trop bas : remonté, jamais baissé, sans dépasser 18 dB") {
        GameSound.gain(listOf(-28.0, -30.0, -36.0)).let { it > 4.9 && it < 5.1 } shouldBe true
        GameSound.gain(listOf(-8.0)) shouldBe 1.0
        GameSound.gain(emptyList()) shouldBe 1.0
        GameSound.gain(listOf(-70.0)).let { it > 7.9 && it < 8.0 } shouldBe true
        // Deux sinus à 0,2 : −17 dB.
        GameSound.peak(samples("muet", "jeu"), 2, 1).let { it > -17.5 && it < -16.5 } shouldBe true
    }

    test("pas d'écoute quand la capture suffit : mix et jeu séparés, piste unique, piste imposée") {
        GameSound.known(media(null, null, null), AudioLayout()) shouldBe GameSound.Choice(listOf(1))
        GameSound.known(media(null), AudioLayout()) shouldBe GameSound.Choice(listOf(0), mixed = true)
        GameSound.known(media("Gaming"), AudioLayout()) shouldBe GameSound.Choice(listOf(0))
        GameSound.known(media("Gaming", "Chat"), AudioLayout(game = 1)) shouldBe GameSound.Choice(listOf(1))
        GameSound.known(media("Chat", "Gaming", "Microphone"), AudioLayout()) shouldBe null
        GameSound.known(media("Microphone", "Chat"), AudioLayout()) shouldBe null
    }
})
