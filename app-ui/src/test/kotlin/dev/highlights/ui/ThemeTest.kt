package dev.highlights.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText

/** Contraste WCAG entre deux couleurs opaques : 4,5 pour du texte courant. */
private fun contrast(a: Color, b: Color): Double {
    val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
    return (high + 0.05) / (low + 0.05)
}

class ThemeTest : FunSpec({
    test("chaque texte se lit sur chaque fond, dans tous les thèmes") {
        AppTheme.entries.forEach { theme ->
            val c = theme.colors
            listOf("fond" to c.background, "panneau" to c.surface, "panneau clair" to c.surfaceHigh).forEach { (where, back) ->
                withClue("$theme, texte sur $where") { contrast(c.text, back) shouldBeGreaterThanOrEqual 7.0 }
                withClue("$theme, texte discret sur $where") { contrast(c.textMuted, back) shouldBeGreaterThanOrEqual 4.5 }
                withClue("$theme, accent sur $where") { contrast(c.accent, back) shouldBeGreaterThanOrEqual 4.3 }
                withClue("$theme, chiffres sur $where") { contrast(c.secondary, back) shouldBeGreaterThanOrEqual 4.5 }
                withClue("$theme, danger sur $where") { contrast(c.danger, back) shouldBeGreaterThanOrEqual 4.5 }
            }
            withClue("$theme, bouton principal") { contrast(c.onAccent, c.accent) shouldBeGreaterThanOrEqual 4.5 }
            withClue("$theme, puce") { contrast(c.textMuted, c.text.copy(alpha = 0.1f).compositeOver(c.surface)) shouldBeGreaterThanOrEqual 4.5 }
        }
    }

    test("le thème choisi est relu, un inconnu ou un fichier abîmé rend Pétrole") {
        val file = createTempDirectory("theme").resolve("prefs/theme.json")
        val store = ThemePrefsStore(file)
        store.load() shouldBe AppTheme.PETROL
        AppTheme.entries.forEach { store.save(it); store.load() shouldBe it }
        file.writeText("""{"theme":"disparu"}""")
        store.load() shouldBe AppTheme.PETROL
        file.writeText("{")
        store.load() shouldBe AppTheme.PETROL
    }
})
