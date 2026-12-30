package dev.highlights.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.EditStyle
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.ModelPackId
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private val log = KotlinLogging.logger {}

/** Un paquet à télécharger tel que les réglages (et l'étape « Musique » du montage, pour les morceaux) le montrent. */
data class ModelPackUi(
    val id: ModelPackId,
    val installed: Boolean,
    /** Taille du paquet entier, en octets. */
    val size: Long,
    /** Ce qui reste à télécharger (moins que [size] si une partie est déjà là). */
    val missingBytes: Long,
    /** Téléchargement mis dans la file des traitements (son numéro), s'il y en a un. */
    val queueId: Long? = null,
)

/**
 * Question posée avant un export story quand un paquet de sous-titres manque : lesquels télécharger ([chosen]), et
 * ne plus demander ([dontAsk]). L'export part juste derrière les téléchargements (la file en fait un à la fois).
 */
data class ModelsPrompt(
    val missing: List<ModelPackId>,
    val chosen: Set<ModelPackId>,
    val dontAsk: Boolean = false,
)

/** Préférences des téléchargements (`~/.highlights/models.json`) : ne plus poser la question à l'export. */
@Serializable
data class ModelsPrefs(val dontAsk: Boolean = false)

class ModelsPrefsStore(private val file: Path) {
    fun load(): ModelsPrefs = runCatching {
        if (!file.exists()) ModelsPrefs() else dev.highlights.core.session.SessionStore.json.decodeFromString(ModelsPrefs.serializer(), file.readText())
    }.onFailure { log.warn { "Préférences des téléchargements illisibles ($file) : ${it.message}" } }.getOrDefault(ModelsPrefs())

    fun save(prefs: ModelsPrefs) {
        runCatching {
            file.parent?.createDirectories()
            file.writeText(dev.highlights.core.session.SessionStore.json.encodeToString(ModelsPrefs.serializer(), prefs))
        }.onFailure { log.warn { "Préférences des téléchargements non enregistrées ($file) : ${it.message}" } }
    }

    companion object {
        val DEFAULT_FILE: Path = Path.of(System.getProperty("user.home"), ".highlights", "models.json")
    }
}

/**
 * Logique des paquets de sous-titres, appelée par [AppController] : état des paquets, téléchargements dans la file
 * (annulables, repris où ils s'étaient arrêtés), question posée avant un export qui en aurait besoin.
 */
internal class ModelsController(
    private val state: MutableStateFlow<UiState>,
    private val prefs: ModelsPrefsStore,
    private val pipeline: () -> HighlightPipeline?,
    /** Un paquet vient d'être installé. */
    private val installed: (ModelPackId) -> Unit = {},
    private val enqueue: (title: String, block: suspend (ProgressReporter) -> Path?) -> Long,
) {
    private val downloads = ConcurrentHashMap<ModelPackId, Long>()

    /** Relit ce qui est installé (au chargement de la configuration, après chaque téléchargement). */
    fun refresh() {
        val p = pipeline() ?: return
        val packs = runCatching { p.modelPacks() }.onFailure { log.warn(it) { "État des paquets de sous-titres illisible" } }.getOrDefault(emptyList())
        state.update { s -> s.copy(models = packs.map { ModelPackUi(it.id, it.installed, it.size, it.missingBytes, downloads[it.id]) }) }
    }

    private fun downloading(id: ModelPackId): Boolean =
        downloads[id]?.let { queued -> state.value.jobs.any { it.id == queued && it.active } } == true

    fun download(id: ModelPackId) {
        val p = pipeline() ?: return
        if (downloading(id)) return
        val queued = enqueue(tr("ui.models.job", "pack" to tr(nameKey(id)))) { progress ->
            try {
                p.downloadModels(id, progress)
            } finally {
                refresh()
            }
            installed(id)
            null
        }
        downloads[id] = queued
        refresh()
    }

    /**
     * Vrai si la question est posée (l'export attendra la réponse) : style story avec sous-titres, un paquet manque,
     * ni déjà en téléchargement ni « ne plus demander ».
     */
    fun ask(sessions: List<Session>, style: EditStyle): Boolean {
        if (prefs.load().dontAsk) return false
        val p = pipeline() ?: return false
        val missing = runCatching { p.missingModelPacks(sessions, style) }.getOrDefault(emptyList()).filterNot(::downloading)
        if (missing.isEmpty()) return false
        // Le petit paquet coché d'office ; le gros (4,7 Go) seulement si on le demande.
        val chosen = missing.filter { it == ModelPackId.SUBTITLES }.toSet().ifEmpty { setOf(missing.first()) }
        state.update { it.copy(modelsPrompt = ModelsPrompt(missing, chosen)) }
        return true
    }

    fun toggle(id: ModelPackId) = state.update { s ->
        s.copy(modelsPrompt = s.modelsPrompt?.let { pr -> pr.copy(chosen = if (id in pr.chosen) pr.chosen - id else pr.chosen + id) })
    }

    fun setDontAsk(value: Boolean) = state.update { s -> s.copy(modelsPrompt = s.modelsPrompt?.copy(dontAsk = value)) }

    /** Télécharger ce qui est coché, puis [export] (placé derrière dans la file). */
    fun confirm(export: () -> Unit) {
        val prompt = state.value.modelsPrompt ?: return
        close(prompt)
        prompt.chosen.forEach(::download)
        export()
    }

    /** Exporter sans télécharger. */
    fun skip(export: () -> Unit) {
        val prompt = state.value.modelsPrompt ?: return
        close(prompt)
        export()
    }

    /** Fermer sans rien faire (ni téléchargement, ni export). */
    fun cancel() = state.update { it.copy(modelsPrompt = null) }

    private fun close(prompt: ModelsPrompt) {
        if (prompt.dontAsk) prefs.save(prefs.load().copy(dontAsk = true))
        state.update { it.copy(modelsPrompt = null) }
    }

    companion object {
        fun nameKey(id: ModelPackId) = "ui.models.pack.${id.name.lowercase()}"
    }
}

/** Taille lisible d'un paquet, en Go (un chiffre après la virgule). */
private fun gigabytes(bytes: Long): String = I18n.decimal(bytes / 1e9, 1)

/** Téléchargements des réglages : les deux paquets des sous-titres, puis celui des morceaux, leur état et un bouton. */
@Composable
fun ModelsSection(state: UiState, actions: UiActions) {
    if (state.models.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Spacer(Modifier.height(2.dp))
        Text(tr("ui.models.title"), style = MaterialTheme.typography.labelLarge)
        Text(tr("ui.models.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        state.models.filter { it.id != ModelPackId.SONGS }.forEach { ModelPackRow(it, state, actions) }
        state.models.firstOrNull { it.id == ModelPackId.SONGS }?.let {
            Spacer(Modifier.height(8.dp))
            Text(tr("ui.flow.songPins.title"), style = MaterialTheme.typography.labelLarge)
            ModelPackRow(it, state, actions)
        }
    }
}

@Composable
internal fun ModelPackRow(pack: ModelPackUi, state: UiState, actions: UiActions) {
    val job = state.jobs.firstOrNull { it.id == pack.queueId && it.active }
    val key = ModelsController.nameKey(pack.id)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(tr(key), style = MaterialTheme.typography.bodyMedium)
        Text(tr("$key.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        when {
            pack.installed -> Text(tr("ui.models.ready"), style = MaterialTheme.typography.bodySmall, color = Palette.success)
            job != null -> {
                Text(
                    if (job.status == JobStatus.WAITING) tr("ui.models.waiting")
                    else tr("ui.models.downloading", "percent" to I18n.percent(job.fraction)),
                    style = MaterialTheme.typography.bodySmall,
                )
                LinearProgressIndicator(progress = { job.fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
            }
            else -> OutlinedButton(onClick = { actions.downloadModels(pack.id) }) {
                Text(
                    if (pack.missingBytes < pack.size) tr("ui.models.resume", "size" to gigabytes(pack.missingBytes))
                    else tr("ui.models.download", "size" to gigabytes(pack.size)),
                )
            }
        }
    }
}

/** Question avant un export story qui aurait des sous-titres : télécharger d'abord, ou exporter sans. */
@Composable
fun ModelsPromptDialog(prompt: ModelsPrompt, packs: List<ModelPackUi>, actions: UiActions) {
    AlertDialog(
        onDismissRequest = actions::cancelModelsPrompt,
        title = { Text(tr("ui.models.prompt.title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("ui.models.prompt.body"))
                prompt.missing.forEach { id ->
                    val pack = packs.firstOrNull { it.id == id }
                    Row(Modifier.fillMaxWidth().clickable { actions.toggleModelsPack(id) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = id in prompt.chosen, onCheckedChange = { actions.toggleModelsPack(id) })
                        Column {
                            Text(tr("ui.models.prompt.pack", "pack" to tr(ModelsController.nameKey(id)), "size" to gigabytes(pack?.missingBytes ?: 0)))
                            Text(tr("${ModelsController.nameKey(id)}.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { actions.setModelsDontAsk(!prompt.dontAsk) }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = prompt.dontAsk, onCheckedChange = actions::setModelsDontAsk)
                    Text(tr("ui.models.prompt.dontAsk"), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(onClick = actions::confirmModelsPrompt, enabled = prompt.chosen.isNotEmpty()) { Text(tr("ui.models.prompt.download")) }
        },
        dismissButton = {
            TextButton(onClick = actions::skipModelsPrompt) { Text(tr("ui.models.prompt.skip")) }
        },
    )
}
