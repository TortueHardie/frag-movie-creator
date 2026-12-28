package dev.highlights.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import dev.highlights.core.i18n.tr
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.minutes

/** Vrais clics sur « Retrouver le fichier » : chaque bouton demande les analyses qu'il montre. */
@OptIn(ExperimentalTestApi::class)
class RelocationViewTest : FunSpec({
    val session = Path("sessions/partie.session.json")

    fun clicked(content: @androidx.compose.runtime.Composable (UiActions) -> Unit): List<Path> {
        var asked = emptyList<Path>()
        val actions = java.lang.reflect.Proxy.newProxyInstance(UiActions::class.java.classLoader, arrayOf(UiActions::class.java)) { _, m, args ->
            @Suppress("UNCHECKED_CAST")
            if (m.name == "findCapture") asked = args[0] as List<Path>
            if (m.returnType == java.lang.Boolean.TYPE) false else null
        } as UiActions
        runDesktopComposeUiTest(1200, 700) {
            setContent { HighlightsTheme { content(actions) } }
            onNodeWithText(tr("ui.relocate.find")).performClick()
        }
        return asked
    }

    test("boîte d'erreur") {
        clicked { ErrorDialog(ErrorInfo("titre", "message", lost = listOf(session)), it) } shouldBe listOf(session)
    }

    test("partie de la liste dont la vidéo manque") {
        val item = LibraryItem(Path("partie.mp4"), session, "valorant", Instant.EPOCH, null, 20.minutes, emptyMap(), sourceExists = false)
        clicked { LibraryItemRow(item, "VALORANT", checked = false, fresh = false, enabled = true, actions = it) } shouldBe listOf(session)
    }

    test("annonce du résultat quand il manque encore une vidéo") {
        clicked { RelocationDialog(RelocationDone(1, listOf(session)), it) } shouldBe listOf(session)
    }
})
