package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.serialization.toTimecode
import kotlin.io.path.name
import kotlin.time.Duration

/**
 * L'écran principal refait le 30/11 : un menu à gauche (parties, stats, recherche, goûts, réglages, traitements en
 * cours), et au centre la liste des parties ou la partie ouverte, avec ce qu'on peut en faire (montage kills, montage
 * des réactions, meilleurs moments). Les réglages de l'ancien panneau de gauche sont partis là où ils servent : ceux
 * des meilleurs moments dans leur parcours ([MomentsFlowWindow]), le reste dans [SettingsView].
 */
enum class NavItem { GAMES, STATS, SEARCH, TASTE, SETTINGS }

internal fun UiState.navItem(): NavItem = when {
    settingsOpen -> NavItem.SETTINGS
    stats != null -> NavItem.STATS
    search != null -> NavItem.SEARCH
    taste != null -> NavItem.TASTE
    else -> NavItem.GAMES
}

@Composable
fun NavRail(state: UiState, actions: UiActions, jobsOpen: Boolean, onJobs: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.width(220.dp).fillMaxHeight().background(Palette.surface).padding(horizontal = 12.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(Modifier.padding(start = 8.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).border(BorderStroke(5.dp, Palette.accent), RoundedCornerShape(50)))
            Spacer(Modifier.width(10.dp))
            Text("Highlights", style = MaterialTheme.typography.titleLarge)
        }
        val current = state.navItem()
        NavEntry(tr("ui.nav.games"), current == NavItem.GAMES) { actions.showGames() }
        NavEntry(tr("ui.library.stats"), current == NavItem.STATS) { actions.showStats() }
        NavEntry(tr("ui.library.search"), current == NavItem.SEARCH) { actions.showSearch() }
        NavEntry(tr("ui.library.taste"), current == NavItem.TASTE) { actions.showTaste() }
        NavEntry(tr("ui.settings.title"), current == NavItem.SETTINGS) { actions.showSettings() }
        // Configuration illisible : dit tout de suite, où qu'on soit (sinon rien ne marche sans qu'on sache pourquoi).
        if (state.config !is ConfigStatus.Ready) Box(Modifier.padding(8.dp)) { ConfigLine(state.config, actions) }
        Spacer(Modifier.weight(1f))
        JobsSummary(state.jobs, jobsOpen, onJobs)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            HelpMenu(actions)
            Spacer(Modifier.weight(1f))
            LanguagePicker(state.language, actions)
        }
    }
}

@Composable
private fun NavEntry(text: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (on) Palette.surfaceHigh else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(width = 3.dp, height = 16.dp).background(if (on) Palette.accent else Color.Transparent))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) Palette.text else Palette.textMuted)
    }
}

/** Le traitement en cours et ce qui attend, en bas du menu ; un clic ouvre la file entière ([JobsDrawer]). */
@Composable
private fun JobsSummary(jobs: List<QueuedJob>, open: Boolean, onClick: () -> Unit) {
    if (jobs.isEmpty()) return
    val running = jobs.firstOrNull { it.status == JobStatus.RUNNING }
    val waiting = jobs.count { it.status == JobStatus.WAITING }
    val failed = jobs.count { it.status == JobStatus.FAILED }
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(10.dp),
        color = if (open) Palette.surfaceHigh else Palette.background, border = BorderStroke(1.dp, if (open) Palette.accent else Palette.outline),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(tr("ui.jobs.title"), style = MaterialTheme.typography.labelMedium, color = Palette.textMuted)
            if (running != null) {
                Text(running.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(
                    progress = { running.fraction.toFloat() },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = Palette.accent, trackColor = Palette.surfaceHigh, strokeCap = StrokeCap.Round, gapSize = 0.dp, drawStopIndicator = {},
                )
                Text(I18n.percent(running.fraction), style = MaterialTheme.typography.labelMedium, color = Palette.accent)
            } else {
                Text(tr("ui.nav.jobs.idle"), style = MaterialTheme.typography.bodySmall)
            }
            if (waiting > 0) Text(tr("ui.jobs.waitingCount", "count" to waiting),style = MaterialTheme.typography.labelMedium, color = Palette.textMuted)
            if (failed > 0) Text(tr("ui.nav.jobs.failed", "count" to failed), style = MaterialTheme.typography.labelMedium, color = Palette.danger)
        }
    }
}

/** La file des traitements, ouverte au-dessus du contenu depuis le bas du menu. */
@Composable
fun JobsDrawer(jobs: List<QueuedJob>, actions: UiActions, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.width(520.dp), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.accent), shadowElevation = 8.dp) {
        Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.End) {
            if (jobs.isEmpty()) Text(tr("ui.nav.jobs.empty"), color = Palette.textMuted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth().padding(8.dp))
            else JobsCard(jobs, actions, Modifier.fillMaxWidth(), framed = false)
            TextButton(onClick = onClose) { Text(tr("ui.common.close")) }
        }
    }
}

// ================================================================================================== partie choisie

/** Captures choisies mais pas encore analysées : le jeu (détecté ou choisi), puis « Analyser ». */
@Composable
fun PendingGameView(state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BackToGames(actions)
        Text(tr("ui.pending.title"), style = MaterialTheme.typography.headlineSmall)
        Text(tr("ui.pending.hint"), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
        Column(Modifier.widthIn(max = 640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            SourceSection(state, actions)
            ProfilePicker(state, actions)
            Button(onClick = actions::analyze, enabled = state.canAnalyze, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text(tr("ui.settings.analyze"), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun BackToGames(actions: UiActions) {
    Text(
        tr("ui.game.back"), style = MaterialTheme.typography.labelLarge, color = Palette.textMuted,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = actions::showLibrary).padding(vertical = 4.dp, horizontal = 2.dp),
    )
}

/** La partie ouverte (ou les parties d'une soirée) : sa courbe, et ce qu'on peut en faire. */
@Composable
fun GameView(state: UiState, session: SessionState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BackToGames(actions)
                val first = session.entries.first().session.media
                Text(
                    if (session.multiple) tr("ui.game.titleMany", "count" to session.entries.size) else first.path.name.substringBeforeLast('.'),
                    style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val length = session.sessions.fold(Duration.ZERO) { acc, s -> acc + s.media.duration }
                val counts = session.eventCounts
                Text(
                    listOfNotNull(length.toTimecode().substringBefore('.'), eventsLabel(counts).takeIf { counts.isNotEmpty() }).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(12.dp))
            OutlinedButton(onClick = actions::addSources, enabled = state.job == null) { Text(tr("ui.source.addVideos")) }
            Spacer(Modifier.width(8.dp))
            ProfilePicker(state, actions, Modifier.width(300.dp))
        }
        if (session.profileChanged) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("ui.settings.profileChanged"), style = MaterialTheme.typography.bodyMedium, color = Palette.accent, modifier = Modifier.weight(1f))
                Button(onClick = actions::analyze, enabled = state.canAnalyze) { Text(tr("ui.settings.reanalyze")) }
            }
        }
        LostCaptureCard(state, actions)
        TimelineCard(session, state.settings.threshold, actions, playhead = state.player?.takeIf { it.entry == session.shownEntry }?.position)
        Text(tr("ui.game.make"), style = MaterialTheme.typography.titleLarge)
        val kills = session.eventCounts["kill"] ?: 0
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MakeCard(
                tr("ui.game.kills.title"), tr("ui.game.kills.text"),
                if (kills > 0) tr("ui.game.kills.ready", "count" to kills) else tr("ui.game.kills.none"), Palette.accent,
                enabled = kills > 0 && state.job == null, Modifier.weight(1f).fillMaxHeight(), actions::openMontage,
            )
            MakeCard(
                tr("ui.game.reactions.title"), tr("ui.flow.madeOf.reactions.hint"), tr("ui.game.reactions.detail"), Palette.cyan,
                enabled = state.job == null, Modifier.weight(1f).fillMaxHeight(), actions::openReactionMontage,
            )
            MakeCard(
                tr("ui.game.moments.title"), tr("ui.game.moments.text"),
                if (session.highlights.isEmpty()) tr("ui.game.moments.none") else tr("ui.game.moments.found", "count" to session.highlights.size), Palette.success,
                enabled = state.job == null, Modifier.weight(1f).fillMaxHeight(), actions::openMoments,
            )
        }
        ExportResultCard(state, actions)
    }
}

@Composable
private fun MakeCard(title: String, text: String, detail: String, color: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        modifier.clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick), shape = RoundedCornerShape(12.dp),
        color = Palette.surfaceHigh, border = BorderStroke(1.dp, Palette.outline),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(width = 28.dp, height = 4.dp).background(color, RoundedCornerShape(2.dp)))
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = if (enabled) Palette.text else Palette.textMuted)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
            Spacer(Modifier.weight(1f))
            Text(detail, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = if (enabled) color else Palette.textMuted)
        }
    }
}

// ================================================================================================== réglages

/** Ce qui ne dépend pas d'une vidéo : jeux et configuration, dossier des vidéos, webcam, sous-titres, logo et pseudo. */
@Composable
fun SettingsView(state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(tr("ui.settings.title"), style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                SettingsCard(tr("ui.settingsView.games")) {
                    ConfigLine(state.config, actions)
                    OutlinedButton(onClick = actions::showNewGame) { Text(tr("ui.newgame.open")) }
                }
                SettingsCard(tr("ui.settings.outputDir")) { OutputDirSettings(state, actions) }
                SettingsCard(tr("ui.settingsView.cards")) { IntroSection(state, actions) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Le dossier surveillé et le montage des soirées : aussi en tête de la liste des parties.
                WatchCard(state, actions)
                SettingsCard(null) { WebcamSection(state, actions) }
                if (state.models.isNotEmpty()) SettingsCard(null) { ModelsSection(state, actions) }
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String?, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            title?.let { Text(it, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold) }
            content()
        }
    }
}

// ================================================================================================== vidéos faites

/** La dernière vidéo faite de cette partie : lire, publier, ouvrir ; avertissements et question du rythme dessous. */
@Composable
fun ExportResultCard(state: UiState, actions: UiActions) {
    val result = state.lastExport ?: return
    Surface(shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("ui.game.lastVideo"), style = MaterialTheme.typography.titleMedium)
            Text(tr("ui.export.done", "duration" to result.duration, "encoder" to result.encoder), color = Palette.success, style = MaterialTheme.typography.labelLarge)
            result.music?.let { music ->
                Text(tr("ui.export.music", "name" to music.fileName.toString()), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
            }
            // Montage kills : le rythme rapide convient-il à cette musique ? La réponse règle les prochains.
            if (result.fastShots != null && result.music != null) MusicFeelQuestion(result, state.musicFeels[result.report], actions)
            // Avertissements du travail (montage presque vide…) : à lire avant de publier.
            result.notices.forEach { notice ->
                Text(notice.text(), style = MaterialTheme.typography.bodyMedium, color = Palette.accent)
            }
            state.lastUpload?.let { uploaded ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("ui.export.onYouTube", "url" to uploaded.url.toString()), color = Palette.success, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { actions.browse(uploaded.url) }) { Text(tr("ui.export.view")) }
                    TextButton(onClick = { actions.browse(uploaded.studio) }) { Text("Studio") }
                }
            }
            result.videos.values.forEach { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(file.name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { actions.playVideo(file) }) { Text(tr("ui.player.play")) }
                    TextButton(onClick = { actions.openPublish(file) }) { Text("YouTube") }
                    TextButton(onClick = { actions.open(file) }) { Text(tr("ui.common.open")) }
                    TextButton(onClick = { actions.reveal(file) }) { Text(tr("ui.common.showInFolder")) }
                }
            }
        }
    }
}
