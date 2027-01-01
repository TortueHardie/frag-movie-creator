package dev.highlights.ui

import dev.highlights.core.i18n.tr
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import java.net.URI
import java.nio.file.Path
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
fun App(state: UiState, actions: UiActions, jobsOpenAtStart: Boolean = false) {
    // Glisser-déposer géré par Compose : une DropTarget AWT posée sur la fenêtre ne reçoit rien, le canevas Compose intercepte.
    var dragging by remember { mutableStateOf(false) }
    // File des traitements ouverte depuis le bas du menu.
    var jobsOpen by remember { mutableStateOf(jobsOpenAtStart) }
    val dropTarget = remember(actions) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dragging = true }
            override fun onExited(event: DragAndDropEvent) { dragging = false }
            override fun onEnded(event: DragAndDropEvent) { dragging = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dragging = false
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty().mapNotNull(::droppedPath)
                if (files.isEmpty()) return false
                actions.dropFiles(files)
                return true
            }
        }
    }
    // Changer de langue recompose tout : chaque tr() relit le texte dans la nouvelle langue.
    key(state.language) {
    HighlightsTheme {
        // Surface racine : fournit la couleur de texte par défaut (sinon noire sur fond sombre).
        Surface(
            Modifier.fillMaxSize().dragAndDropTarget(shouldStartDragAndDrop = { it.dragData() is DragData.FilesList }, target = dropTarget),
            color = Palette.background,
            contentColor = Palette.text,
        ) {
        // Premier lancement : l'écran d'accueil prend toute la fenêtre jusqu'à ce qu'on le termine ou le passe.
        if (state.setup != null) FirstRunView(state.setup, state, actions) else
        Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
            // Menu de gauche : parties, moments, vidéos, stats, ton style, réglages, et les traitements en cours (ouvrent la file).
            NavRail(state, actions, jobsOpen, onJobs = { jobsOpen = !jobsOpen })
            Column(Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp, end = 26.dp, top = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                state.update?.let { UpdateCard(it, busy = state.job != null, actions) }
                // Traitement qui occupe l'écran (lecture d'une vidéo, analyse) : on attend avec lui.
                state.job?.let { JobCard(it, actions) }
                val session = state.session
                if (state.job == null) {
                    when {
                        state.settingsOpen -> SettingsView(state, actions, Modifier.weight(1f))
                        state.search != null -> MomentsWallView(state.search, state, actions, Modifier.weight(1f))
                        state.newGame != null -> NewGameView(state.newGame, actions, busy = state.job != null, modifier = Modifier.weight(1f))
                        state.stats != null -> StatsView(state.stats, state, actions, Modifier.weight(1f))
                        state.videosOpen -> VideosView(state, actions, Modifier.weight(1f))
                        state.taste != null -> TasteView(state.taste, state, actions, Modifier.weight(1f))
                        session != null -> GameView(state, session, actions, Modifier.weight(1f))
                        state.sources.isNotEmpty() -> PendingGameView(state, actions, Modifier.weight(1f))
                        else -> GamesView(state, actions, Modifier.weight(1f))
                    }
                }
            }
        }
        if (jobsOpen) JobsDrawer(state.jobs, actions, onClose = { jobsOpen = false }, Modifier.align(Alignment.BottomStart).padding(start = NAV_WIDTH + 12.dp, bottom = 16.dp))
        }
        if (dragging) {
            Box(
                Modifier.fillMaxSize().background(Palette.background.copy(alpha = 0.85f)).border(BorderStroke(3.dp, Palette.accent)),
                contentAlignment = Alignment.Center,
            ) {
                Text(tr("ui.app.dropHere"), style = MaterialTheme.typography.titleLarge, color = Palette.accent)
            }
        }
        }
        state.forget?.let { ForgetDialog(it, actions) }
        state.introDialog?.let { IntroDialog(it, state.introCards, actions) }
        state.quitConfirm?.let { QuitDialog(it, actions) }
        state.modelsPrompt?.let { ModelsPromptDialog(it, state.models, actions) }
        state.variants?.let { VariantsWindow(it, state.job != null, actions) }
        state.player?.let { p -> actions.videoPlayer?.let { dev.highlights.ui.player.VideoPlayerWindow(p, it, actions) } }
        // Le parcours du montage, une seule fenêtre (l'éditeur sur la musique en est l'étape 3).
        state.montage?.let { m -> MontageFlowWindow(m, state, actions) }
        // Le parcours « Meilleurs moments » (ses réglages étaient dans le panneau de gauche).
        state.moments?.let { step -> state.session?.let { session -> MomentsFlowWindow(step, state, session, actions) } }
        state.publish?.let { PublishDialog(it, actions) }
        state.error?.let { ErrorDialog(it, actions) }
        state.relocation?.let { RelocationDialog(it, actions) }
        state.memoryWarning?.let { MemoryDialog(it, actions) }
        state.report?.let { ReportDialog(it, actions) }
        if (state.report == null) state.crash?.let { CrashDialog(it, actions) }
    }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.titleSmall, color = Palette.textMuted, modifier = Modifier.fillMaxWidth())
}

/** Les fichiers déposés arrivent sous forme d'URI ("file:/C:/…") ou, selon la source, de chemin brut. */
internal fun droppedPath(value: String): Path? =
    runCatching { if (value.startsWith("file:")) Path.of(URI(value)) else Path.of(value) }.getOrNull()
