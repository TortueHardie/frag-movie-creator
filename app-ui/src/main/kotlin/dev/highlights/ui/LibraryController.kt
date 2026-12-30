package dev.highlights.ui

import io.github.oshai.kotlinlogging.KotlinLogging
import dev.highlights.ui.AppController.Companion.MEMORY_ANALYSIS
import dev.highlights.ui.AppController.Companion.MEMORY_EXPORT
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.name

private val log = KotlinLogging.logger {}

/** Analyses enregistrées, recherche de moments et statistiques. */
internal class LibraryController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val scope get() = app.scope
    private val state get() = app.state
    private val thumbnailJob get() = app.thumbnailJob

    // ---------------------------------------------------------------- analyses enregistrées

    fun showLibrary() {
        if (state.value.job != null) return
        state.value.session?.let { current -> scope.launch { app.saveNow(current) } }
        thumbnailJob?.cancel()
        _state.update { it.copy(sources = emptyList(), session = null, lastExport = null) }
        refreshLibrary()
    }

    fun openLibraryItem(sessionFile: Path) {
        _state.update { it.copy(stats = null, search = null, taste = null) }
        app.openSessions(listOf(sessionFile))
    }

    fun toggleLibraryItem(sessionFile: Path) = _state.update { s ->
        s.copy(librarySelection = if (sessionFile in s.librarySelection) s.librarySelection - setOf(sessionFile) else s.librarySelection + setOf(sessionFile))
    }

    fun openLibraryItems(sessionFiles: List<Path>) {
        _state.update { it.copy(stats = null, search = null, taste = null) }
        app.openSessions(sessionFiles)
    }

    fun toggleLibraryItems(sessionFiles: List<Path>) = _state.update { s ->
        val all = sessionFiles.toSet()
        s.copy(librarySelection = if (s.librarySelection.containsAll(all)) s.librarySelection - all else s.librarySelection + all)
    }

    fun toggleClipGroup(key: Path) = _state.update { s ->
        s.copy(openClipGroups = if (key in s.openClipGroups) s.openClipGroups - setOf(key) else s.openClipGroups + setOf(key))
    }

    fun openLibrarySelection() {
        val s = state.value
        app.openSessions(s.library.map { it.sessionFile }.filter { it in s.librarySelection })
    }

    fun askForget(sessionFile: Path) = _state.update { s -> s.copy(forget = s.library.firstOrNull { it.sessionFile == sessionFile }) }

    fun cancelForget() = _state.update { it.copy(forget = null) }

    fun confirmForget() {
        val item = state.value.forget ?: return
        val p = backend?.pipeline ?: return
        _state.update { it.copy(forget = null) }
        scope.launch(Dispatchers.IO) {
            runCatching { p.library.forget(item.sessionFile) }
                .onFailure { log.warn(it) { "Analyse ${item.sessionFile} non oubliée" } }
            refreshLibrary()
        }
    }

    fun refreshLibrary() {
        val p = backend?.pipeline ?: return
        scope.launch(Dispatchers.IO) {
            val items = p.library.entries().map { e ->
                // Heure de début recalculée d'après le nom : un clip FTHRClips analysé avant la lecture de ses noms
                // gardait l'heure de sa sauvegarde, sa fin.
                val name = e.source.fileName?.toString().orEmpty()
                val named = dev.highlights.core.model.RecordingNames.parse(name)
                val start = if (named != null && named.recorder.nameMarksEnd) named.start(e.duration) else e.recordedAt
                LibraryItem(e.source, e.sessionFile, e.profileId, e.analyzedAt, start, e.duration, e.events, e.source.exists(), dev.highlights.core.model.MediaInfo.isClip(name, e.duration))
            }
            _state.update { s ->
                s.copy(library = items, librarySelection = s.librarySelection.filterTo(mutableSetOf()) { f -> items.any { it.sessionFile == f } })
            }
        }
    }

    // ---------------------------------------------------------------- recherche

    fun showSearch() {
        val p = backend?.pipeline ?: return
        _state.update { it.copy(search = SearchState(), stats = null, taste = null, settingsOpen = false) }
        scope.launch {
            try {
                val moments = withContext(Dispatchers.IO) { p.search(dev.highlights.pipeline.MomentQuery()) }
                _state.update { s -> s.copy(search = s.search?.copy(loading = false, moments = moments)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(search = null) }
                app.reportFailure(tr("ui.library.search"), e)
            }
        }
    }

    fun closeSearch() = _state.update { it.copy(search = null) }

    fun updateSearch(change: (SearchState) -> SearchState) = _state.update { s -> s.copy(search = s.search?.let(change)) }

    fun toggleMoment(key: String) = updateSearch { s ->
        s.copy(unpicked = if (key in s.unpicked) s.unpicked - key else s.unpicked + key)
    }

    /** Ouvre les parties des moments cochés, puis le montage kills limité à ces moments. */
    fun montageFromSearch() {
        val search = state.value.search ?: return
        val picked = search.picked.takeIf { it.isNotEmpty() } ?: return
        val pick = dev.highlights.pipeline.MomentPick.of(picked)
        _state.update { it.copy(search = null) }
        app.openSessions(picked.map { it.sessionFile }.distinct()) {
            app.montages.openMontage()
            // Des one taps cherchés : le montage qui va avec, que l'on peut encore décocher.
            _state.update { s -> s.copy(montage = s.montage?.let { m -> m.copy(pick = pick, oneTaps = search.oneTaps || m.oneTaps, touched = if (search.oneTaps) m.touched + "oneTaps" else m.touched) }) }
        }
    }

    // ---------------------------------------------------------------- statistiques

    fun showStats() {
        val p = backend?.pipeline ?: return
        _state.update { it.copy(stats = StatsState(), search = null, taste = null, settingsOpen = false) }
        scope.launch {
            try {
                val games = withContext(Dispatchers.IO) { p.statistics() }
                _state.update { s -> s.copy(stats = s.stats?.copy(loading = false, games = games)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(stats = null) }
                app.reportFailure(tr("ui.library.stats"), e)
            }
        }
    }

    fun closeStats() = _state.update { it.copy(stats = null) }

    fun setStatsGame(game: String) = _state.update { s -> s.copy(stats = s.stats?.copy(game = game)) }

    fun refreshOutdated() {
        val p = backend?.pipeline ?: return
        val game = state.value.stats?.game
        val fromSearch = state.value.search != null
        app.withMemory(tr("ui.job.refresh"), MEMORY_ANALYSIS) {
            app.enqueue(tr("ui.job.refresh"), blocking = true) { progress ->
                p.refreshOutdated(progress)
                refreshLibrary()
                if (fromSearch) showSearch() else showStats()
                _state.update { s -> s.copy(stats = s.stats?.copy(game = game)) }
                null
            }
        }
    }

    fun recapEvening(date: String, profileId: String) {
        val p = backend?.pipeline ?: return
        val s = state.value
        val title = tr("ui.job.recap", "date" to I18n.date(java.time.LocalDate.parse(date), "format.date.dayMonth"))
        app.withMemory(title, MEMORY_EXPORT) {
            app.enqueue(title) { progress ->
                val evening = p.evenings().firstOrNull { it.date.toString() == date && it.profileId == profileId }
                    ?: throw dev.highlights.core.InputException(dev.highlights.core.i18n.Message("error.recap.noMoments"))
                val options = dev.highlights.pipeline.RecapOptions(OutputFormat.entries.filter { it in s.settings.formats }, s.settings.style, s.settings.platform, s.settings.outputDir)
                val result = p.eveningRecap(evening, options, progress)
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }
}
