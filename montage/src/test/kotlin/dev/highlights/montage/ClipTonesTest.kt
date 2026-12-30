package dev.highlights.montage

import dev.highlights.core.model.ColorBoost
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe

class ClipTonesTest : FunSpec({
    val colors = ColorBoost()

    test("image claire et terne : les couleurs du réglage, telles quelles") {
        ClipTones.adapt(colors, Tone(dark = 0.02, saturation = 0.2)) shouldBe colors
    }

    test("image sombre : moins de contraste, noirs relevés, couleurs gardées") {
        val c = ClipTones.adapt(colors, Tone(dark = 0.4, saturation = 0.2))
        c.contrast shouldBeLessThan 1.05
        c.contrast shouldBeGreaterThan 1.0
        c.brightness shouldBeGreaterThan 0.0
        c.saturation shouldBe colors.saturation
    }

    test("image déjà vive : moins de saturation et de vibrance, contraste gardé") {
        val c = ClipTones.adapt(colors, Tone(dark = 0.0, saturation = 0.6))
        c.saturation shouldBeLessThan 1.06
        c.vibrance shouldBeLessThan 0.15
        c.contrast shouldBe colors.contrast
    }

    test("réglage fixe, couleurs coupées ou plan illisible : rien ne change") {
        val dark = Tone(0.5, 0.6)
        ClipTones.adapt(colors.copy(adapt = false), dark) shouldBe colors.copy(adapt = false)
        ClipTones.adapt(colors.copy(enabled = false), dark) shouldBe colors.copy(enabled = false)
        ClipTones.adapt(colors, null) shouldBe colors
    }

    test("mesure : part d'ombres et saturation des pixels éclairés") {
        fun px(r: Int, g: Int, b: Int) = byteArrayOf(r.toByte(), g.toByte(), b.toByte())
        ClipTones.of(px(10, 10, 10) + px(200, 100, 100) + px(100, 100, 100) + px(255, 0, 0)) shouldBe Tone(0.25, 0.5)
    }

    /** Image d'un dégradé de gris bleuté autour de [luma] (0 à 255), [tint] de bleu en plus. */
    fun look(luma: Int, tint: Int): Look {
        val rgb = (0 until 100).flatMap { i -> (luma / 2 + luma * i / 100).let { listOf(it, it, (it + tint).coerceAtMost(255)) } }.map { it.toByte() }.toByteArray()
        return Look(rgb, ClipTones.of(rgb)!!)
    }

    fun levels(looks: List<Look?>, grades: List<ColorBoost>) = looks.zip(grades).mapNotNull { (l, c) -> l?.let { ClipTones.level(it.rgb, c) } }
    fun jump(values: List<Double>) = values.zipWithNext { a, b -> maxOf(a, b) / minOf(a, b) }.average()

    test("plans sombres et clairs en alternance : la lumière et les couleurs se rapprochent de coupe en coupe") {
        val looks = List(8) { if (it % 2 == 0) look(60, 20) else look(110, 60) }
        val alone = levels(looks, ClipTones.match(colors.copy(match = 0.0), looks))
        val matched = levels(looks, ClipTones.match(colors, looks))
        jump(alone.map { it.luma }) shouldBeGreaterThan 1.8
        jump(matched.map { it.luma }) shouldBeLessThan 1.25
        (jump(matched.map { it.vivid }) - 1) shouldBeLessThan (jump(alone.map { it.vivid }) - 1) / 2
    }

    test("deux parties du montage, l'une sombre, l'autre claire : chacune garde sa lumière loin de la coupe") {
        val looks = List(6) { look(60, 30) } + List(6) { look(110, 30) }
        val matched = levels(looks, ClipTones.match(colors, looks)).map { it.luma }
        (matched.last() / matched.first()) shouldBeGreaterThan 1.8
        (matched[6] / matched[5]) shouldBeLessThan 1.4
    }

    test("plans semblables, plan illisible, accord coupé : les couleurs de chaque plan ne changent pas") {
        val same = List(4) { look(90, 30) }
        ClipTones.match(colors, same).forEach { c ->
            c.gamma shouldBe (1.0 plusOrMinus 0.01)
            c.saturation shouldBe (ClipTones.adapt(colors, same[0].tone).saturation plusOrMinus 0.01)
        }
        val broken = listOf(look(60, 30), null, look(110, 30))
        ClipTones.match(colors, broken)[1] shouldBe colors
        ClipTones.match(colors.copy(match = 0.0), broken) shouldBe broken.map { ClipTones.adapt(colors.copy(match = 0.0), it?.tone) }
    }

    test("un plan bien plus sombre que ses voisins : corrigé jusqu'à la borne, pas au-delà") {
        val looks = List(3) { look(150, 30) } + look(12, 4) + List(3) { look(150, 30) }
        ClipTones.match(colors, looks)[3].gamma shouldBe (1.6 plusOrMinus 0.01)
    }
})
