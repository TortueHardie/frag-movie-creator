package dev.highlights.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.tr
import dev.highlights.core.session.SessionStore
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.Serializable
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val log = KotlinLogging.logger {}

/** Thème choisi ([AppTheme.id]). */
@Serializable
data class ThemePrefs(val theme: String)

/** `~/.highlights/theme.json`, lu au démarrage (avant la première fenêtre) et écrit à chaque changement. */
class ThemePrefsStore(private val file: Path) {
    /** Pétrole si rien n'est choisi, ou si le thème enregistré n'existe plus. */
    fun load(): AppTheme = runCatching {
        if (!file.exists()) null else SessionStore.json.decodeFromString(ThemePrefs.serializer(), file.readText()).theme
    }.onFailure { log.warn { "Thème choisi illisible ($file) : ${it.message}" } }.getOrNull().let(AppTheme::byId)

    fun save(theme: AppTheme) {
        runCatching {
            file.parent?.createDirectories()
            file.writeText(SessionStore.json.encodeToString(ThemePrefs.serializer(), ThemePrefs(theme.id)))
        }.onFailure { log.warn { "Thème non enregistré ($file) : ${it.message}" } }
    }

    companion object {
        val DEFAULT_FILE: Path = Path.of(System.getProperty("user.home"), ".highlights", "theme.json")
    }
}

/** Les thèmes en vignettes, chacune une petite fenêtre à ses couleurs : on voit ce qu'on choisit, appliqué au clic. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ThemePicker(actions: UiActions) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AppTheme.entries.forEach { theme ->
            val on = theme == Palette.theme
            Column(
                Modifier.width(124.dp).clip(RoundedCornerShape(9.dp)).selectable(on, role = Role.RadioButton) { actions.setTheme(theme.id) }.padding(3.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Preview(theme.colors, on)
                Text(
                    tr("ui.theme.${theme.id}"), style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else null,
                    color = if (on) Palette.text else Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 3.dp),
                )
            }
        }
    }
}

@Composable
private fun Preview(c: ThemeColors, on: Boolean) {
    val shape = RoundedCornerShape(7.dp)
    val bar = RoundedCornerShape(2.dp)
    Row(
        Modifier.fillMaxWidth().height(66.dp).border(if (on) 3.dp else 1.dp, if (on) Palette.accent else Palette.outline, shape).clip(shape).background(c.background).padding(9.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Column(Modifier.width(20.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.fillMaxWidth().height(7.dp).clip(bar).background(c.accent))
            repeat(2) { Box(Modifier.fillMaxWidth().height(4.dp).clip(bar).background(c.textMuted)) }
        }
        Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(c.surface).padding(7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.width(34.dp).height(7.dp).clip(bar).background(c.text))
            Box(Modifier.width(22.dp).height(5.dp).clip(bar).background(c.secondary))
            Box(Modifier.fillMaxWidth().height(8.dp).clip(bar).background(c.accent))
        }
    }
}
