package dev.highlights.ui

import io.github.oshai.kotlinlogging.KotlinLogging
import dev.highlights.ui.AppController.Companion.MEMORY_ANALYSIS
import dev.highlights.ui.AppController.Companion.MEMORY_EXPORT
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import dev.highlights.pipeline.MadeKind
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
    private val started = java.util.concurrent.atomic.AtomicBoolean(false)

    // ---------------------------------------------------------------- analyses enregistrées

    fun showLibrary() {
        if (state.value.job != null) return
        state.value.session?.let { current -> scope.launch { app.saveNow(current) } }
        thumbnailJob?.cancel()
        _state.update { it.copy(sources = emptyList(), session = null, lastExport = null) }
        refreshLibrary()
    }

    fun openLibraryItem(sessionFile: Path) {
        _state.update { it.withoutScreens() }
        app.openSessions(listOf(sessionFile))
    }

    fun toggleLibraryItem(sessionFile: Path) = _state.update { s ->
        s.copy(librarySelection = if (sessionFile in s.librarySelection) s.librarySelection - setOf(sessionFile) else s.librarySelection + setOf(sessionFile))
    }

    fun openLibraryItems(sessionFiles: List<Path>) {
        _state.update { it.withoutScreens() }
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
        app.openSessions(selectedFiles()) { _state.update { it.copy(librarySelection = emptySet()) } }
    }

    private fun selectedFiles(): List<Path> = state.value.let { s -> s.library.map { it.sessionFile }.filter { it in s.librarySelection } }

    fun chooseLibraryItems(sessionFiles: List<Path>) = _state.update { it.copy(librarySelection = sessionFiles.toSet()) }

    /** Le choix reste fait après l'ouverture : de retour aux parties, on peut en ajouter une et recommencer. */
    fun makeFromSelection(kind: String) = app.openSessions(selectedFiles()) {
        when (kind) {
            "REACTIONS" -> app.montages.openReactionMontage()
            "MOMENTS" -> app.openMoments()
            else -> app.montages.openMontage()
        }
    }

    fun toggleAside() = _state.update { it.copy(asideOpen = !it.asideOpen) }

    fun askTidy() = _state.update { s -> s.copy(tidy = s.library.count { !it.sourceExists }.takeIf { it > 0 }) }

    fun cancelTidy() = _state.update { it.copy(tidy = null) }

    /** Oublie les analyses dont la vidéo n'existe plus ; celles revenues entre-temps (disque rebranché) restent. */
    fun confirmTidy() {
        val p = backend?.pipeline ?: return
        if (state.value.tidy == null) return
        _state.update { it.copy(tidy = null) }
        scope.launch(Dispatchers.IO) {
            state.value.library.filter { !it.sourceExists && !it.source.exists() }.forEach { item ->
                runCatching { p.library.forget(item.sessionFile) }.onFailure { log.warn(it) { "Analyse ${item.sessionFile} non oubliée" } }
            }
            refreshLibrary()
        }
    }

    // ---------------------------------------------------------------- vidéos faites

    fun showVideos() {
        _state.update { it.withoutScreens().copy(videosOpen = true) }
        refreshVideos()
    }

    fun selectVideo(file: Path) = _state.update { it.copy(shownVideo = file) }

    fun refreshVideos() {
        val p = backend?.pipeline ?: return
        scope.launch(Dispatchers.IO) { loadVideos(p) }
    }

    private fun loadVideos(p: dev.highlights.pipeline.HighlightPipeline) {
        val dir = state.value.settings.outputDir ?: p.defaultOutputDir
        val videos = runCatching { p.videos(dir) }.onFailure { log.warn(it) { "Vidéos de $dir illisibles" } }.getOrDefault(emptyList())
        _state.update { it.copy(madeVideos = videos) }
    }

    /** Rouvre les parties de la vidéo [file], puis son parcours, avec son morceau s'il est toujours là. */
    fun redoVideo(file: Path) {
        val video = state.value.madeVideos.firstOrNull { it.file == file } ?: return
        val files = GameWall.sourcesOf(video, state.value.library).map { it.sessionFile }.ifEmpty { return }
        _state.update { it.withoutScreens() }
        app.openSessions(files) {
            when (video.kind) {
                MadeKind.REACTIONS -> app.montages.openReactionMontage()
                MadeKind.KILLS, MadeKind.ONE_TAPS, MadeKind.FAILS -> app.montages.openMontage()
                else -> return@openSessions app.openMoments()
            }
            if (video.kind == MadeKind.ONE_TAPS) app.montages.updateMontage { it.copy(oneTaps = true) }
            // Morceau disparu : aucun de choisi, plutôt que le dernier utilisé à sa place.
            video.music?.let { m -> if (m.exists()) app.montages.useMusic(m) else app.montages.updateMontage { it.copy(music = null, useLibrary = false) } }
        }
    }

    fun askForget(sessionFile: Path) = _state.update { s -> s.copy(forget = s.library.firstOrNull { it.sessionFile == sessionFile }) }

    fun cancelForget() = _state.update { it.copy(forget = null) }

    fun confirmForget() {
        val item = state.value.forget ?: return
        val p = backend?.pipeline ?: return
        _state.update { it.copy(forget = null) }
        // Oubliée depuis sa page : rien à rouvrir, retour aux parties.
        if (state.value.session?.entries?.any { it.file == item.sessionFile } == true) {
            thumbnailJob?.cancel()
            _state.update { it.copy(sources = emptyList(), session = null, lastExport = null) }
        }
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
            loadVideos(p)
            // Une seule fois par lancement : vider son choix, puis revenir, ne le refait pas.
            if (items.isNotEmpty() && started.compareAndSet(false, true)) {
                _state.update { s -> if (s.librarySelection.isEmpty()) s.copy(librarySelection = GameWall.start(items, s.madeVideos)) else s }
            }
            // Images du mur : les séries de kills, lues dans les sessions (rien à lire sans partie à kills encore là).
            val streaks = if (items.none { it.sourceExists && it.kills > 0 }) emptyList()
            else runCatching { p.search(dev.highlights.pipeline.MomentQuery()) }.onFailure { log.warn(it) { "Séries de kills illisibles" } }.getOrDefault(emptyList())
            _state.update { it.copy(streaks = streaks) }
            app.pictures.retry()
        }
    }

    // ---------------------------------------------------------------- recherche

    fun showSearch() {
        val p = backend?.pipeline ?: return
        // Ce que le mur des parties a déjà lu s'affiche tout de suite, relu juste derrière.
        val before = kept ?: SearchState()
        _state.update { it.withoutScreens().copy(search = if (it.streaks.isEmpty()) before else before.loaded(it.streaks)) }
        scope.launch {
            try {
                val moments = withContext(Dispatchers.IO) { p.search(dev.highlights.pipeline.MomentQuery()) }
                _state.update { s -> s.copy(search = s.search?.loaded(moments), streaks = moments) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(search = null) }
                app.reportFailure(tr("ui.library.search"), e)
            }
        }
    }

    fun closeSearch() = _state.update { it.copy(search = null) }

    /** Choix et filtres des moments, gardés d'une visite à l'autre : aller voir une partie ne doit pas les perdre. */
    private var kept: SearchState? = null

    fun updateSearch(change: (SearchState) -> SearchState) {
        _state.update { s -> s.copy(search = s.search?.let(change)) }
        kept = state.value.search?.takeIf { !it.loading } ?: kept
    }

    fun toggleMoment(key: String) = updateSearch { s ->
        s.copy(picks = if (key in s.picks) s.picks - key else s.picks + key)
    }

    /** Ouvre les parties des moments cochés, puis le montage kills limité à ces moments. */
    fun montageFromSearch() {
        val search = state.value.search ?: return
        val picked = search.picked.takeIf { it.isNotEmpty() } ?: return
        val pick = dev.highlights.pipeline.MomentPick.of(picked)
        // Le filtre « one taps » ne vaut pour le montage que si tout ce qui est choisi en a : sinon il en retirait le reste.
        val oneTaps = search.oneTaps && picked.all { it.oneTaps > 0 }
        _state.update { it.copy(search = null) }
        app.openSessions(picked.map { it.sessionFile }.distinct()) {
            app.montages.openMontage()
            // Des one taps cherchés : le montage qui va avec, que l'on peut encore décocher.
            _state.update { s -> s.copy(montage = s.montage?.let { m -> m.copy(pick = pick, oneTaps = oneTaps || m.oneTaps, touched = if (oneTaps) m.touched + "oneTaps" else m.touched) }) }
        }
    }

    // ---------------------------------------------------------------- statistiques

    fun showStats() {
        val p = backend?.pipeline ?: return
        _state.update { it.withoutScreens().copy(stats = StatsState()) }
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
