package dev.highlights.ui

import dev.highlights.montage.ThumbnailStyle
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.pipeline.AnalyzeOptions
import dev.highlights.pipeline.Evening
import dev.highlights.pipeline.EveningPlanner
import dev.highlights.pipeline.FolderWatcher
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.MontageOptions
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.name

private val log = KotlinLogging.logger {}

/** Dossier surveillé (analyse des nouvelles captures) et montage automatique des soirées. */
internal class WatchController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val clock get() = app.clock
    private val musicPrefs get() = app.musicPrefs
    private val platform get() = app.platform
    private val scope get() = app.scope
    private val state get() = app.state
    private val watchInterval get() = app.watchInterval
    private val watchPrefs get() = app.watchPrefs
    private val watchSettle get() = app.watchSettle

    /** Analyse du dossier surveillé en attente dans la file, par traitement : annulée, sa capture sort de l'attente. */
    val watchJobs = java.util.concurrent.ConcurrentHashMap<Long, Path>()

    /** Soirées déjà mises en file : la vérification suivante ne les remet pas. */
    private val queuedEvenings: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    var watchJob: Job? = null
    private var watchSettings: WatchPrefs? = null
    private var watcher: FolderWatcher? = null
    /** Prochaine relecture des soirées (null : à la prochaine analyse en fond) ; voir [checkEvenings]. */
    @Volatile
    private var eveningCheckAt: Instant? = null

    // ---------------------------------------------------------------- dossier surveillé

    fun chooseWatchFolder() {
        val initial = state.value.watch.folder ?: state.value.source?.path?.parent
        val folder = platform.chooseDirectory(initial, tr("ui.dialog.watchFolder")) ?: return
        watchFrom(folder)
    }

    /** Surveille [folder] ; les captures déjà présentes ne sont pas analysées d'office, seulement celles qui arrivent. */
    fun watchFrom(folder: Path) {
        val normalized = folder.toAbsolutePath().normalize()
        // Même dossier déjà surveillé : rien à changer (garde le montage des soirées et son historique).
        if (watchSettings?.folder == normalized) return
        val prefs = WatchPrefs(normalized, Instant.now())
        watchPrefs.save(prefs)
        startWatching(prefs)
    }

    fun stopWatching() {
        watchJob?.cancel()
        watchJob = null
        watchSettings = null
        watcher = null
        watchPrefs.save(null)
        _state.update { it.copy(watch = WatchState(fresh = it.watch.fresh)) }
    }

    // ---------------------------------------------------------------- montage automatique des soirées

    private fun updateEvenings(change: (EveningAuto) -> EveningAuto) {
        val prefs = watchSettings ?: return
        val next = prefs.copy(evenings = change(prefs.evenings))
        watchSettings = next
        watchPrefs.save(next)
        _state.update { it.copy(watch = it.watch.copy(evenings = next.evenings)) }
    }

    fun setEveningMontage(enabled: Boolean) {
        updateEvenings { it.copy(enabled = enabled) }
        if (enabled) eveningCheckAt = clock()
        _state.update { it.copy(watch = it.watch.copy(eveningProblem = if (enabled && musicPrefs.library() == null) tr("ui.evening.noLibrary") else null)) }
    }

    fun setEveningDelay(text: String) {
        _state.update { it.copy(watch = it.watch.copy(eveningDelayText = text)) }
        val delay = I18n.parseDuration(text)?.takeIf { it.isPositive() } ?: return
        updateEvenings { it.copy(delay = delay) }
        eveningCheckAt = clock()
    }

    fun setEveningMinKills(count: Int) {
        updateEvenings { it.copy(minKills = count.coerceAtLeast(0)) }
        eveningCheckAt = clock()
    }

    fun setEveningStyle(id: String?) = updateEvenings { it.copy(style = id) }

    fun openLastEvening() {
        state.value.watch.lastEvening?.video?.let(platform::open)
    }

    /**
     * Monte les soirées finies, s'il y en a. La bibliothèque n'est relue qu'au moment prévu ([eveningCheckAt] : après
     * une analyse en fond, puis quand la prochaine soirée en attente sera finie), pas à chaque passage sur le dossier.
     * Rien tant qu'une capture s'écrit, qu'une analyse attend ou qu'un traitement lancé à la main tourne.
     */
    private suspend fun checkEvenings(p: HighlightPipeline) {
        val auto = watchSettings?.evenings ?: return
        if (!auto.enabled) return
        val at = eveningCheckAt ?: return
        val now = clock()
        if (now.isBefore(at)) return
        // Une capture s'écrit, attend son analyse ou est en cours d'analyse : la soirée n'est peut-être pas finie.
        if (watcher?.writing() == true || state.value.watch.pending.isNotEmpty() || state.value.watch.current != null) return
        val arrived = auto.arrived
        val eligible = { e: Evening -> e.sources.any { it.toAbsolutePath().normalize() in arrived } }
        val evenings = runCatching { p.evenings() }.onFailure { log.warn(it) { "Soirées illisibles" } }.getOrDefault(emptyList())
        val due = EveningPlanner.due(evenings, p.eveningHistory::done, now, auto.delay, auto.minKills, eligible, busy = false)
        eveningCheckAt = EveningPlanner.nextCheck(evenings, p.eveningHistory::done, now, auto.delay, auto.minKills, eligible)
        // Chaque soirée due passe par la file, comme un montage lancé à la main ; une seule fois.
        for (e in due) {
            val key = "${e.date}/${e.profileId}"
            if (!queuedEvenings.add(key)) continue
            val label = tr("ui.evening.label", "date" to I18n.date(e.date, "format.date.dayMonth"))
            val lastUpdate = AtomicLong(0)
            app.enqueue(tr("ui.jobs.evening", "evening" to label), auto = true, onProgress = { snap ->
                val now = System.currentTimeMillis()
                if (now - lastUpdate.getAndUpdate { prev -> if (now - prev >= 250) now else prev } >= 250) {
                    _state.update { s -> s.copy(watch = s.watch.copy(montageFraction = snap.fraction)) }
                }
            }) { progress ->
                try {
                    montageEvening(p, e, progress)
                } finally {
                    queuedEvenings.remove(key)
                }
            }
        }
    }

    private suspend fun montageEvening(p: HighlightPipeline, evening: Evening, progress: ProgressReporter): Path? {
        val music = musicPrefs.library()
        if (music == null) {
            // Pas de dossier de musiques : rien à monter, l'utilisateur le voit dans la carte (pas de notification).
            _state.update { it.copy(watch = it.watch.copy(eveningProblem = tr("ui.evening.noLibrary"))) }
            eveningCheckAt = null
            return null
        }
        val label = tr("ui.evening.label", "date" to I18n.date(evening.date, "format.date.dayMonth"))
        _state.update { it.copy(watch = it.watch.copy(montaging = label, montageFraction = 0.0, eveningProblem = null)) }
        try {
            val s = state.value
            log.info { "Montage de la soirée du ${evening.date} (${evening.game}) : ${evening.sessionFiles.size} partie(s), ${evening.kills} kills" }
            val result = p.eveningMontage(
                evening,
                music,
                MontageOptions(
                    formats = OutputFormat.entries.filter { it in s.settings.formats },
                    platform = s.settings.platform,
                    outputDir = s.settings.outputDir,
                    fromStartMusics = musicPrefs.fromStartMusics(),
                    muteVoices = musicPrefs.muteVoices(),
                    thumbnail = ThumbnailStyle.DEFAULT,
                    style = EveningPlanner.style(watchSettings?.evenings?.style, runCatching { p.montageStyles.default }.getOrNull()),
                ),
                progress,
            )
            val video = result.videos.values.firstOrNull()
            val text = tr("ui.evening.ready", "date" to I18n.date(evening.date, "format.date.dayMonth"), "count" to evening.kills)
            _state.update { it.copy(watch = it.watch.copy(lastEvening = EveningReady(text, video))) }
            platform.notify(tr("ui.evening.notifyTitle"), text) { video?.let(platform::open) }
            return video
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Retenue comme faite (voir [HighlightPipeline.eveningMontage]) : pas de nouvel essai toutes les 5 s. Dite
            // dans la carte du dossier surveillé, et dans la file (échec lisible).
            log.error(e) { "Montage de la soirée du ${evening.date} impossible" }
            _state.update { s -> s.copy(watch = s.watch.copy(eveningProblem = tr("ui.evening.failed", "date" to label, "detail" to (e.localizedMessage ?: e.toString())))) }
            throw e
        } finally {
            _state.update { s -> s.copy(watch = s.watch.copy(montaging = null, montageFraction = 0.0)) }
        }
    }

    /**
     * Passe régulièrement sur le dossier et analyse en fond chaque nouvelle capture terminée, une à la fois et jamais
     * pendant un traitement lancé à la main. Seulement l'analyse : l'export se fait ensuite depuis la liste.
     */
    fun startWatching(prefs: WatchPrefs) {
        watchJob?.cancel()
        val watcher = FolderWatcher(prefs.folder, prefs.since, watchSettle)
        this.watcher = watcher
        watchSettings = prefs
        // Au lancement, une soirée finie pendant que l'application était fermée se monte aussitôt.
        eveningCheckAt = clock()
        _state.update {
            it.copy(
                watch = WatchState(
                    folder = prefs.folder, fresh = it.watch.fresh, evenings = prefs.evenings, eveningDelayText = I18n.duration(prefs.evenings.delay),
                    eveningStyles = backend?.pipeline?.let { p -> runCatching { p.montageStyles }.getOrNull() } ?: dev.highlights.core.model.MontageStyles.NONE,
                ),
            )
        }
        log.info { "Surveillance de ${prefs.folder} (captures depuis ${prefs.since})" }
        watchJob = scope.launch(Dispatchers.IO) {
            while (true) {
                backend?.pipeline?.let { p ->
                    val found = watcher.poll { file -> p.library.contains(file) || file in state.value.watch.pending }
                    if (found.isNotEmpty()) {
                        log.info { "Nouvelle(s) capture(s) : ${found.joinToString { it.name }}" }
                        _state.update { it.copy(watch = it.watch.copy(pending = it.watch.pending + found)) }
                        // Chaque capture passe par la file : jamais en même temps qu'un export ou un montage.
                        for (file in found) {
                            val lastUpdate = AtomicLong(0)
                            val id = app.enqueue(tr("ui.jobs.watchAnalyze", "name" to file.name), auto = true, onProgress = { snap ->
                                val now = System.currentTimeMillis()
                                if (now - lastUpdate.getAndUpdate { prev -> if (now - prev >= 250) now else prev } >= 250) {
                                    _state.update { s -> s.copy(watch = s.watch.copy(fraction = snap.fraction)) }
                                }
                            }) { progress -> analyzeInBackground(p, file, progress); null }
                            watchJobs[id] = file
                        }
                    }
                    checkEvenings(p)
                }
                delay(watchInterval)
            }
        }
    }

    private suspend fun analyzeInBackground(p: HighlightPipeline, file: Path, progress: ProgressReporter) {
        watchJobs.entries.removeIf { it.value == file }
        _state.update { it.copy(watch = it.watch.copy(current = file, fraction = 0.0, pending = it.watch.pending - setOf(file))) }
        try {
            val outcome = p.analyze(file, AnalyzeOptions(outputDir = state.value.settings.outputDir), progress)
            val sessionFile = outcome.sessionFile.toAbsolutePath().normalize()
            // Capture arrivée pendant que le montage des soirées est actif : sa soirée se montera une fois finie.
            if (watchSettings?.evenings?.enabled == true) {
                val key = file.toAbsolutePath().normalize()
                updateEvenings { it.copy(arrived = (it.arrived.plusElement(key)).toList().takeLast(EveningAuto.KEEP_ARRIVED).toSet()) }
                eveningCheckAt = clock()
            }
            _state.update { s -> s.copy(watch = s.watch.copy(fresh = s.watch.fresh + setOf(sessionFile), lastError = null)) }
            app.libraryViews.refreshLibrary()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // En fond, pas de boîte de dialogue : l'échec est signalé au-dessus de la liste, et la capture n'est pas
            // retentée tant qu'elle ne change pas.
            log.error(e) { "Analyse en fond de $file impossible" }
            _state.update { s -> s.copy(watch = s.watch.copy(lastError = tr("ui.error.inFile", "file" to file.name, "detail" to (e.localizedMessage ?: e.toString())))) }
            throw e
        } finally {
            _state.update { s -> s.copy(watch = s.watch.copy(current = null, fraction = 0.0)) }
        }
    }
}
