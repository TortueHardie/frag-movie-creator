package dev.highlights.montage

import dev.highlights.core.model.ColorBoost
import io.kotest.core.spec.style.FunSpec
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
})
