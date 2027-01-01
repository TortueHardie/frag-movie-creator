package dev.highlights.ui

import io.github.oshai.kotlinlogging.KotlinLogging
import dev.highlights.ui.AppController.Companion.MEMORY_EXPORT
import dev.highlights.ui.AppController.Companion.MEMORY_MONTAGE
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.HighlightsException
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.progress.ProgressTracker
import dev.highlights.core.session.Session
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.MontageOptions
import dev.highlights.pipeline.VariantPick
import dev.highlights.montage.MontageVariants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/** Logique du montage de kills : ouverture, morceau, plan recalculé à chaque correction, aperçus de variantes, rendu. */
internal class MontageController(private val app: AppController) {
    private val _state get() = app._state
    private val backend get() = app.backend
    private val intro get() = app.intro
    private val musicPrefs get() = app.musicPrefs
    private val platform get() = app.platform
    private val relocation get() = app.relocation
    private val scope get() = app.scope
    private val state get() = app.state

    private var planJob: Job? = null

    // ---------------------------------------------------------------- ouverture, morceau, rendu

    fun openMontage() {
        val s = state.value
        val p = backend?.pipeline ?: return
        val profileId = s.session?.sessions?.firstOrNull()?.profileId ?: return
        relocation.checkOpen()
        val montage = runCatching { p.profiles.byId(profileId).montage }.getOrNull()
        // Fichier de styles illisible : la fenêtre s'ouvre quand même, sans styles (l'erreur est dans le journal).
        val styles = runCatching { p.montageStyles }.onFailure { log.warn(it) { "Styles de montage illisibles" } }.getOrDefault(dev.highlights.core.model.MontageStyles.NONE)
        _state.update {
            it.copy(
                montage = MontageUiState(
                    music = it.lastMusic,
                    musicFromStart = it.lastMusic?.let(musicPrefs::fromStart) ?: false,
                    useLibrary = musicPrefs.useLibrary(),
                    musicLibrary = musicPrefs.library(),
                    maxDurationText = I18n.duration(montage?.maxDuration ?: 60.seconds),
                    fitKills = montage?.length?.fitKills ?: true,
                    formats = montage?.formats?.toSet() ?: setOf(OutputFormat.VERTICAL, OutputFormat.SOURCE),
                    rounds = montage?.killStyle?.deathEvent?.isNotEmpty() ?: true,
                    gameName = runCatching { p.profiles.byId(profileId).name }.getOrDefault(profileId),
                    skipAbilityKills = montage?.skipAbilityKills ?: false,
                    abilityKillsKnown = runCatching { p.profiles.byId(profileId).detectors.any { d -> d.enabled && d.type == "ammo-counter" } }.getOrDefault(false),
                    muteVoices = musicPrefs.muteVoices(),
                    songPins = musicPrefs.songPins() && montage?.songPins != false,
                    balance = montage?.audio?.balance ?: 0.0,
                    killCounter = montage?.text?.killCounter ?: dev.highlights.core.model.KillCounterMode.OFF,
                    roundScore = montage?.text?.roundScore ?: false,
                    roundScoreKnown = runCatching { p.profiles.byId(profileId).detectors.any { d -> d.enabled && d.type == "round-score" } }.getOrDefault(false),
                    platform = it.settings.platform,
                    styles = styles.styles,
                    profileKnobs = StyleKnobs.of(montage),
                ).chooseStyle(styles.default).choosePreset(it.settings.preset, it.presets),
            )
        }
        flow.loadKills()
        flow.loadSong()
    }

    fun closeMontage() {
        planJob?.cancel()
        musicEditor.close()
        _state.update { it.copy(montage = null) }
    }

    fun chooseMusic() {
        platform.chooseAudio(state.value.montage?.music?.parent ?: state.value.lastMusic?.parent)?.let(::useMusic)
    }

    /** [music] pour le montage ouvert, comme choisie à la main. */
    fun useMusic(music: Path) {
        _state.update { it.copy(montage = it.montage?.copy(music = music, useLibrary = false, musicFromStart = musicPrefs.fromStart(music)), lastMusic = music) }
        // Parcours : l'éditeur s'ouvrira à l'étape 3 ; une autre musique fait repartir ses repères de zéro.
        flow.musicChanged()
    }

    fun chooseMusicLibrary() {
        val current = state.value.montage?.musicLibrary ?: musicPrefs.library()
        platform.chooseDirectory(current ?: state.value.lastMusic?.parent, tr("ui.dialog.musicFolder"))?.let { dir ->
            _state.update { it.copy(montage = it.montage?.copy(musicLibrary = dir, useLibrary = true)) }
            flow.musicChanged()
        }
    }

    fun updateMontage(change: (MontageUiState) -> MontageUiState) {
        val before = state.value.montage
        _state.update { s -> s.copy(montage = s.montage?.let { m -> change(m).trackedFrom(m).presetTrackedFrom(m, s.presets) }) }
        val after = state.value.montage ?: return
        // Garder ses réactions coupe la case pour ce montage : ce n'est pas un renoncement au « sans voix ».
        val forReactions = after.reactions && before?.reactions == false
        if (before != null && before.muteVoices != after.muteVoices && !forReactions) musicPrefs.rememberMuteVoices(after.muteVoices)
        if (before != null && before.songPins != after.songPins) {
            musicPrefs.rememberSongPins(after.songPins)
            flow.songPinsChanged()
        }
    }

    fun createMontage() {
        val s = state.value
        val montage = s.montage ?: return
        if (montage.reactionMontage) return createReactionVideo(s, montage)
        val music = montage.musicSource ?: return
        if (!montage.useLibrary) musicPrefs.remember(music, montage.musicFromStart)
        musicPrefs.rememberLibrary(montage.musicLibrary, montage.useLibrary)
        val session = s.session ?: return
        val p = backend?.pipeline ?: return
        planJob?.cancel()
        _state.update { it.copy(montage = null) }
        val title = when {
            montage.reactionMontage -> tr("ui.job.reactionMontage", "track" to music.name)
            montage.useLibrary -> tr("ui.job.montageFolder", "folder" to music.name)
            else -> tr("ui.job.montage", "track" to music.name)
        }
        app.withMemory(title, MEMORY_MONTAGE) {
            app.enqueue(title) { progress ->
                app.saveNow(session)
                val result = p.killMontage(session.sessions, music, montageOptions(montage, s), progress)
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }

    /** Vidéo des réactions ([HighlightPipeline.reactionVideo]) : best-of ou partie entière, musique facultative. */
    private fun createReactionVideo(s: UiState, montage: MontageUiState) {
        val session = s.session ?: return
        val p = backend?.pipeline ?: return
        if (montage.reactionMusic && montage.music == null) return
        montage.reactionMusicPath?.let { musicPrefs.remember(it, montage.musicFromStart) }
        val options = reactionOptions(montage, s, intro.exportChoice())
        _state.update { it.copy(montage = null) }
        val title = tr(if (montage.wholeGame) "ui.job.reactionVideo.full" else "ui.job.reactionVideo")
        app.withMemory(title, MEMORY_EXPORT) {
            app.enqueue(title) { progress ->
                app.saveNow(session)
                val result = p.reactionVideo(session.sessions, options, progress)
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }

    /** Parties, musique et réglages des derniers aperçus : la variante choisie se rend avec exactement les mêmes. */
    private data class PendingVariants(val sessions: List<Session>, val music: Path, val options: MontageOptions, val file: Path)

    @Volatile
    private var pendingVariants: PendingVariants? = null

    fun previewMontage() {
        val s = state.value
        val montage = s.montage ?: return
        val music = montage.musicSource ?: return
        if (!montage.useLibrary) musicPrefs.remember(music, montage.musicFromStart)
        musicPrefs.rememberLibrary(montage.musicLibrary, montage.useLibrary)
        val session = s.session ?: return
        val p = backend?.pipeline ?: return
        _state.update { it.copy(montage = null, variants = null) }
        val options = montageOptions(montage, s)
        val title = tr("ui.job.previews", "track" to music.name)
        app.withMemory(title, MEMORY_MONTAGE) {
            app.enqueue(title) { progress ->
                app.saveNow(session)
                // Chaque aperçu se montre dès qu'il est prêt ; fenêtre fermée entre-temps : elle ne rouvre qu'à la fin.
                val ready = mutableListOf<dev.highlights.pipeline.VariantPreview>()
                val previews = p.montagePreviews(session.sessions, music, options, MontageVariants.DEFAULT_COUNT, progress) { preview, total ->
                    ready += preview
                    _state.update { if (it.variants == null && ready.size > 1) it else it.copy(variants = VariantsUiState.partial(ready.toList(), total, MontageVariants.DEFAULT_COUNT)) }
                }
                pendingVariants = PendingVariants(session.sessions, music, options, previews.variantsFile)
                _state.update { it.copy(variants = VariantsUiState.of(previews, MontageVariants.DEFAULT_COUNT)) }
                null
            }
        }
    }

    fun renderVariant(index: Int) {
        val pending = pendingVariants ?: return
        val p = backend?.pipeline ?: return
        _state.update { it.copy(variants = null) }
        val title = tr("ui.job.montage", "track" to pending.music.name)
        app.withMemory(title, MEMORY_MONTAGE) {
            app.enqueue(title) { progress ->
                val result = p.killMontage(pending.sessions, pending.music, pending.options.copy(pick = VariantPick(index, pending.file)), progress)
                _state.update { it.copy(lastExport = result, lastUpload = null) }
                result.videos.values.firstOrNull()
            }
        }
    }

    fun closeVariants() = _state.update { it.copy(variants = null) }

    /** Réglages du dialogue pour le pipeline : les mêmes pour la frise et pour le rendu, sinon le plan montré mentirait. */
    private fun montageOptions(montage: MontageUiState, s: UiState) = MontageOptions(
        // Miniature (habillage par défaut) de chaque vidéo : prête dans la fenêtre de publication ; le préréglage peut l'ôter.
        thumbnail = montage.thumbnailStyle.takeIf { montage.thumbnail },
        webcam = s.settings.webcam.choice,
        webcamOffset = s.settings.webcam.offset,
        formats = OutputFormat.entries.filter { it in montage.formats },
        outputDir = s.settings.outputDir,
        maxDuration = montage.maxDuration,
        fitKills = montage.fitKills,
        // Montée en puissance, whip pan, vitrine, ralenti, rythme rapide : plus dans l'application (les repères les
        // remplacent) ; le style les pose pour la proposition automatique.
        effectDensity = montage.density,
        zoom = montage.zoom,
        flash = montage.flash,
        whoosh = montage.whoosh,
        boostColors = montage.boostColors,
        motionBlur = montage.motionBlur,
        matchCut = montage.matchCut,
        rounds = montage.rounds,
        text = montage.text,
        killCounter = montage.killCounter,
        roundScore = montage.roundScore,
        audioBalance = montage.balance,
        gameAudio = montage.gameAudio,
        muteVoices = montage.muteVoices,
        reactions = montage.reactions,
        songPins = montage.songPins,
        // Bibliothèque : chaque musique garde son réglage « depuis le début ».
        musicFromStart = if (montage.useLibrary) null else montage.musicFromStart,
        fromStartMusics = if (montage.useLibrary) musicPrefs.fromStartMusics() else emptySet(),
        platform = montage.platform,
        onlyKills = montage.pick,
        oneTaps = montage.oneTaps,
        reactionMontage = montage.reactionMontage,
        reactionSpacing = if (montage.reactionSpacing) null else false,
        skipAbilityKills = montage.skipAbilityKills,
        // Les cases de la fenêtre sont déjà passées ; le style garde ce qu'elle ne montre pas (accroche, rampes…).
        style = montage.style,
        constraints = montage.constraints,
        intro = intro.exportChoice().first,
        introSettings = intro.exportChoice().second,
    )

    // ---------------------------------------------------------------- frise du plan de montage

    /**
     * Toute correction replanifie aussitôt, comme l'épingle : l'utilisateur voit l'effet de son clic sans passer par
     * « Replanifier » (demandé le 20/11 ; le bouton reste pour relancer après une erreur).
     */
    fun editMontageKill(kills: List<String>, edit: KillEdit) {
        updateMontage { it.copy(constraints = it.constraints.edit(kills.map(dev.highlights.montage.KillRef::parse), edit)) }
        replanIfOpen()
    }

    /** Replanifie si la frise est ouverte (une correction posée ailleurs n'a pas de plan à rafraîchir). */
    private fun replanIfOpen() {
        if (state.value.montage?.plan != null) replanMontage()
    }

    fun pinMontageKill(kills: List<String>, musicSeconds: Double) {
        val at = (musicSeconds * 1_000_000).roundToLong().microseconds
        updateMontage { it.copy(constraints = it.constraints.pinAt(kills.map(dev.highlights.montage.KillRef::parse), at)) }
        replanMontage()
    }

    fun resetMontagePlan() {
        updateMontage { it.copy(constraints = dev.highlights.montage.MontageConstraints.NONE) }
        replanIfOpen()
    }

    val killTiming = KillTimingController(
        scope, _state, { backend?.pipeline }, ::updateMontage, ::replanMontage,
        players = { backend?.ffmpeg?.let { dev.highlights.ui.player.VideoPlayer(it, scope) } },
    )
    fun clearKillCut(kill: String, start: Boolean) {
        val ref = runCatching { dev.highlights.montage.KillRef.parse(kill) }.getOrNull() ?: return
        updateMontage { it.copy(constraints = it.constraints.clearCut(ref, start)) }
        replanIfOpen()
    }
    fun removeMontageRange(index: Int) {
        updateMontage { it.copy(constraints = it.constraints.removeRange(index)) }
        replanIfOpen()
    }
    val musicDrop = MusicDropController(scope, _state, { backend?.pipeline }, ::replanMontage, updateMontage = ::updateMontage)
    val musicEditor = MusicEditorController(scope, _state, { backend?.pipeline }, ::updateMontage, ::replanMontage, recordLayout = ::recordLayout)

    /** Dernier plan calculé (celui de la proposition quand on valide l'étape 1). */
    @Volatile private var lastPlanned: dev.highlights.pipeline.PlannedMontage? = null

    private fun recordLayout(auto: dev.highlights.montage.MusicIntents, final: dev.highlights.montage.MusicIntents) {
        val planned = lastPlanned ?: return
        val p = backend?.pipeline ?: return
        scope.launch(Dispatchers.IO) { runCatching { p.recordIntents(planned, auto, final) } }
    }
    fun cancelPlan() {
        closeMusicEditor()
        flow.go(MontageStep.MUSIC)
    }
    fun closeMusicEditor() {
        planJob?.cancel()
        musicEditor.close()
    }
    val flow = MontageFlowController(
        scope, _state, { backend?.pipeline }, ::replanMontage,
        openEditor = { musicEditor.open() }, closeEditor = { musicEditor.close() },
        placeClips = { musicEditor.placeClips() }, backToKills = { musicEditor.backToKills() },
    )
    fun goMontageStep(step: String) {
        if (state.value.montage?.reactionMontage == true) runCatching { ReactionStep.valueOf(step) }.getOrNull()?.let(flow::goReaction)
        else runCatching { MontageStep.valueOf(step) }.getOrNull()?.let(flow::go)
    }
    fun openReactionMontage() {
        openMontage()
        _state.update { s -> s.copy(montage = s.montage?.copy(reactionMontage = true, oneTaps = false)) }
        flow.loadReactions()
    }
    /** Aperçu 360p du montage tel que l'éditeur le montre (une variante, la mieux notée), lu dans le lecteur intégré. */
    fun previewEditedMontage() {
        val s = state.value
        val montage = s.montage ?: return
        val music = montage.musicSource ?: return
        val session = s.session ?: return
        val p = backend?.pipeline ?: return
        val options = montageOptions(montage, s)
        val title = tr("ui.job.previews", "track" to music.name)
        app.withMemory(title, MEMORY_MONTAGE) {
            app.enqueue(title) { progress ->
                val previews = p.montagePreviews(session.sessions, music, options, 1, progress) { _, _ -> }
                previews.previews.firstOrNull()?.video?.also { video -> scope.launch { app.playVideo(video) } }
            }
        }
    }

    fun openKillOnMusic(kill: String) {
        killTiming.close()
        musicDrop.openForKill(kill)
    }
    fun replanMontage() {
        val s = state.value
        val montage = s.montage ?: return
        val music = montage.musicSource ?: return
        val session = s.session ?: return
        val p = backend?.pipeline ?: return
        val constraints = montage.constraints
        planJob?.cancel()
        val since = System.currentTimeMillis()
        updatePlan { it.copy(loading = true, fraction = 0.0, stage = "", eta = null, since = since, took = null, error = null) }
        planJob = scope.launch {
            try {
                val tracker = ProgressTracker { snap ->
                    // Un plan remplacé par le suivant ne doit plus écrire son avancement dans celui-ci.
                    updatePlan { if (it.since != since) it else it.copy(fraction = snap.fraction, stage = listOfNotNull(snap.stage, snap.detail).filter(String::isNotEmpty).joinToString(" · "), eta = snap.eta) }
                }
                // Pas de rendu : la musique, l'inspection des kills (en cache après le premier plan) et la planification.
                val planned = withContext(Dispatchers.Default) { p.planKillMontage(session.sessions, music, montageOptions(montage, s), tracker.root) }
                // Gardé tant que l'étape 1 n'est pas validée : c'est la proposition qu'on enregistre avec le placement.
                if (state.value.montage?.constraints?.let { it.layout == null && it.intents == null } == true) lastPlanned = planned
                val view = PlanView.of(planned)
                updatePlan { it.copy(loading = false, view = view, planned = constraints, error = null, took = (System.currentTimeMillis() - since).milliseconds) }
                // La drop du plan (posée à l'instant dans l'outil) suit dans le morceau du parcours.
                _state.update { s ->
                    s.copy(montage = s.montage?.let { m -> m.song?.takeIf { it.file == view.musicPath }?.let { song -> m.copy(song = song.copy(drop = view.dropAt?.let { view.musicStart + it } ?: song.drop)) } ?: m })
                }
                // Dossier de musiques : le morceau retenu par le plan devient celui de l'éditeur (étape 3).
                state.value.montage?.takeIf { it.useLibrary && it.step == MontageStep.ON_MUSIC }?.let { m ->
                    view.musicPath?.let { file ->
                        _state.update { s -> s.copy(montage = s.montage?.copy(music = file, useLibrary = false)) }
                        flow.loadSong()
                        musicEditor.open()
                        return@launch
                    }
                }
                musicEditor.planned(view)
                val known = state.value.montage?.plan?.thumbnails.orEmpty()
                for (g in (view.clips.mapNotNull { it.group } + view.left.take(PLAN_THUMBNAILS)).filter { it.key !in known }) {
                    val image = runCatching { withContext(Dispatchers.IO) { p.thumbnail(g.media, g.kills.last(), CLIP_IMAGE_WIDTH) } }.getOrNull() ?: continue
                    updatePlan { it.copy(thumbnails = it.thumbnails + (g.key to image)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: HighlightsException) {
                // Correction impossible (ou kill introuvable) : dite dans la frise, le dernier plan reste affiché.
                updatePlan { it.copy(loading = false, planned = constraints, error = e.localizedMessage) }
                relocation.checkOpen()
            } catch (e: Exception) {
                updatePlan { it.copy(loading = false, error = e.localizedMessage ?: e.toString()) }
                app.reportFailure(tr("ui.montagePlan.failed"), e)
            } catch (e: OutOfMemoryError) {
                // Sans ceci, l'écran restait à « calcul du plan » pour toujours.
                log.error(e) { "Plan du montage : mémoire épuisée" }
                updatePlan { it.copy(loading = false, error = tr("ui.memory.outOfMemory")) }
            }
        }
    }

    private fun updatePlan(change: (MontagePlanState) -> MontagePlanState) =
        _state.update { s -> s.copy(montage = s.montage?.let { m -> m.plan?.let { m.copy(plan = change(it)) } ?: m }) }

    // ---------------------------------------------------------------- ressenti du morceau

    fun rateMusicFeel(vote: dev.highlights.montage.FeelVote) {
        val result = state.value.lastExport ?: return
        val music = result.music ?: return
        val p = backend?.pipeline ?: return
        val hadFast = (result.fastShots ?: 0) > 0
        // Réponse affichée tout de suite ; les mesures de la musique (pour l'apprentissage) se lisent ensuite.
        _state.update { s -> s.copy(musicFeels = s.musicFeels + (result.report to vote.feel(hadFast))) }
        scope.launch {
            try {
                withContext(Dispatchers.IO) { p.rateMusic(music, vote, hadFast) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { s -> s.copy(musicFeels = s.musicFeels - result.report) }
                app.reportFailure(tr("ui.error.musicFeel"), e)
            }
        }
    }
}
