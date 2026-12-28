package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.highlights.core.InputException
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.RelocatedCapture
import dev.highlights.pipeline.movedTo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** Résultat de « Retrouver le fichier » : [videos] rattachées, [lost] analyses demandées dont la capture manque encore. */
data class RelocationDone(val videos: Int, val lost: List<Path> = emptyList())

/**
 * « Retrouver le fichier », appelé par [AppController] : demande où est la capture, la fait rattacher par
 * [dev.highlights.pipeline.CaptureRelocator], puis met à jour la partie ouverte sans la rouvrir (réglages, moments et
 * montage en cours restent).
 */
internal class RelocationController(
    private val state: MutableStateFlow<UiState>,
    private val platform: Platform,
    private val pipeline: () -> HighlightPipeline?,
    private val run: (title: String, block: suspend () -> Unit) -> Unit,
    /** Enregistre la partie ouverte : une sauvegarde différée réécrirait sinon l'ancien chemin. */
    private val saveOpen: suspend () -> Unit,
    /** Ce qui dépend des captures est à relire (bibliothèque, vignettes, plan du montage). */
    private val onMoved: () -> Unit,
) {
    fun find(sessionFiles: List<Path>) {
        val p = pipeline() ?: return
        val s = state.value
        // Un export en attente enregistre la session telle qu'il l'a reçue : il remettrait l'ancien chemin.
        if (s.job != null || s.jobs.any { it.active && !it.auto }) {
            return state.update { it.copy(error = ErrorInfo(tr("ui.error.sourceMissingTitle"), tr("ui.relocate.busy"))) }
        }
        val lost = sessionFiles.mapNotNull { file -> sourceOf(s, file)?.takeUnless { it.exists() } }
        val first = lost.firstOrNull() ?: return refresh()
        val dir = generateSequence(first.parent) { it.parent }.firstOrNull { it.isDirectory() }
        val picked = platform.chooseVideo(dir, tr("ui.relocate.choose", "name" to first.name)) ?: return
        state.update { it.copy(error = null, relocation = null) }
        run(tr("ui.relocate.job")) {
            saveOpen()
            val result = try {
                p.relocator.relocate(sessionFiles, picked)
            } catch (e: InputException) {
                // Pas la bonne vidéo : la boîte garde le bouton, pour en montrer une autre.
                state.update { it.copy(error = ErrorInfo(tr("ui.error.sourceMissingTitle"), e.localizedMessage, lost = sessionFiles)) }
                return@run
            }
            apply(result.moved)
            saveOpen()
            val moved = result.moved.map { it.sessionFile }.toSet()
            val left = sessionFiles.filter { it.toAbsolutePath().normalize() !in moved && sourceOf(state.value, it)?.exists() == false }
            state.update { it.copy(relocation = RelocationDone(result.videos, left)) }
            refresh()
        }
    }

    fun close() = state.update { it.copy(relocation = null) }

    /** Captures introuvables de la partie ouverte ; l'écran les signale tant qu'elles manquent. */
    fun checkOpen(): Set<Path> {
        val lost = state.value.session?.sessions.orEmpty().map { it.media.path }.filterNot { it.exists() }.toSet()
        state.update { it.copy(lostCaptures = lost) }
        return lost
    }

    /**
     * Analyses dont la capture introuvable est citée par une ligne de [error] (message, puis détails). Les erreurs citent les captures par leur chemin
     * entier, dans toutes les langues ; celle d'un traitement de la file n'est plus qu'un texte quand on l'ouvre.
     */
    fun lostIn(error: List<String>): List<Path> {
        fun cites(path: Path) = path.toString().let { text -> error.any { text in it } }
        val s = state.value
        val open = s.session?.entries.orEmpty().map { it.file to it.session.media.path }
        // Seule erreur de captures absentes qui n'en nomme aucune : ce sont celles de la partie ouverte.
        val unnamed = error.first() == tr("error.recap.capturesMissing")
        val cited = open.filter { (_, path) -> unnamed || cites(path) } +
            s.library.map { it.sessionFile to it.source }.filter { (_, path) -> cites(path) }
        return cited.filterNot { (_, path) -> path.exists() }.map { it.first }.distinct().also { if (it.isNotEmpty()) checkOpen() }
    }

    private fun refresh() {
        checkOpen()
        onMoved()
    }

    private fun sourceOf(s: UiState, sessionFile: Path): Path? =
        s.session?.entries?.firstOrNull { it.file == sessionFile }?.session?.media?.path ?: s.library.firstOrNull { it.sessionFile == sessionFile }?.source

    /** La partie ouverte suit ses captures en mémoire, sans perdre ce qui vient d'y être retouché. */
    private fun apply(moved: List<RelocatedCapture>) {
        val bySession = moved.associateBy { it.sessionFile }
        val bySource = moved.associate { it.from to it.to }
        state.update { s ->
            s.copy(
                session = s.session?.let { open ->
                    open.copy(entries = open.entries.map { e -> bySession[e.file.toAbsolutePath().normalize()]?.let { e.copy(session = e.session.movedTo(it.to)) } ?: e })
                },
                sources = s.sources.map { src -> bySource[src.path]?.let { to -> src.copy(path = to, media = src.media.copy(path = to)) } ?: src },
            )
        }
    }
}

/** Bandeau de la partie ouverte et des parcours de montage tant qu'une de ses captures manque. */
@Composable
fun LostCaptureCard(state: UiState, actions: UiActions) {
    val lost = state.session?.entries.orEmpty().filter { it.session.media.path in state.lostCaptures }
    if (lost.isEmpty()) return
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.danger)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("ui.relocate.missing", "count" to lost.size), style = MaterialTheme.typography.bodyMedium, color = Palette.danger)
                Text(tr("ui.relocate.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
            }
            Spacer(Modifier.width(12.dp))
            Button(onClick = { actions.findCapture(lost.map { it.file }) }, enabled = state.job == null) { Text(tr("ui.relocate.find")) }
        }
    }
}

/** Combien de vidéos ont été retrouvées, et s'il en manque encore : montrer un autre dossier. */
@Composable
fun RelocationDialog(done: RelocationDone, actions: UiActions) {
    AlertDialog(
        onDismissRequest = actions::closeRelocation,
        title = { Text(tr("ui.relocate.doneTitle")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (done.videos == 0) tr("ui.relocate.nothing") else tr("ui.relocate.found", "count" to done.videos))
                if (done.lost.isNotEmpty()) Text(tr("ui.relocate.stillMissing", "count" to done.lost.size), color = Palette.danger)
            }
        },
        confirmButton = {
            if (done.lost.isEmpty()) Button(onClick = actions::closeRelocation) { Text(tr("ui.common.ok")) }
            else Button(onClick = { actions.findCapture(done.lost) }) { Text(tr("ui.relocate.find")) }
        },
        dismissButton = {
            if (done.lost.isNotEmpty()) TextButton(onClick = actions::closeRelocation) { Text(tr("ui.common.close")) }
        },
    )
}
