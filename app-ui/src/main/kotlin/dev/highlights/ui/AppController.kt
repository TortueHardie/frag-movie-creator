package dev.highlights.ui

import dev.highlights.montage.ThumbnailStyle
import dev.highlights.publish.YouTubeText
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.HighlightsException
import dev.highlights.core.config.ConfigYaml
import dev.highlights.core.ffmpeg.FfmpegException
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.progress.ProgressTracker
import dev.highlights.core.session.SessionStore
import dev.highlights.pipeline.AnalyzeOptions
import dev.highlights.pipeline.ConfigLocator
import dev.highlights.pipeline.ExportOptions
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.Pipelines
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/** Pipeline prêt à l'emploi et fichier de config dont il provient. */
/** [ffmpeg] : celui du pipeline, pour le lecteur intégré ; null dans les tests sans FFmpeg (lecteur du système). */
class Backend(val pipeline: HighlightPipeline, val configFile: Path, val ffmpeg: dev.highlights.core.ffmpeg.FfmpegService? = null)

/**
 * Toute la logique de l'interface : les composables se contentent d'afficher [state] et d'appeler les actions.
 * Les traitements lourds tournent hors du thread UI ; un seul traitement long (analyse ou export) à la fois.
 */
class AppController(
    internal val scope: CoroutineScope,
    internal val platform: Platform,
    internal val watchPrefs: WatchPrefsStore = WatchPrefsStore(WatchPrefsStore.DEFAULT_FILE),
    internal val musicPrefs: MusicPrefsStore = MusicPrefsStore(MusicPrefsStore.DEFAULT_FILE),
    private val languagePrefs: LanguagePrefsStore = LanguagePrefsStore(LanguagePrefsStore.DEFAULT_FILE),
    private val themePrefs: ThemePrefsStore = ThemePrefsStore(ThemePrefsStore.DEFAULT_FILE),
    private val introPrefs: IntroPrefsStore = IntroPrefsStore(IntroPrefsStore.DEFAULT_FILE),
    private val modelsPrefs: ModelsPrefsStore = ModelsPrefsStore(ModelsPrefsStore.DEFAULT_FILE),
    private val firstRunPrefs: FirstRunPrefsStore = FirstRunPrefsStore(FirstRunPrefsStore.DEFAULT_FILE),
    /** Enregistreurs de la machine (lecture seule de leurs réglages) ; remplacé en test par une fausse machine. */
    private val recorders: () -> RecorderDetector = { RecorderDetector() },
    /** Intervalle entre deux passages sur le dossier surveillé, et temps sans écriture avant qu'une capture soit prise. */
    internal val watchInterval: Duration = 5.seconds,
    internal val watchSettle: Duration = 15.seconds,
    internal val clock: () -> Instant = Instant::now,
    private val updater: Updater = Updater.NONE,
    internal val reportEnv: ReportEnvironment = ReportEnvironment(),
    private val backendFactory: () -> Backend = {
        val file = ConfigLocator.locate()
        val config = ConfigYaml.load(file)
        val ffmpeg = Pipelines.ffmpeg(config)
        Backend(Pipelines.create(config, ffmpeg), config.source ?: file, ffmpeg)
    },
) : UiActions {
    internal val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    internal val player = dev.highlights.ui.player.PlayerController(scope, _state, { platform.open(it) })

    @Volatile
    internal var backend: Backend? = null
    internal val intro = IntroController(scope, platform, introPrefs, _state) { backend?.pipeline }

    private val firstRun = FirstRunController(
        _state, scope, platform, firstRunPrefs, recorders, { backend?.pipeline }, clock,
        watchFolder = { folder -> watching.watchFrom(folder) },
        firstMontage = { files -> firstMontage(files) },
    )

    private var mainJob: Job? = null

    // ---------------------------------------------------------------- file des traitements lourds

    /**
     * Traitements lourds, un à la fois ([JobQueue]). Ceux qui changent l'écran (analyse, réanalyse : [QueuedJob.blocking])
     * tiennent aussi [UiState.job], qui verrouille l'interface comme avant ; les autres (export, montage, aperçus, dossier
     * surveillé, soirée) la laissent libre.
     */
    private val queue: JobQueue = JobQueue(scope, onChange = { list ->
        _state.update { s -> s.copy(jobs = list, job = blockingJob(list) ?: s.job?.takeIf { it.queueId == null }) }
    }, describe = ::describeFailure)

    private fun blockingJob(list: List<QueuedJob>): JobState? = list.firstOrNull { it.blocking && it.active }?.let { j ->
        JobState(
            j.title, j.fraction,
            if (j.status == JobStatus.WAITING) tr("ui.jobs.waitingTurn") else j.stage,
            j.elapsed, j.eta, cancellable = true, queueId = j.id,
        )
    }

    /**
     * Met [block] dans la file. Un traitement bloquant qui échoue ouvre aussi la boîte d'erreur (l'utilisateur
     * l'attendait) ; les autres l'affichent dans la carte des traitements, sans arrêter les suivants.
     */
    internal fun enqueue(
        title: String,
        blocking: Boolean = false,
        auto: Boolean = false,
        onProgress: ((dev.highlights.core.progress.ProgressSnapshot) -> Unit)? = null,
        block: suspend (ProgressReporter) -> Path?,
    ): Long = queue.submit(title, blocking, auto, onProgress) { progress ->
        try {
            // Un fichier produit : l'écran des vidéos, peut-être ouvert, le montre aussitôt.
            block(progress).also { if (it != null) libraryViews.refreshVideos() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (blocking) reportFailure(tr("ui.error.taskFailed", "task" to title), e)
            throw e
        }
    }

    /** Message lisible et détails d'un échec, comme la boîte d'erreur les montre. */
    private fun describeFailure(e: Throwable): Pair<String, List<String>> = when (e) {
        is FfmpegException -> e.localizedMessage to (e.stderrTail.takeLast(20) + listOf("", tr("ui.error.step", "step" to e.description), tr("ui.error.command", "command" to e.commandLine), tr("ui.error.log", "file" to LOG_FILE)))
        is HighlightsException -> e.localizedMessage to emptyList()
        is OutOfMemoryError -> tr("ui.memory.outOfMemory") to listOf(tr("ui.error.log", "file" to LOG_FILE))
        else -> e.toString() to listOf(tr("ui.error.log", "file" to LOG_FILE))
    }

    override fun cancelQueuedJob(id: Long) {
        queue.cancel(id)
        // Analyse du dossier surveillé annulée avant d'avoir commencé : sa capture ne bloque plus la soirée.
        watching.watchJobs.remove(id)?.let { file -> _state.update { s -> s.copy(watch = s.watch.copy(pending = s.watch.pending - setOf(file))) } }
    }

    override fun moveQueuedJob(id: Long, delta: Int) = queue.move(id, delta)

    override fun openJobResult(id: Long) {
        queue.snapshot.find { it.id == id }?.result?.let(platform::open)
    }

    override fun showJobError(id: Long) {
        val job = queue.snapshot.find { it.id == id } ?: return
        showError(tr("ui.error.taskFailed", "task" to job.title), job.error ?: "", job.details)
    }

    override fun clearFinishedJobs() = queue.clearFinished()

    /** Fermeture de la fenêtre : vrai si l'on peut quitter tout de suite ; sinon une confirmation est demandée. */
    fun requestQuit(): Boolean {
        val active = queue.activeCount
        if (active == 0) return true
        _state.update { it.copy(quitConfirm = active) }
        return false
    }

    override fun confirmQuit() = _state.update { it.copy(quitConfirm = null, exitRequested = true) }

    override fun cancelQuit() = _state.update { it.copy(quitConfirm = null) }

    // ---------------------------------------------------------------- parties de la logique, chacune dans son fichier

    internal val montages = MontageController(this)
    internal val tastes = TasteController(this)
    internal val libraryViews = LibraryController(this)
    internal val pictures = PicturesController(this)
    internal val publishing = PublishController(this)
    internal val watching = WatchController(this)
    internal val reports = ReportController(this)

    private val models = ModelsController(_state, modelsPrefs, { backend?.pipeline }, { if (it == dev.highlights.pipeline.ModelPackId.SONGS) montages.flow.songPinsChanged() }) { title, block -> enqueue(title, block = block) }

    internal val relocation = RelocationController(
        _state, platform, { backend?.pipeline }, { title, block -> runTask(title, cancellable = false) { block() } },
        saveOpen = { saveJob?.cancel(); state.value.session?.let { saveNow(it) } },
        onMoved = {
            libraryViews.refreshLibrary()
            loadThumbnails()
            if (state.value.montage?.plan != null) montages.replanMontage()
            if (state.value.montage?.found != null) montages.flow.loadReactions()
        },
    )
    internal var thumbnailJob: Job? = null
    private var saveJob: Job? = null
    private var updateJob: Job? = null

    init {
        reloadConfig()
        checkForUpdate()
        reportEnv.crashLog?.let { log ->
            scope.launch {
                val crash = withContext(Dispatchers.IO) { log.pending() }
                if (crash != null) _state.update { it.copy(crash = crash) }
            }
        }
    }

    // ---------------------------------------------------------------- configuration

    override fun reloadConfig() {
        _state.update { it.copy(config = ConfigStatus.Loading) }
        scope.launch {
            try {
                val b = withContext(Dispatchers.IO) { backendFactory() }
                backend = b
                val p = b.pipeline
                _state.update { s ->
                    s.copy(
                        config = ConfigStatus.Ready(
                            b.configFile, p.profilesDir, p.profiles.all().map { ProfileInfo(it.id, it.displayName) },
                            p.platforms.map { (id, platform) -> PlatformInfo.of(id, platform) },
                            // Fichier illisible : pas de préréglages, l'erreur est dans le journal.
                            runCatching { p.exportPresets.presets }.onFailure { log.warn(it) { "Préréglages d'export illisibles" } }.getOrDefault(emptyList()),
                        ),
                        settings = s.settings.copy(outputDir = s.settings.outputDir ?: p.defaultOutputDir),
                        sources = s.sources.map { src -> src.copy(detectedProfileId = p.resolveProfile(src.path).id) },
                    )
                }
                libraryViews.refreshLibrary()
                intro.load()
                models.refresh()
                val watched = watchPrefs.load()
                if (watching.watchJob == null) watched?.let { watching.startWatching(it) }
                firstRun.showIfNew(hasWatchFolder = watched != null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error(e) { "Chargement de la configuration impossible" }
                _state.update { it.copy(config = ConfigStatus.Failed(e.localizedMessage ?: e.toString())) }
            }
        }
    }

    override fun openProfilesFolder() {
        (state.value.config as? ConfigStatus.Ready)?.let { platform.reveal(it.profilesDir) }
    }

    override fun editProfile() {
        val p = backend?.pipeline ?: return
        val id = currentProfileId() ?: return
        p.profiles.fileOf(id)?.let(platform::edit)
    }

    // ---------------------------------------------------------------- source

    override fun chooseSource() {
        platform.chooseVideos(state.value.source?.path?.parent).takeIf { it.isNotEmpty() }?.let(::selectSources)
    }

    override fun addSources() {
        val added = platform.chooseVideos(state.value.sources.lastOrNull()?.path?.parent)
        if (added.isNotEmpty()) selectSources(state.value.sources.map { it.path } + added)
    }

    override fun removeSource(path: Path) {
        if (state.value.job != null) return
        val remaining = state.value.sources.filterNot { it.path == path }
        thumbnailJob?.cancel()
        // L'analyse portait sur l'ensemble (cible partagée) : elle est à refaire.
        _state.update { s -> s.copy(sources = remaining, session = null, lastExport = null) }
    }

    override fun chooseSession() {
        val dir = state.value.settings.outputDir?.resolve("sessions")
        platform.chooseSessions(dir).takeIf { it.isNotEmpty() }?.let(::openSessions)
    }

    override fun dropFiles(paths: List<Path>) {
        if (paths.isEmpty()) return
        val (sessions, videos) = paths.partition { it.name.lowercase().endsWith(".json") }
        if (videos.isNotEmpty()) selectSources(videos) else openSessions(sessions)
    }

    /** Remplace les captures choisies ; elles sont rangées dans l'ordre où les parties ont été jouées. */
    private fun selectSources(paths: List<Path>) {
        if (state.value.job != null) return
        val unsupported = paths.filter { it.extension.lowercase() !in HighlightPipeline.SUPPORTED_EXTENSIONS }
        if (unsupported.isNotEmpty()) {
            showError(
                tr("ui.error.unsupportedTitle"),
                tr("ui.error.unsupported", "files" to unsupported.joinToString { it.name }, "expected" to HighlightPipeline.SUPPORTED_EXTENSIONS.sorted().joinToString()),
            )
            return
        }
        val p = backend?.pipeline ?: return showError(tr("ui.error.noConfigTitle"), tr("ui.error.noConfig"))
        val files = paths.map { it.toAbsolutePath().normalize() }.distinct()
        runTask(if (files.size == 1) tr("ui.job.readFile") else tr("ui.job.readFiles", "count" to files.size), cancellable = false) {
            val sources = files.map { path -> SourceInfo(path, p.probe(path), p.resolveProfile(path).id, p.library.contains(path)) }
                .sortedWith(compareBy(MediaInfo.RECORDING_ORDER) { it.media })
            val profile = p.resolveProfile(sources.first().path)
            thumbnailJob?.cancel()
            _state.update { s ->
                s.copy(
                    sources = sources,
                    session = null,
                    lastExport = null,
                    settings = s.settings.withProfileDefaults(profile).copy(profileId = null).choosePreset(s.settings.preset, s.presets),
                    newGame = null,
                ).withoutScreens()
            }
        }
    }

    /** Rouvre une ou plusieurs analyses enregistrées : plusieurs = un seul montage. */
    /** [then] : après l'ouverture réussie (montage d'une recherche). */
    internal fun openSessions(files: List<Path>, then: (() -> Unit)? = null) {
        if (state.value.job != null || files.isEmpty()) return
        val p = backend?.pipeline ?: return showError(tr("ui.error.noConfigTitle"), tr("ui.error.noConfig"))
        runTask(if (files.size == 1) tr("ui.job.openSession") else tr("ui.job.openSessions", "count" to files.size), cancellable = false) {
            val entries = withContext(Dispatchers.IO) { files.distinct().map { SessionEntry(SessionStore.load(it), it) } }
                .sortedWith(compareBy(MediaInfo.RECORDING_ORDER) { it.session.media })
            val profile = p.profiles.byId(entries.first().session.profileId)
            val opened = SessionState(entries)
            _state.update { s ->
                s.copy(
                    sources = entries.map { SourceInfo(it.session.media.path, it.session.media, p.resolveProfile(it.session.media.path).id) },
                    session = opened.copy(selectedId = opened.segments.firstOrNull()?.key),
                    lastExport = null,
                    settings = s.settings.withProfileDefaults(profile).copy(profileId = profile.id).choosePreset(s.settings.preset, s.presets),
                    // La partie ouverte prend l'écran (glissée dans la fenêtre pendant les réglages ou les stats).
                ).withoutScreens()
            }
            val openedFiles = files.map { it.toAbsolutePath().normalize() }.toSet()
            _state.update { s -> s.copy(watch = s.watch.copy(fresh = s.watch.fresh - openedFiles)) }
            val missing = relocation.checkOpen()
            if (missing.isNotEmpty()) {
                showError(tr("ui.error.sourceMissingTitle"), tr("ui.error.sourceMissing", "files" to missing.joinToString()))
            }
            loadThumbnails()
            then?.invoke()
        }
    }

    // ---------------------------------------------------------------- réglages

    override fun setProfile(id: String?) {
        val p = backend?.pipeline ?: return
        val source = state.value.source
        val profile = when {
            id != null -> p.profiles.byId(id)
            source != null -> p.resolveProfile(source.path)
            else -> return _state.update { it.copy(settings = it.settings.copy(profileId = null)) }
        }
        _state.update { s ->
            s.copy(
                settings = s.settings.withProfileDefaults(profile).copy(profileId = id).choosePreset(s.settings.preset, s.presets),
                session = s.session?.let { it.copy(profileChanged = it.sessions.any { session -> session.profileId != profile.id }) },
            )
        }
    }

    override fun setStyle(style: EditStyle) = _state.update { s -> s.copy(settings = s.settings.copy(style = style).presetTrackedFrom(s.settings, s.presets)) }

    override fun setPlatform(id: String?) = _state.update { s -> s.copy(settings = s.settings.copy(platform = id).presetTrackedFrom(s.settings, s.presets)) }

    override fun toggleFormat(format: OutputFormat) = _state.update { s ->
        val formats = if (format in s.settings.formats) s.settings.formats - format else s.settings.formats + format
        s.copy(settings = s.settings.copy(formats = formats).presetTrackedFrom(s.settings, s.presets))
    }

    override fun updateExportSettings(change: (SettingsState) -> SettingsState) {
        val before = state.value.settings
        val next = change(before).presetTrackedFrom(before, state.value.presets)
        // Durée visée changée (préréglage) : les moments sont resélectionnés comme quand on tape la durée.
        if (next.target != before.target) updateSelection { next } else _state.update { it.copy(settings = next) }
    }

    override fun setMomentMode(mode: MomentMode) = updateSelection { it.copy(momentMode = mode) }
    override fun setTargetMode(mode: TargetMode) = updateSelection { it.copy(targetMode = mode) }
    override fun setDurationText(text: String) = updateSelection { it.copy(durationText = text) }
    override fun setTopNText(text: String) = updateSelection { it.copy(topNText = text.filter(Char::isDigit).take(3)) }
    override fun setThreshold(value: Double) = updateSelection { it.copy(threshold = (value * 100).toInt() / 100.0) }

    override fun chooseOutputDir() {
        platform.chooseDirectory(state.value.settings.outputDir)?.let { dir ->
            _state.update { it.copy(settings = it.settings.copy(outputDir = dir)) }
        }
    }

    override fun openOutputDir() {
        state.value.settings.outputDir?.let { dir -> if (dir.exists()) platform.reveal(dir) }
    }

    /** Seuil et cible s'appliquent instantanément à une analyse existante (recalcul sans réanalyser). */
    private fun updateSelection(change: (SettingsState) -> SettingsState) {
        _state.update { it.copy(settings = change(it.settings).presetTrackedFrom(it.settings, it.presets)) }
        val s = state.value
        val current = s.session ?: return
        val target = s.settings.target ?: return
        val p = backend?.pipeline ?: return
        val reselected = try {
            p.reselectAll(current.sessions, s.settings.threshold, target, s.settings.momentMode.requiredEvent)
        } catch (e: HighlightsException) {
            return showError(tr("ui.error.reselect"), e.localizedMessage ?: "")
        }
        _state.update { st ->
            val sel = st.session ?: return@update st
            val updated = sel.copy(entries = sel.entries.zip(reselected) { e, session -> e.copy(session = session) })
            st.copy(session = updated.copy(selectedId = sel.selectedId?.takeIf { key -> updated.segments.any { it.key == key } }))
        }
        scheduleSave()
        loadThumbnails()
    }

    // ---------------------------------------------------------------- traitements

    override fun analyze() {
        val s = state.value
        val sources = s.sources.takeIf { it.isNotEmpty() } ?: return
        val p = backend?.pipeline ?: return
        val target = s.settings.target ?: return showError(tr("ui.error.invalidSettingTitle"), tr("ui.error.invalidSetting"))
        val title = if (sources.size == 1) tr("ui.job.analyze", "name" to sources.single().path.name) else tr("ui.job.analyzeMany", "count" to sources.size)
        withMemory(title, MEMORY_ANALYSIS) {
            enqueue(title, blocking = true) { progress ->
                val outcomes = p.analyzeAll(
                    sources.map { it.path },
                    AnalyzeOptions(
                        s.settings.profileId,
                        s.settings.threshold,
                        target,
                        requiredEvent = s.settings.momentMode.requiredEvent,
                        outputDir = s.settings.outputDir,
                        // « Réanalyser » une analyse ouverte recalcule tout ; sinon une capture déjà analysée est reprise.
                        reuse = s.session == null,
                    ),
                    progress,
                )
                libraryViews.refreshLibrary()
                val analyzed = SessionState(outcomes.map { SessionEntry(it.session, it.sessionFile) })
                _state.update { st ->
                    st.copy(
                        session = analyzed.copy(selectedId = analyzed.segments.firstOrNull()?.key),
                        lastExport = null,
                    )
                }
                if (analyzed.highlights.isEmpty()) {
                    val hint = tr(if (s.settings.momentMode == MomentMode.KILLS) "ui.error.noKillsHint" else "ui.error.lowerThresholdHint")
                    val warnings = outcomes.flatMap { o ->
                        o.session.shownWarnings.map { w -> if (outcomes.size > 1) tr("ui.error.inFile", "file" to o.session.media.path.name, "detail" to w) else w.text() }
                    }
                    showError(tr("ui.error.noMomentTitle"), (warnings + hint).joinToString("\n"))
                }
                loadThumbnails()
                null
            }
        }
    }

    override fun export() {
        val s = state.value
        val current = s.session ?: return
        // Story avec sous-titres et un paquet manque : la question d'abord, l'export suit la réponse.
        if (models.ask(current.sessions, s.settings.style)) return
        exportNow()
    }

    private fun exportNow() {
        val s = state.value
        val current = s.session ?: return
        val p = backend?.pipeline ?: return
        // Le titre nomme la partie : plusieurs exports peuvent attendre l'un derrière l'autre.
        val title = tr("ui.job.exportOf", "name" to (current.entries.firstOrNull()?.session?.media?.path?.name ?: ""))
        withMemory(title, MEMORY_EXPORT) {
            enqueue(title) { progress ->
                saveNow(current)
                val (introOn, introCards) = intro.exportChoice()
                val result = p.export(
                    current.sessions,
                    ExportOptions(
                        s.settings.orderedFormats, s.settings.outputDir, s.settings.style, platform = s.settings.platform,
                        thumbnail = ThumbnailStyle.DEFAULT.takeIf { s.settings.thumbnail }, intro = introOn, introSettings = introCards,
                        webcam = s.settings.webcam.choice, webcamOffset = s.settings.webcam.offset,
                    ),
                    progress,
                )
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }

    override fun downloadModels(id: dev.highlights.pipeline.ModelPackId) = models.download(id)
    override fun toggleModelsPack(id: dev.highlights.pipeline.ModelPackId) = models.toggle(id)
    override fun setModelsDontAsk(value: Boolean) = models.setDontAsk(value)
    override fun confirmModelsPrompt() = models.confirm(::exportNow)
    override fun skipModelsPrompt() = models.skip(::exportNow)
    override fun cancelModelsPrompt() = models.cancel()

    override fun clipMoment(key: String) {
        val s = state.value
        val current = s.session ?: return
        val segment = current.segments.firstOrNull { it.key == key } ?: return
        val p = backend?.pipeline ?: return
        // Un rendu FFmpeg comme un export : dans la file (un seul rendu lourd à la fois, l'export reste disponible).
        // Le titre nomme le moment et la partie : plusieurs clips peuvent attendre l'un derrière l'autre.
        val title = tr("ui.job.clipOf", "moment" to segment.highlight.id, "name" to current.sessions[segment.entry].media.path.name)
        withMemory(title, MEMORY_EXPORT) {
            enqueue(title) { progress ->
                saveNow(current)
                val options = dev.highlights.pipeline.ClipOptions(segment.highlight.id, s.settings.platform, s.settings.outputDir)
                val result = p.clip(current.sessions[segment.entry], options, progress)
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }

    override fun cancelJob() {
        val queued = state.value.job?.queueId
        if (queued != null) queue.cancel(queued) else mainJob?.cancel(CancellationException("Annulé par l'utilisateur"))
    }

    /** Annule les traitements en cours avant de quitter (tue les process FFmpeg). */
    fun shutdown() {
        player.dispose()
        queue.cancelAll()
        val jobs = listOfNotNull(mainJob, thumbnailJob, saveJob, watching.watchJob)
        jobs.forEach { it.cancel() }
        runBlocking { withTimeoutOrNull(3.seconds) { jobs.forEach { it.join() } } }
        state.value.session?.entries?.forEach { runCatching { SessionStore.save(it.session, it.file) } }
    }

    // ---------------------------------------------------------------- mises à jour

    /** Au démarrage, en fond : une release plus récente que la version installée est proposée. Silencieux hors ligne. */
    private fun checkForUpdate() {
        val current = updater.currentVersion ?: return
        scope.launch {
            val release = runCatching { withContext(Dispatchers.IO) { updater.latest() } }
                .onFailure { log.warn { "Recherche de mise à jour impossible : ${it.message}" } }
                .getOrNull() ?: return@launch
            if (compareVersions(release.version, current) <= 0) return@launch
            log.info { "Version ${release.version} disponible (installée : $current)" }
            _state.update { it.copy(update = UpdateState.Available(release)) }
        }
    }

    override fun installUpdate() {
        val offer = state.value.update ?: return
        // Pas pendant une analyse ou un export : fermer l'application les interromprait.
        if (offer is UpdateState.Downloading || offer is UpdateState.Installing || state.value.job != null) return
        val release = offer.release
        _state.update { it.copy(update = UpdateState.Downloading(release)) }
        val lastUpdate = AtomicLong(0)
        updateJob = scope.launch {
            try {
                // Interruptible : « Annuler » arrête le téléchargement en cours.
                val msi = runInterruptible(Dispatchers.IO) {
                    updater.download(release) { fraction ->
                        val now = System.currentTimeMillis()
                        if (fraction >= 1.0 || now - lastUpdate.getAndUpdate { prev -> if (now - prev >= 100) now else prev } >= 100) {
                            _state.update { s -> (s.update as? UpdateState.Downloading)?.let { s.copy(update = it.copy(fraction = fraction)) } ?: s }
                        }
                    }
                }
                withContext(Dispatchers.IO) { updater.installAfterExit(msi) }
                _state.update { it.copy(update = UpdateState.Installing(release), exitRequested = true) }
            } catch (e: CancellationException) {
                log.info { "Téléchargement de la version ${release.version} annulé" }
            } catch (e: Exception) {
                log.error(e) { "Mise à jour vers la version ${release.version} impossible" }
                _state.update { it.copy(update = UpdateState.Failed(release, e.localizedMessage ?: e.toString())) }
            }
        }
    }

    override fun dismissUpdate() {
        if (state.value.update is UpdateState.Installing) return
        updateJob?.cancel()
        _state.update { it.copy(update = null) }
    }

    // ---------------------------------------------------------------- segments

    override fun toggleSegment(id: String) = updateSegments { s -> if (s.key == id) s.highlight.copy(enabled = !s.highlight.enabled) else s.highlight }

    override fun setAllSegments(enabled: Boolean) = updateSegments { it.highlight.copy(enabled = enabled) }

    override fun selectSegment(id: String?) = _state.update { s -> s.copy(session = s.session?.copy(selectedId = id)) }

    override fun nudgeSegment(id: String, end: Boolean, delta: Duration) = retouch { current, policy ->
        MomentRetouch.nudge(current, id, end, delta, policy).let { (updated, key) -> updated.copy(selectedId = key) }
    }

    override fun addSegmentAt(entry: Int, at: Duration) = retouch { current, policy ->
        MomentRetouch.add(current, entry, at, policy)?.let { (updated, key) -> updated.copy(selectedId = key) } ?: current
    }

    override fun moveSegment(id: String, delta: Int) = retouch { current, _ -> MomentRetouch.move(current, id, delta) }

    /** Retouche à la main de la session ouverte, avec la sélection du profil (bornes de longueur), puis sauvegarde différée. */
    private fun retouch(change: (SessionState, dev.highlights.core.model.SelectionPolicy) -> SessionState) {
        val current = state.value.session ?: return
        val policy = runCatching { backend?.pipeline?.profiles?.byId(current.sessions.first().profileId)?.selection }.getOrNull()
            ?: dev.highlights.core.model.SelectionPolicy()
        val updated = change(current, policy)
        if (updated == current) return
        _state.update { it.copy(session = updated) }
        scheduleSave()
        loadThumbnails()
    }

    override fun previewClip(id: String) {
        val s = state.value
        val current = s.session ?: return
        val segment = current.segments.firstOrNull { it.key == id } ?: return
        val p = backend?.pipeline ?: return
        if (id in s.busyClips) return
        _state.update { it.copy(busyClips = it.busyClips + id) }
        scope.launch {
            try {
                val clip = withContext(Dispatchers.IO) { p.clipPreview(current.entries[segment.entry].session, segment.highlight) }
                playVideo(clip)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure(tr("ui.error.preview"), e)
            } finally {
                _state.update { it.copy(busyClips = it.busyClips - id) }
            }
        }
    }

    override fun previewVertical(id: String) {
        val s = state.value
        val current = s.session ?: return
        val segment = current.segments.firstOrNull { it.key == id } ?: return
        val highlight = segment.highlight
        val session = current.entries[segment.entry].session
        val p = backend?.pipeline ?: return
        if (s.busyVerticalPreview != null) return
        _state.update { it.copy(busyVerticalPreview = id) }
        scope.launch {
            try {
                val image = withContext(Dispatchers.IO) {
                    // Relit les profils : les zones du HUD modifiées dans le YAML s'appliquent immédiatement.
                    p.reloadProfiles()
                    p.preview(session.media.path, highlight.peak, session.profileId, listOf(OutputFormat.VERTICAL), p.previewDir).single()
                }
                val title = if (current.multiple) {
                    tr("ui.preview.titleIn", "id" to highlight.id, "file" to session.media.path.name)
                } else {
                    tr("ui.preview.title", "id" to highlight.id)
                }
                _state.update { it.copy(imagePreview = ImagePreview(image, title, id)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure(tr("ui.error.verticalPreview"), e)
            } finally {
                _state.update { it.copy(busyVerticalPreview = null) }
            }
        }
    }

    override fun regenerateVerticalPreview() {
        state.value.imagePreview?.let { previewVertical(it.highlightId) }
    }

    override fun openMontage() = montages.openMontage()
    override fun closeMontage() = montages.closeMontage()
    override fun chooseMusic() = montages.chooseMusic()
    override fun chooseMusicLibrary() = montages.chooseMusicLibrary()
    override fun updateMontage(change: (MontageUiState) -> MontageUiState) = montages.updateMontage(change)
    override fun setIntroEnabled(enabled: Boolean) = intro.setEnabled(enabled)
    override fun openIntro() = intro.open()
    override fun closeIntro() = intro.close()
    override fun updateIntro(change: (dev.highlights.core.model.IntroOutroSettings) -> dev.highlights.core.model.IntroOutroSettings) = intro.update(change)
    override fun chooseIntroLogo() = intro.chooseLogo()
    override fun chooseIntroImage() = intro.chooseImage()
    override fun setIntroPreview(format: OutputFormat, outro: Boolean) = intro.setPreview(format, outro)

    override fun createMontage() = montages.createMontage()
    override fun previewMontage() = montages.previewMontage()
    override fun renderVariant(index: Int) = montages.renderVariant(index)
    override fun closeVariants() = montages.closeVariants()

    // ---------------------------------------------------------------- frise du plan de montage

    override fun editMontageKill(kills: List<String>, edit: KillEdit) = montages.editMontageKill(kills, edit)
    override fun pinMontageKill(kills: List<String>, musicSeconds: Double) = montages.pinMontageKill(kills, musicSeconds)
    override fun resetMontagePlan() = montages.resetMontagePlan()
    override fun stepKillMs(millis: Int) = montages.killTiming.stepMs(millis)
    override fun seekKillTiming(seconds: Double) = montages.killTiming.seek(seconds)
    override fun setKillTimingText(text: String) = montages.killTiming.text(text)
    override fun playKillTiming(fromBefore: Boolean) = montages.killTiming.play(fromBefore)
    override fun markKillHere() = montages.killTiming.markHere()
    override fun markKillCut(start: Boolean) = montages.killTiming.markCut(start)
    override fun markSectionStart() = montages.killTiming.markSectionStart()
    override fun markSectionEnd(keep: Boolean) = montages.killTiming.markSectionEnd(keep)
    override fun clearKillCut(kill: String, start: Boolean) = montages.clearKillCut(kill, start)
    override fun removeMontageRange(index: Int) = montages.removeMontageRange(index)
    override fun resetLengths() = tastes.resetLengths()
    override val killTimingPlayer get() = montages.killTiming.player
    override fun openKillTiming(kill: String) = montages.killTiming.open(kill)
    override fun stepKillFrame(delta: Int) = montages.killTiming.step(delta)
    override fun pickKillFrame(index: Int) = montages.killTiming.pick(index)
    override fun shiftKillBeat(frames: Int) = montages.killTiming.shiftBeat(frames)
    override fun applyKillTiming() = montages.killTiming.apply()
    override fun clearKillTiming() = montages.killTiming.clear()
    override fun excludeTimedKill() = montages.killTiming.exclude()
    override fun closeKillTiming() = montages.killTiming.close()

    override fun resetLayoutTaste() = tastes.resetLayoutTaste()
    override fun openMusicEditor() = montages.musicEditor.open()
    override fun closeMusicEditor() = montages.closeMusicEditor()
    override fun zoomEditor(factor: Double) = montages.musicEditor.zoom(factor)
    override fun toggleEditorPlayback() = montages.musicEditor.toggle()
    override fun stopEditorPlayback() = montages.musicEditor.stopPlayback()
    override fun seekEditor(seconds: Double) = montages.musicEditor.seek(seconds)
    override fun stepEditorBeats(count: Int) = montages.musicEditor.stepBeats(count)
    override fun listenEditorAround(seconds: Double) = montages.musicEditor.listenAround((seconds * 1000).toLong().milliseconds)
    override fun setEditorSpeed(speed: Double) = montages.musicEditor.setSpeed(speed)
    override fun editorPosition(): Double? = montages.musicEditor.position?.let { it.inWholeMicroseconds / 1e6 }

    override fun setEditorSnap(snap: String) {
        runCatching { EditorSnap.valueOf(snap) }.getOrNull()?.let(montages.musicEditor::setSnap)
    }
    override fun selectEditor(key: String?) = montages.musicEditor.select(key)
    override fun tapEditorKill() = montages.musicEditor.tap()
    override fun tapEditorCut() = montages.musicEditor.tap(dev.highlights.montage.IntentKind.CUT)

    override fun addEditorMark(kind: String, seconds: Double, free: Boolean) {
        runCatching { dev.highlights.montage.IntentKind.valueOf(kind) }.getOrNull()?.let { montages.musicEditor.addMark(it, seconds, free) }
    }
    override fun addEditorShowcase(from: Double, to: Double, free: Boolean) = montages.musicEditor.addShowcase(from, to, free)

    override fun moveEditor(kind: String, key: String?, seconds: Double, free: Boolean) {
        runCatching { EditorMove.valueOf(kind) }.getOrNull()?.let { montages.musicEditor.move(it, key, seconds, free) }
    }
    override fun toggleEditorOption(key: String) = montages.musicEditor.toggleOption(key)
    override fun nudgeEditor(direction: Int) = montages.musicEditor.nudge(direction)
    override fun removeEditorMark(key: String) = montages.musicEditor.remove(key)
    override fun removeEditorClip(kill: String) = montages.musicEditor.removeClip(kill)

    override fun setEditorExtras(mode: String) {
        runCatching { dev.highlights.montage.ExtraMarks.valueOf(mode) }.getOrNull()?.let(montages.musicEditor::setExtras)
    }
    override fun resetEditorAuto() = montages.musicEditor.resetAuto()
    override fun undoEditor() = montages.musicEditor.undo()
    override fun redoEditor() = montages.musicEditor.redo()
    override fun placeEditorClips() = montages.musicEditor.placeClips()
    override fun backEditorToKills() = montages.musicEditor.backToKills()

    override fun goMontageStep(step: String) = montages.goMontageStep(step)
    override fun openReactionMontage() = montages.openReactionMontage()
    override fun toggleReaction(key: String) = montages.flow.toggleReaction(key)
    override fun chooseReactions(mode: String) = montages.flow.chooseReactions(mode)

    override fun playReaction(key: String) {
        val s = state.value
        val r = s.montage?.visibleReactions()?.firstOrNull { it.key == key } ?: return
        val entry = s.session?.entries?.indexOfFirst { it.session.media.path == r.media }?.takeIf { it >= 0 } ?: return
        // Un peu avant l'éclat : on entend ce qui l'a provoqué.
        scrubSource(entry, (r.reaction.range.start - REACTION_LEAD).coerceAtLeast(Duration.ZERO))
        scrubSourceEnd(play = true)
    }

    override fun openMoments() {
        relocation.checkOpen()
        _state.update { it.copy(moments = MomentsStep.WHAT) }
    }
    override fun closeMoments() = _state.update { it.copy(moments = null) }

    override fun goMomentsStep(step: String) {
        runCatching { MomentsStep.valueOf(step) }.getOrNull()?.let { m -> _state.update { it.copy(moments = m) } }
    }

    override fun showSettings() {
        newGame.close()
        _state.update { it.withoutScreens().copy(settingsOpen = true) }
    }

    override fun showGames() {
        val s = state.value
        val overlay = s.settingsOpen || s.stats != null || s.search != null || s.taste != null || s.videosOpen || s.newGame != null
        newGame.close()
        _state.update { it.withoutScreens() }
        if (!overlay && (s.session != null || s.sources.isNotEmpty())) libraryViews.showLibrary()
    }
    override fun nextMontageStep() = montages.flow.next()
    override fun previousMontageStep() = montages.flow.back()
    override fun cancelMontagePlan() = montages.cancelPlan()
    override fun montageAllAuto() = montages.flow.allAuto()
    override fun montageMusicChanged() = montages.flow.musicChanged()

    override fun previewEditedMontage() = montages.previewEditedMontage()
    override fun openKillOnMusic(kill: String) = montages.openKillOnMusic(kill)
    override fun resetPins() = tastes.resetPins()
    override fun openMusicDrop() = montages.musicDrop.open()
    override fun seekMusicDrop(seconds: Double) = montages.musicDrop.seek(seconds)
    override fun stepMusicDrop(millis: Int) { montages.musicDrop.step(millis) }
    override fun stepMusicDropBeat(beats: Int) = montages.musicDrop.stepBeat(beats)
    override fun setMusicDropText(text: String) = montages.musicDrop.text(text)
    override fun playMusicDrop(fromBefore: Boolean) = montages.musicDrop.play(fromBefore)
    override fun markMusicDropHere() = montages.musicDrop.markHere()
    override fun confirmMusicDrop() = montages.musicDrop.confirm()
    override fun clearMusicDrop() = montages.musicDrop.clear()
    override fun closeMusicDrop() = montages.musicDrop.close()
    override fun resetDropLearning() = tastes.resetDropLearning()
    override fun forgetMusicDrop(key: String) = tastes.forgetMusicDrop(key)
    override fun replanMontage() = montages.replanMontage()

    // ---------------------------------------------------------------- publication YouTube

    override fun openPublish(video: Path) = publishing.openPublish(video)
    override fun closePublish() = publishing.closePublish()
    override fun updatePublish(change: (PublishUiState) -> PublishUiState) = publishing.updatePublish(change)
    override fun resetPublishText() = publishing.resetPublishText()
    override fun publishToYouTube() = publishing.publishToYouTube()
    override fun youtubeLogout() = publishing.youtubeLogout()
    override fun openYouTubeUpload() = publishing.openYouTubeUpload()
    override fun copyToClipboard(text: String) = publishing.copyToClipboard(text)
    override fun rateMusicFeel(vote: dev.highlights.montage.FeelVote) = montages.rateMusicFeel(vote)
    override fun makeThumbnail() = publishing.makeThumbnail()

    override fun editConfig() {
        backend?.configFile?.let(platform::edit)
    }

    override fun browse(uri: java.net.URI) = platform.browse(uri)

    // ---------------------------------------------------------------- analyses enregistrées

    override fun showVideos() = libraryViews.showVideos()
    override fun selectVideo(file: Path) = libraryViews.selectVideo(file)
    override fun redoVideo(file: Path) = libraryViews.redoVideo(file)
    override fun wantPicture(key: String) = pictures.want(key)
    override fun chooseLibraryItems(sessionFiles: List<Path>) = libraryViews.chooseLibraryItems(sessionFiles)
    override fun makeFromSelection(kind: String) = libraryViews.makeFromSelection(kind)
    override fun toggleAside() = libraryViews.toggleAside()
    override fun askTidy() = libraryViews.askTidy()
    override fun cancelTidy() = libraryViews.cancelTidy()
    override fun confirmTidy() = libraryViews.confirmTidy()
    override fun forgetMusicFeel(key: String) = tastes.forgetMusicFeel(key)
    override fun showLibrary() = libraryViews.showLibrary()
    override fun openLibraryItem(sessionFile: Path) = libraryViews.openLibraryItem(sessionFile)
    override fun toggleLibraryItem(sessionFile: Path) = libraryViews.toggleLibraryItem(sessionFile)
    override fun openLibraryItems(sessionFiles: List<Path>) = libraryViews.openLibraryItems(sessionFiles)
    override fun toggleLibraryItems(sessionFiles: List<Path>) = libraryViews.toggleLibraryItems(sessionFiles)
    override fun toggleClipGroup(key: Path) = libraryViews.toggleClipGroup(key)
    override fun openLibrarySelection() = libraryViews.openLibrarySelection()
    override fun findCapture(sessionFiles: List<Path>) = relocation.find(sessionFiles)
    override fun closeRelocation() = relocation.close()

    override fun askForget(sessionFile: Path) = libraryViews.askForget(sessionFile)
    override fun cancelForget() = libraryViews.cancelForget()
    override fun confirmForget() = libraryViews.confirmForget()

    // ---------------------------------------------------------------- recherche

    override fun showSearch() = libraryViews.showSearch()
    override fun closeSearch() = libraryViews.closeSearch()
    override fun updateSearch(change: (SearchState) -> SearchState) = libraryViews.updateSearch(change)
    override fun toggleMoment(key: String) = libraryViews.toggleMoment(key)
    override fun montageFromSearch() = libraryViews.montageFromSearch()

    // ---------------------------------------------------------------- statistiques

    override fun showStats() = libraryViews.showStats()
    override fun closeStats() = libraryViews.closeStats()

    // ---------------------------------------------------------------- goûts appris

    override fun showTaste() = tastes.showTaste()
    override fun closeTaste() = tastes.closeTaste()
    override fun askResetTaste() = tastes.askResetTaste()
    override fun cancelResetTaste() = tastes.cancelResetTaste()
    override fun confirmResetTaste() = tastes.confirmResetTaste()
    override fun resetTiming() = tastes.resetTiming()

    // ---------------------------------------------------------------- nouveau jeu

    private val newGame by lazy {
        NewGameController(_state, scope, platform, { backend?.configFile }, { title, block -> runTask(title, block = block) }, ::reportFailure)
    }

    override fun showNewGame() = newGame.show()
    override fun closeNewGame() = newGame.close()
    override fun chooseNewGameVideo() = newGame.chooseVideo()
    override fun updateNewGame(game: String?, time: String?) = newGame.update(game, time)
    override fun showNewGameFrame() = newGame.showFrame()
    override fun setNewGameBox(x: Double, y: Double, width: Double, height: Double) = newGame.setBox(x, y, width, height)
    override fun addNewGameMark() = newGame.addMark()
    override fun removeNewGameMark(index: Int) = newGame.removeMark(index)
    override fun scanNewGame() = newGame.scan()
    override fun toggleNewGameVerdict(method: String, index: Int) = newGame.toggleVerdict(method, index)
    override fun createNewGameProfile() = newGame.create()

    override fun setStatsGame(game: String) = libraryViews.setStatsGame(game)
    override fun refreshOutdated() = libraryViews.refreshOutdated()
    override fun recapEvening(date: String, profileId: String) = libraryViews.recapEvening(date, profileId)

    // ---------------------------------------------------------------- dossier surveillé

    override fun chooseWatchFolder() = watching.chooseWatchFolder()

    // ---------------------------------------------------------------- premier lancement

    override fun showSetup() = firstRun.show()
    override fun closeSetup() = firstRun.finish()
    override fun chooseSetupFolder(folder: Path) = firstRun.chooseFolder(folder)
    override fun chooseOtherSetupFolder() = firstRun.chooseOtherFolder()
    override fun setSetupWatch(watch: Boolean) = firstRun.setWatch(watch)
    override fun setSetupStep(step: SetupStep) = firstRun.setStep(step)
    override fun chooseSetupGame(profileId: String) = firstRun.chooseGame(profileId)
    override fun startFirstMontage() = firstRun.startFirstMontage()
    override fun openRecorderSite(kind: RecorderKind) = firstRun.openSite(kind)
    override fun chooseSetupVideo() = firstRun.chooseVideo(::chooseSource)

    /**
     * « Faire mon premier montage » : analyse des parties choisies (comme Analyser, réglages du profil), puis le parcours
     * du montage s'ouvre sur elles. Aucun moment : la même explication qu'après une analyse.
     */
    private fun firstMontage(files: List<Path>) {
        val p = backend?.pipeline ?: return
        if (files.isEmpty() || state.value.job != null) return
        val title = tr("ui.setup.job", "count" to files.size)
        withMemory(title, MEMORY_ANALYSIS) {
            enqueue(title, blocking = true) { progress ->
                val outcomes = p.analyzeAll(files, AnalyzeOptions(outputDir = state.value.settings.outputDir), progress)
                libraryViews.refreshLibrary()
                val analyzed = SessionState(outcomes.map { SessionEntry(it.session, it.sessionFile) })
                val first = outcomes.first().session
                val profile = p.profiles.byId(first.profileId)
                _state.update { s ->
                    s.copy(
                        sources = outcomes.map { SourceInfo(it.session.media.path, it.session.media, it.session.profileId, alreadyAnalyzed = true) },
                        session = analyzed.copy(selectedId = analyzed.segments.firstOrNull()?.key),
                        lastExport = null,
                        settings = s.settings.withProfileDefaults(profile).copy(profileId = profile.id).choosePreset(s.settings.preset, s.presets),
                    ).withoutScreens()
                }
                loadThumbnails()
                if (analyzed.highlights.isEmpty()) {
                    val warnings = outcomes.flatMap { o -> o.session.shownWarnings.map { w -> tr("ui.error.inFile", "file" to o.session.media.path.name, "detail" to w) } }
                    showError(tr("ui.error.noMomentTitle"), (warnings + tr("ui.setup.noMomentHint")).joinToString("\n"))
                } else {
                    montages.openMontage()
                }
                null
            }
        }
    }

    override fun stopWatching() = watching.stopWatching()

    // ---------------------------------------------------------------- montage automatique des soirées

    override fun setEveningMontage(enabled: Boolean) = watching.setEveningMontage(enabled)
    override fun setEveningDelay(text: String) = watching.setEveningDelay(text)
    override fun setEveningMinKills(count: Int) = watching.setEveningMinKills(count)
    override fun setEveningStyle(id: String?) = watching.setEveningStyle(id)
    override fun openLastEvening() = watching.openLastEvening()

    override fun setTheme(id: String) {
        Palette.theme = AppTheme.byId(id)
        themePrefs.save(Palette.theme)
    }

    override fun setLanguage(tag: String?) {
        languagePrefs.save(tag)
        val locale = I18n.setLanguage(tag)
        _state.update { s ->
            // Ce qui a été traduit d'avance (titre du traitement, erreur affichée) garde sa langue jusqu'au suivant.
            s.copy(language = locale.toLanguageTag(), publish = s.publish?.copy(language = YouTubeText.language(dev.highlights.core.config.YouTubeSettings())))
        }
    }

    // ---------------------------------------------------------------- signaler un problème

    override fun openReport() = reports.openReport()
    override fun reportError() = reports.reportError()
    override fun reportCrash() = reports.reportCrash()
    override fun dismissCrash() = reports.dismissCrash()
    fun onUncaughtException() = reports.onUncaughtException()
    override fun closeReport() = reports.closeReport()
    override fun saveReport() = reports.saveReport()
    override fun openIssuePage() = reports.openIssuePage()
    override fun revealReport() = reports.revealReport()
    override fun openLogsFolder() = reports.openLogsFolder()

    // ---------------------------------------------------------------- mémoire

    /** Traitement retenu par [withMemory] en attendant la décision de l'utilisateur. */
    private var memoryPending: (() -> Unit)? = null

    /**
     * Lance [start] si la machine a assez de mémoire disponible pour [task] ([needed] octets, mesuré sur de vraies
     * captures, voir [MEMORY_ANALYSIS]) ; sinon le retient et explique pourquoi, plutôt que de laisser FFmpeg ou la JVM
     * tomber au milieu du traitement.
     */
    internal fun withMemory(task: String, needed: Long, start: () -> Unit) {
        val available = runCatching { reportEnv.memory() }.getOrNull()
        if (available == null || available >= needed) return start()
        log.warn { "$task retenu : ${available shr 20} Mo disponibles pour ${needed shr 20} Mo" }
        memoryPending = start
        _state.update { it.copy(memoryWarning = MemoryWarning(task, available, needed)) }
    }

    override fun retryMemoryCheck() {
        val warning = state.value.memoryWarning ?: return
        val start = memoryPending ?: return dismissMemoryWarning()
        dismissMemoryWarning()
        withMemory(warning.task, warning.needed, start)
    }

    override fun startDespiteMemory() {
        val start = memoryPending
        dismissMemoryWarning()
        start?.invoke()
    }

    override fun dismissMemoryWarning() {
        memoryPending = null
        _state.update { it.copy(memoryWarning = null) }
    }

    override fun open(path: Path) = platform.open(path)

    // ---------------------------------------------------------------- lecteur intégré

    override val videoPlayer get() = player.current
    override fun playVideo(path: Path) = player.open(backend?.ffmpeg, path)

    override fun scrubSource(entry: Int, at: Duration) {
        val file = state.value.session?.entries?.getOrNull(entry)?.session?.media?.path ?: return
        player.scrub(backend?.ffmpeg, file, entry, at)
    }

    override fun scrubSourceEnd(play: Boolean) {
        player.endScrub(play)
    }

    override fun playerToggle() {
        player.toggle()
    }

    override fun playerSeek(at: Duration) {
        player.seek(at)
    }

    override fun playerScrub(at: Duration) {
        player.scrub(at)
    }

    override fun playerScrubEnd() {
        player.endScrub()
    }

    override fun closePlayer() = player.close()
    override fun reveal(path: Path) = platform.reveal(path)
    override fun dismissError() = _state.update { it.copy(error = null) }
    override fun dismissImagePreview() = _state.update { it.copy(imagePreview = null) }

    override fun setWebcamMode(mode: WebcamMode) {
        // Fichier demandé sans fichier choisi : le sélecteur s'ouvre tout de suite.
        _state.update { s -> s.copy(settings = s.settings.copy(webcam = s.settings.webcam.copy(mode = mode))) }
        if (mode == WebcamMode.FILE && state.value.settings.webcam.file == null) chooseWebcamFile()
    }

    override fun chooseWebcamFile() {
        val current = state.value.settings.webcam.file
        val file = platform.chooseVideos(current?.parent ?: state.value.source?.path?.parent).firstOrNull() ?: return
        _state.update { s -> s.copy(settings = s.settings.copy(webcam = s.settings.webcam.copy(mode = WebcamMode.FILE, file = file))) }
    }

    override fun setWebcamOffset(text: String) =
        _state.update { s -> s.copy(settings = s.settings.copy(webcam = s.settings.webcam.copy(offsetText = text))) }

    override fun previewWebcam() {
        val s = state.value
        val source = s.source ?: return
        val choice = s.settings.webcam.choice ?: return
        val p = backend?.pipeline ?: return
        if (s.busyWebcamPreview) return
        // Au pic du premier moment retenu s'il y en a un, sinon au milieu de la capture.
        val at = s.session?.entries?.firstOrNull { it.session.media.path == source.path }?.session?.highlights
            ?.firstOrNull { it.enabled }?.peak ?: (source.media.duration / 2)
        _state.update { it.copy(busyWebcamPreview = true) }
        scope.launch {
            try {
                val preview = withContext(Dispatchers.IO) {
                    p.reloadProfiles()
                    val feed = p.webcamFor(source.path, s.settings.profileId, choice, s.settings.webcam.offset)
                    val images = if (feed == null) emptyList() else p.preview(
                        source.path, at, s.settings.profileId, listOf(OutputFormat.VERTICAL, OutputFormat.LANDSCAPE), p.previewDir,
                        dev.highlights.core.model.WebcamChoice.Resolved(feed),
                    )
                    WebcamPreviewState(images, feed?.file, feed?.sync, feed?.offset)
                }
                _state.update { it.copy(webcamPreview = preview) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure(tr("ui.error.webcamPreview"), e)
            } finally {
                _state.update { it.copy(busyWebcamPreview = false) }
            }
        }
    }

    override fun dismissWebcamPreview() = _state.update { it.copy(webcamPreview = null) }

    // ---------------------------------------------------------------- interne

    internal fun currentProfileId(): String? {
        val s = state.value
        return s.session?.sessions?.firstOrNull()?.profileId ?: s.settings.profileId ?: s.source?.detectedProfileId
    }

    private fun updateSegments(change: (Segment) -> dev.highlights.core.model.Highlight) {
        _state.update { s ->
            val current = s.session ?: return@update s
            val entries = current.entries.mapIndexed { i, e ->
                e.copy(session = e.session.copy(highlights = e.session.highlights.map { h -> change(Segment(current.keyOf(i, h), i, h)) }))
            }
            s.copy(session = current.copy(entries = entries))
        }
        scheduleSave()
    }

    /** Sauvegarde différée : évite d'écrire la session à chaque cran du curseur. */
    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(600.milliseconds)
            state.value.session?.let { saveNow(it) }
        }
    }

    internal suspend fun saveNow(session: SessionState) = withContext(Dispatchers.IO) {
        session.entries.forEach { e ->
            runCatching { SessionStore.save(e.session, e.file) }
                .onFailure { log.warn(it) { "Sauvegarde de la session ${e.file} impossible" } }
        }
    }

    /** Vignettes manquantes des segments affichés, toutes captures confondues. */
    private fun loadThumbnails() {
        val p = backend?.pipeline ?: return
        val current = state.value.session ?: return
        thumbnailJob?.cancel()
        thumbnailJob = scope.launch {
            if (current.streaks == null) {
                val streaks = withContext(Dispatchers.IO) { runCatching { p.moments(current.entries.map { it.file to it.session }) }.onFailure { log.warn(it) { "Séries de kills impossibles" } }.getOrDefault(emptyList()) }
                _state.update { s -> s.copy(session = s.session?.copy(streaks = streaks)) }
            }
            for (segment in current.segments) {
                val h = segment.highlight
                val media = current.entries[segment.entry].session.media
                if (!media.path.exists()) continue
                val key = SessionState.thumbnailKey(segment.entry, h)
                if (state.value.session?.thumbnails?.containsKey(key) == true) continue
                val thumb = try {
                    withContext(Dispatchers.IO) { p.thumbnail(media, h.peak) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn { "Vignette impossible pour ${h.id} : ${e.message}" }
                    continue
                }
                _state.update { s -> s.copy(session = s.session?.let { it.copy(thumbnails = it.thumbnails + (key to thumb)) }) }
            }
        }
    }

    /** Lance un traitement long avec progression ; les erreurs deviennent une boîte de dialogue. */
    internal fun runTask(title: String, cancellable: Boolean = true, block: suspend (ProgressReporter) -> Unit) {
        if (mainJob?.isActive == true) return
        _state.update { it.copy(job = JobState(title, cancellable = cancellable), error = null) }
        val lastUpdate = AtomicLong(0)
        val tracker = ProgressTracker { snap ->
            val now = System.currentTimeMillis()
            if (snap.fraction >= 1.0 || now - lastUpdate.getAndUpdate { prev -> if (now - prev >= 100) now else prev } >= 100) {
                _state.update { s ->
                    s.copy(job = s.job?.copy(fraction = snap.fraction, stage = snap.stage, elapsed = snap.elapsed, eta = snap.eta))
                }
            }
        }
        mainJob = scope.launch {
            try {
                withContext(Dispatchers.Default) { block(tracker.root) }
            } catch (e: CancellationException) {
                log.info { "$title annulé" }
            } catch (e: Exception) {
                reportFailure(tr("ui.error.taskFailed", "task" to title), e)
            } catch (e: OutOfMemoryError) {
                // Le tas Java est plein : le traitement s'arrête, l'application reste debout et le dit.
                log.error(e) { "$title : mémoire épuisée" }
                showError(
                    tr("ui.error.taskFailed", "task" to title), tr("ui.memory.outOfMemory"),
                    listOf(tr("ui.error.log", "file" to LOG_FILE)),
                )
            } finally {
                // Un traitement bloquant de la file garde la main sur l'écran.
                _state.update { it.copy(job = blockingJob(queue.snapshot)) }
            }
        }
    }

    internal fun reportFailure(title: String, e: Exception) {
        when (e) {
            is FfmpegException -> {
                log.error { "$title : ${e.message}" }
                showError(
                    title, e.localizedMessage,
                    e.stderrTail.takeLast(20) + listOf("", tr("ui.error.step", "step" to e.description), tr("ui.error.command", "command" to e.commandLine), tr("ui.error.log", "file" to LOG_FILE)),
                )
            }
            is HighlightsException -> showError(title, e.localizedMessage)
            else -> {
                log.error(e) { title }
                showError(title, e.toString(), listOf(tr("ui.error.log", "file" to LOG_FILE)))
            }
        }
    }

    private fun showError(title: String, message: String, details: List<String> = emptyList()) {
        val lost = relocation.lostIn(listOf(message) + details)
        _state.update { it.copy(error = ErrorInfo(title, message, details, lost)) }
    }

    companion object {
        val LOG_FILE: String = Path.of(System.getProperty("user.home"), ".highlights", "logs", "highlights.log").toString()

        internal val REPORT_STAMP = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")

        /** « Écouter » une réaction : depuis un peu avant l'éclat, pour entendre ce qui l'a provoquée. */
        val REACTION_LEAD = 1500.milliseconds

        /**
         * Mémoire physique disponible demandée avant de lancer un traitement. FFmpeg tourne à côté de la JVM et compte
         * autant qu'elle : décodage de la capture pour l'analyse, une entrée par extrait (ou la pré-découpe) et
         * l'encodeur pour les rendus. Valeurs mesurées : voir docs/installation.md (configuration requise).
         */
        const val MEMORY_ANALYSIS: Long = 1L shl 30
        const val MEMORY_EXPORT: Long = 3L shl 29
        const val MEMORY_MONTAGE: Long = 3L shl 29
    }
}

/** Formats, seuil et cible par défaut du profil (le dossier de sortie est conservé). */
internal fun SettingsState.withProfileDefaults(profile: GameProfile): SettingsState {
    val target = profile.selection.target
    return copy(
        formats = profile.edit.formats.toSet(),
        threshold = profile.selection.threshold,
        targetMode = when {
            target.all -> TargetMode.ALL
            target.topN != null -> TargetMode.TOP_N
            else -> TargetMode.DURATION
        },
        durationText = target.totalDuration?.let { I18n.duration(it) } ?: durationText,
        topNText = target.topN?.toString() ?: topNText,
    )
}
