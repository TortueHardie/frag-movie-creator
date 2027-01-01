package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.FoundMoment
import java.time.ZoneId
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Menu de gauche, refait le 01/01/2027 avec ses six écrans : parties, moments, vidéos, stats, ton style, réglages. Les
 * traitements en cours et le dossier surveillé en bas ; l'aide et la langue sont dans [SettingsView].
 */
enum class NavItem { GAMES, SEARCH, VIDEOS, STATS, TASTE, SETTINGS }

internal fun UiState.navItem(): NavItem = when {
    settingsOpen -> NavItem.SETTINGS
    stats != null -> NavItem.STATS
    search != null -> NavItem.SEARCH
    videosOpen -> NavItem.VIDEOS
    taste != null -> NavItem.TASTE
    else -> NavItem.GAMES
}

/** Largeur du menu, d'où part aussi la file des traitements ([JobsDrawer]). */
internal val NAV_WIDTH = 184.dp

@Composable
fun NavRail(state: UiState, actions: UiActions, jobsOpen: Boolean, onJobs: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.width(NAV_WIDTH).fillMaxHeight().padding(horizontal = 14.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text("Highlights", style = display(31.sp), modifier = Modifier.padding(start = 10.dp, bottom = 16.dp))
        val current = state.navItem()
        NavEntry(tr("ui.nav.games"), Icons.GAMES, current == NavItem.GAMES) { actions.showGames() }
        NavEntry(tr("ui.nav.moments"), Icons.MOMENTS, current == NavItem.SEARCH) { actions.showSearch() }
        NavEntry(tr("ui.nav.videos"), Icons.VIDEOS, current == NavItem.VIDEOS) { actions.showVideos() }
        Spacer(Modifier.height(12.dp))
        NavEntry(tr("ui.nav.stats"), Icons.STATS, current == NavItem.STATS) { actions.showStats() }
        NavEntry(tr("ui.nav.taste"), Icons.TASTE, current == NavItem.TASTE) { actions.showTaste() }
        Spacer(Modifier.height(12.dp))
        NavEntry(tr("ui.settings.title"), Icons.SETTINGS, current == NavItem.SETTINGS) { actions.showSettings() }
        // Configuration illisible : dit tout de suite, où qu'on soit (sinon rien ne marche sans qu'on sache pourquoi).
        if (state.config !is ConfigStatus.Ready) Box(Modifier.padding(8.dp)) { ConfigLine(state.config, actions) }
        Spacer(Modifier.weight(1f))
        JobsSummary(state.jobs, jobsOpen, onJobs)
        WatchStatus(state, actions)
    }
}

/** Dessins du menu, en chemins SVG sur une grille de 24. */
private object Icons {
    const val GAMES = "M3 4h8v7h-8zM14 4h7v7h-7zM3 14h8v6h-8zM14 14h7v6h-7z"
    const val MOMENTS = "M5 12a7 7 0 1 0 14 0a7 7 0 1 0 -14 0M12 2v5M12 17v5M2 12h5M17 12h5"
    const val VIDEOS = "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1 -2 2h-14a2 2 0 0 1 -2 -2v-10a2 2 0 0 1 2 -2zM10 9l5 3l-5 3z"
    const val STATS = "M5 20V11M12 20V4M19 20v-6"
    const val TASTE = "M9 18V5l11 -2v12M3 18a3 3 0 1 0 6 0a3 3 0 1 0 -6 0M14 15a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"
    const val SETTINGS = "M4 7h9M19 7h1M4 17h1M11 17h9M13 7a3 3 0 1 0 6 0a3 3 0 1 0 -6 0M5 17a3 3 0 1 0 6 0a3 3 0 1 0 -6 0"
}

@Composable
private fun NavEntry(text: String, icon: String, on: Boolean, onClick: () -> Unit) {
    val color = if (on) Palette.onAccent else Palette.textMuted
    val path = remember(icon) { PathParser().parsePathString(icon).toPath() }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if (on) Palette.accent else Color.Transparent)
            .selectable(on, role = Role.Tab, onClick = onClick).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Canvas(Modifier.size(19.dp)) {
            scale(size.width / 24f, pivot = Offset.Zero) { drawPath(path, color, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Le dossier surveillé, en deux lignes : il se règle une fois, dans les réglages. */
@Composable
private fun WatchStatus(state: UiState, actions: UiActions) {
    if (state.config !is ConfigStatus.Ready) return
    val folder = state.watch.folder
    val problem = state.watch.lastError ?: state.watch.eveningProblem
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).clickable(role = Role.Button, onClick = if (folder == null) actions::chooseWatchFolder else actions::showSettings).padding(10.dp),
    ) {
        Text(
            if (folder == null) tr("ui.watch.choose") else tr("ui.nav.watching", "folder" to (folder.fileName ?: folder)),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Palette.cyan, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        Text(
            problem ?: tr(if (folder == null) "ui.nav.watchNone" else "ui.nav.watchHint"),
            style = MaterialTheme.typography.labelSmall, color = if (problem != null) Palette.danger else Palette.textMuted, maxLines = 3, overflow = TextOverflow.Ellipsis,
        )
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
        color = if (open) Palette.surfaceHigh else Palette.surface,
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
    Surface(modifier.width(520.dp), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline), shadowElevation = 12.dp) {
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
        tr("ui.game.back"), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = Palette.accent,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = actions::showLibrary).padding(vertical = 4.dp, horizontal = 2.dp),
    )
}

/** La partie ouverte (ou les parties d'une soirée) : ce qu'on peut en faire, ses kills sur une frise, ses séries en images. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameView(state: UiState, session: SessionState, actions: UiActions, modifier: Modifier = Modifier) {
    val free = state.job == null
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        BackToGames(actions)
        val kills = session.eventCounts["kill"] ?: 0
        FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f).widthIn(min = 320.dp)) {
                Text(gameTitle(session), style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val length = session.sessions.fold(Duration.ZERO) { acc, s -> acc + s.media.duration }
                val counts = session.eventCounts.filterKeys { it in TITLE_EVENTS }
                Text(listOfNotNull(clock(length), eventsLabel(counts).ifEmpty { null }).joinToString(" · "), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = actions::openMontage, enabled = free && kills > 0) { Text(tr("ui.game.kills.title")) }
                OutlinedButton(onClick = actions::openReactionMontage, enabled = free) { Text(tr("ui.game.reactions.title")) }
                OutlinedButton(onClick = actions::openMoments, enabled = free) { Text(tr("ui.game.moments.title")) }
            }
        }
        if (session.profileChanged) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("ui.settings.profileChanged"), style = MaterialTheme.typography.bodyMedium, color = Palette.accent, modifier = Modifier.weight(1f))
                Button(onClick = actions::analyze, enabled = state.canAnalyze) { Text(tr("ui.settings.reanalyze")) }
            }
        }
        LostCaptureCard(state, actions)
        ExportResultCard(state, actions)
        if (kills > 0) KillLine(session, actions)
        val streaks = session.streaks
        when {
            streaks == null -> Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            streaks.isEmpty() -> Text(tr("ui.game.kills.none"), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted)
            else -> Streaks(session, streaks, state, actions)
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ProfilePicker(state, actions, Modifier.width(330.dp))
            OutlinedButton(onClick = actions::addSources, enabled = free) { Text(tr("ui.source.addVideos")) }
            Spacer(Modifier.weight(1f))
            session.entries.singleOrNull()?.let { e -> LinkText(tr("ui.library.forgetConfirm"), enabled = free) { actions.askForget(e.file) } }
        }
    }
}

/** Ce qui se compte dans le titre d'une partie : les tirs et les rires ne servent qu'à la détection. */
private val TITLE_EVENTS = setOf("kill", "death", "assist", "headshot")

private fun gameTitle(session: SessionState): String {
    if (session.multiple) return tr("ui.game.titleMany", "count" to session.entries.size)
    val media = session.entries.first().session.media
    val at = media.recordedAt?.atZone(ZoneId.systemDefault()) ?: return media.path.name.substringBeforeLast('.')
    return (I18n.date(at, "format.date.long") + tr("format.listComma") + I18n.date(at, "format.time")).replaceFirstChar { it.titlecase(I18n.locale) }
}

/** Un trait par kill, parties bout à bout ; cliquer lit la vidéo à cet endroit. */
@Composable
private fun KillLine(session: SessionState, actions: UiActions) {
    Row(Modifier.fillMaxWidth().height(40.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        session.entries.forEachIndexed { entry, e ->
            val length = e.session.media.duration
            val kills = remember(e.session) { e.session.timeline.events.filter { it.kind == "kill" }.map { it.at } }
            Canvas(
                Modifier.weight(length.inWholeMilliseconds.coerceAtLeast(1).toFloat()).fillMaxHeight().pointerInput(e.file) {
                    detectTapGestures { tap -> play(actions, entry, length * (tap.x / size.width).toDouble()) }
                },
            ) {
                drawRoundRect(Palette.surfaceHigh, Offset(0f, size.height / 2 - 3.dp.toPx()), Size(size.width, 6.dp.toPx()), CornerRadius(3.dp.toPx()))
                val w = 4.dp.toPx()
                kills.forEach { at -> drawRoundRect(Palette.accent, Offset(((size.width - w) * (at / length)).toFloat(), 0f), Size(w, size.height), CornerRadius(w / 2)) }
            }
        }
    }
}

private val LEAD = 3.seconds

private fun play(actions: UiActions, entry: Int, at: Duration) {
    actions.scrubSource(entry, at.coerceAtLeast(Duration.ZERO))
    actions.scrubSourceEnd(play = true)
}

/** Les séries de la partie en images, les plus grosses d'abord ; cliquer la lit. Six d'abord, toutes sur demande. */
@Composable
private fun Streaks(session: SessionState, streaks: List<FoundMoment>, state: UiState, actions: UiActions) {
    var all by remember(session.entries.first().file) { mutableStateOf(false) }
    val sorted = remember(streaks) { streaks.sortedWith(compareByDescending<FoundMoment> { it.kills.size }.thenByDescending { it.rank }) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        (if (all) sorted else sorted.take(FIRST_STREAKS)).chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { m ->
                    Box(
                        Modifier.weight(1f).aspectRatio(16f / 9).clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { play(actions, session.entries.indexOfFirst { it.file == m.sessionFile }.coerceAtLeast(0), m.kills.first() - LEAD) },
                    ) {
                        WallPicture(SearchState.key(m), state.pictures, actions, Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(PICTURE_SHADE))
                        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = 13.dp, vertical = 10.dp), verticalAlignment = Alignment.Bottom) {
                            BigCount(tr("ui.count.kills", "count" to m.kills.size), 35.sp, 17.sp, Modifier.weight(1f), Color.White)
                            Text(
                                listOfNotNull(tr("video.ace").takeIf { m.ace }, tr("video.clutch").takeIf { m.clutch }, clock(m.kills.first())).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium, color = Color.White,
                            )
                        }
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (sorted.size > FIRST_STREAKS) LinkText(if (all) tr("ui.game.streaksLess") else tr("ui.game.streaksAll", "count" to sorted.size)) { all = !all }
    }
}

private const val FIRST_STREAKS = 6

// ================================================================================================== vidéos faites

/** La dernière vidéo faite de cette partie : lire, publier, ouvrir ; avertissements et question du rythme dessous. */
@Composable
fun ExportResultCard(state: UiState, actions: UiActions) {
    val result = state.lastExport ?: return
    Surface(shape = RoundedCornerShape(12.dp), color = Palette.surface) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
