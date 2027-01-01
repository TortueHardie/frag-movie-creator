package dev.highlights.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr

/**
 * Ce qui ne dépend pas d'une vidéo, en une seule liste : quatre groupes, une ligne par réglage, son nom et son état à
 * gauche, sa commande à droite. Le détail d'un réglage allumé (soirées, webcam) s'ouvre sous sa ligne.
 */
@Composable
fun SettingsView(state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ScreenTitle(tr("ui.settings.title"))
        Column(Modifier.widthIn(max = 1120.dp)) {
            Group(tr("ui.settingsView.captures")) {
                WatchRow(state, actions)
                // Sans dossier surveillé, aucune soirée n'arrive toute seule : rien à monter.
                if (state.watch.folder != null) {
                    SettingRow(tr("ui.settingsView.evenings"), tr("ui.evening.hint"), below = { EveningAutoSection(state.watch, actions) }) {
                        Toggle(tr("ui.settingsView.evenings"), state.watch.evenings.enabled, actions::setEveningMontage)
                    }
                }
                SettingRow(
                    tr("ui.settingsView.knownGames"),
                    (state.config as? ConfigStatus.Ready)?.profiles.orEmpty().filter { it.id != "default" }.joinToString(tr("format.listComma")) { it.name }.ifEmpty { null },
                    below = { ConfigLine(state.config, actions) },
                ) { OutlinedButton(onClick = actions::showNewGame, enabled = state.config is ConfigStatus.Ready) { Text(tr("ui.newgame.open")) } }
            }
            Group(tr("ui.settingsView.videos")) {
                SettingRow(tr("ui.settings.outputDir"), state.settings.outputDir?.toString()) {
                    TextButton(onClick = actions::openOutputDir) { Text(tr("ui.common.open")) }
                    OutlinedButton(onClick = actions::chooseOutputDir) { Text(tr("ui.common.changeEllipsis")) }
                }
                val cards = state.introCards
                SettingRow(
                    tr("ui.settingsView.cards"),
                    if (cards.enabled) cards.name?.takeIf { it.isNotBlank() }?.let { tr("ui.intro.summaryName", "name" to it) } ?: tr("ui.intro.summaryLogo") else tr("ui.intro.enabled"),
                ) {
                    TextButton(onClick = actions::openIntro, enabled = state.config is ConfigStatus.Ready) { Text(tr("ui.intro.customize")) }
                    Toggle(tr("ui.settingsView.cards"), cards.enabled, actions::setIntroEnabled)
                }
                SettingRow(tr("ui.webcam.title"), null, below = { WebcamSection(state, actions) })
            }
            if (state.models.isNotEmpty()) Group(tr("ui.settingsView.ai")) {
                state.models.forEach { pack ->
                    val key = ModelsController.nameKey(pack.id)
                    SettingRow(tr(key), tr("$key.hint")) { Column(Modifier.widthIn(max = 260.dp), horizontalAlignment = Alignment.End) { ModelPackState(pack, state, actions) } }
                }
            }
            Group(tr("ui.settingsView.app")) {
                SettingRow(tr("ui.theme.title"), null, below = { ThemePicker(actions) })
                SettingRow(tr("ui.settingsView.language"), null) { LanguagePicker(state.language, actions) }
                SettingRow(tr("ui.header.help"), null) {
                    TextButton(onClick = actions::showSetup) { Text(tr("ui.header.setup")) }
                    TextButton(onClick = actions::openLogsFolder) { Text(tr("ui.header.logs")) }
                    OutlinedButton(onClick = actions::openReport) { Text(tr("ui.header.report")) }
                }
            }
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    HorizontalDivider(thickness = 2.dp, color = Palette.surfaceHigh)
    Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.width(190.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp), content = content)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingRow(title: String, detail: String?, below: (@Composable () -> Unit)? = null, control: @Composable () -> Unit = {}) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted) }
            }
            // Commandes à la ligne plutôt que coupées, dans une langue aux libellés longs.
            FlowRow(Modifier.widthIn(max = 560.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), itemVerticalAlignment = Alignment.CenterVertically) { control() }
        }
        below?.invoke()
    }
}

@Composable
private fun Toggle(name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        checked = on, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = name },
        colors = SwitchDefaults.colors(
            uncheckedTrackColor = Palette.outline, uncheckedThumbColor = Palette.text, uncheckedBorderColor = Color.Transparent,
            checkedTrackColor = Palette.accent, checkedThumbColor = Palette.onAccent,
        ),
    )
}

/** Dossier où l'enregistreur dépose les parties, et ce que l'analyse en fond est en train d'y faire. */
@Composable
private fun WatchRow(state: UiState, actions: UiActions) {
    val watch = state.watch
    SettingRow(
        tr("ui.watch.title"), watch.folder?.toString() ?: tr("ui.watch.hint"),
        below = if (watch.folder == null) null else ({
            val current = watch.current
            Text(
                when {
                    current != null && watch.pending.isNotEmpty() -> tr("ui.watch.analyzingQueued", "name" to current.fileName, "count" to watch.pending.size)
                    current != null -> tr("ui.watch.analyzing", "name" to current.fileName)
                    watch.pending.isNotEmpty() -> tr("ui.watch.pending", "count" to watch.pending.size)
                    else -> tr("ui.watch.idle")
                } + if (current != null) " · ${I18n.percent(watch.fraction)}" else "",
                style = MaterialTheme.typography.bodyMedium, color = if (current != null) Palette.cyan else Palette.textMuted,
            )
            watch.lastError?.let { Text(tr("ui.watch.failed", "detail" to it), style = MaterialTheme.typography.bodyMedium, color = Palette.danger, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }),
    ) {
        if (watch.folder == null) {
            Button(onClick = actions::chooseWatchFolder, enabled = state.config is ConfigStatus.Ready) { Text(tr("ui.watch.choose")) }
        } else {
            TextButton(onClick = actions::stopWatching) { Text(tr("ui.watch.stop")) }
            OutlinedButton(onClick = actions::chooseWatchFolder) { Text(tr("ui.common.changeEllipsis")) }
        }
    }
}
