package dev.highlights.pipeline

import dev.highlights.core.i18n.tr
import dev.highlights.core.model.MusicFeel
import dev.highlights.core.i18n.Message
import dev.highlights.core.HighlightsException
import dev.highlights.core.InputException
import dev.highlights.core.analysis.DetectorRegistry
import dev.highlights.core.config.LoadedConfig
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.MontageStyle
import dev.highlights.core.model.PlatformProfile
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.profile.ProfileRepository
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.editing.CardStill
import dev.highlights.export.ExportResult
import dev.highlights.export.Exporter
import dev.highlights.montage.DrumHit
import dev.highlights.montage.FeelEntry
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.MusicPcm
import dev.highlights.montage.FeelVote
import dev.highlights.montage.KillRef
import dev.highlights.montage.TasteHistory
import dev.highlights.montage.KillFrame
import dev.highlights.montage.KillFrames
import dev.highlights.montage.KillMontageExporter
import dev.highlights.montage.ExpectedKill
import dev.highlights.montage.KillGrouping
import dev.highlights.montage.MontageCheck
import dev.highlights.montage.ShownKill
import dev.highlights.montage.ThumbnailStyle
import dev.highlights.montage.MusicAnalysis
import dev.highlights.scoring.MomentEdits
import dev.highlights.scoring.ScoringEngine
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import java.nio.file.Path
import java.time.Instant
import java.util.Collections
import kotlin.io.path.copyTo
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension
import kotlin.math.roundToInt
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/** Point d'entrée du cœur, indépendant de toute interface (CLI, Compose, watch folder). */
class HighlightPipeline(
    private val config: LoadedConfig,
    private val ffmpeg: FfmpegService,
    profiles: ProfileRepository,
    private val detectors: DetectorRegistry,
    private val scoring: ScoringEngine,
    private val exporter: Exporter,
    private val montageExporter: KillMontageExporter,
) {
    private val core = PipelineCore(config, ffmpeg, scoring, profiles)
    private val memory = MontageMemory(core)
    private val detection = DetectorRunner(core, detectors)
    private val exports = ExportJobs(core, exporter)
    private val reactions = ReactionJobs(core, exporter)
    private val montages = MontageJobs(core, memory, reactions, montageExporter)

    val profiles: ProfileRepository get() = core.profiles

    /** Dossier de sortie par défaut (app.yaml). */
    val defaultOutputDir: Path get() = config.outputDir

    val profilesDir: Path get() = config.profilesDir

    /**
     * Diagnostic de la machine et de la configuration (rapport de problème, commande `doctor`) ; null si FFmpeg n'est
     * pas un vrai processus (tests).
     */
    suspend fun diagnostics(): List<DiagnosticSection>? =
        (ffmpeg as? dev.highlights.ffmpeg.ProcessFfmpegService)?.let { Diagnostics(config, it, profiles, detectors).run() }

    /** Instants où un montage poserait les kills de [session] (voir [MontageJobs.killMoments]). */
    suspend fun killMoments(session: Session): List<Duration> = montages.killMoments(session)

    /** Relit une vidéo de montage : chaque kill de [kills] s'y voit-il à son instant ? */
    suspend fun checkMontage(video: Path, kills: List<ExpectedKill>, progress: ProgressReporter): List<ShownKill> =
        MontageCheck(ffmpeg).check(video, montageFps(video), kills, progress)

    /** Image de contrôle d'un kill : le montage à gauche, la capture à droite. */
    suspend fun checkPicture(video: Path, kill: ExpectedKill, target: Path) = MontageCheck(ffmpeg).picture(video, montageFps(video), kill, target)

    private suspend fun montageFps(video: Path): Int = checkNotNull(ffmpeg.probe(video).video) { "$video sans image" }.fps.roundToInt()

    private val killFrames = KillFrames(ffmpeg, config.workDir.resolve("cache").resolve("kill-frames"))

    /**
     * Son de la capture autour d'un kill ([half] de chaque côté de [center]), pour le caler à l'écoute : son début dans la
     * capture et le PCM (16 kHz : forme d'onde seulement, l'écoute passe par le lecteur intégré). Null sans piste son.
     */
    suspend fun killAudio(media: MediaInfo, center: Duration, half: Duration = KILL_AUDIO_HALF): KillAudio? {
        if (media.audio.isEmpty()) return null
        val start = (center - half).coerceAtLeast(Duration.ZERO)
        return KillAudio(start, MusicPcm.decode(ffmpeg, media.path, rate = 16_000, from = start, length = center + half - start))
    }

    /** Toutes les images de la capture autour de l'instant [center] d'un kill, pour le caler à l'image (frise du plan). */
    suspend fun killFrames(media: MediaInfo, center: Duration): List<KillFrame> = killFrames.around(media, center)

    /** Soirées déjà montées par le montage de soirée (voir [EveningHistory]). */
    val eveningHistory = EveningHistory(config.outputDir.resolve("sessions").resolve("evening-montages.json"))

    /** Analyses déjà faites : une capture inchangée n'est pas réanalysée. */
    val library = AnalysisLibrary(config.outputDir.resolve("sessions").resolve("library.json"))

    /** Rattache les analyses à leurs captures déplacées, sans réanalyser. */
    val relocator = CaptureRelocator(library, montages.inspections, core::probe)

    /** Publication sur YouTube ; [browse] ouvre la page de connexion de Google. */
    fun youtube(browse: (java.net.URI) -> Unit): YouTubePublisher = YouTubePublisher(config, ffmpeg, { profiles }, browse)

    /**
     * Bilan de chaque partie analysée, pour les statistiques par soirée ([Statistics.evenings]). Une partie par capture
     * (la plus récente analyse ; la même capture analysée sous deux chemins aussi : même instant, même durée), les kills
     * d'un clip déjà vus dans un clip plus ancien retirés ([ClipRepeats.remove]), et les jeux dont le profil ne voit aucun kill aussi. Les sessions
     * illisibles sont ignorées.
     */
    fun statistics(): List<GameStats> = analyzedGames().flatMap { g -> g.sessions.map { (file, session) -> g.stats(file, session) } }

    /** Soirées des parties analysées (voir [EveningPlanner.of]), la plus récente d'abord. */
    fun evenings(): List<Evening> = EveningPlanner.of(statistics())

    /**
     * Les parties de [sessionFiles] prises comme une soirée, telles quelles : ni découpage de 6 h à 6 h, ni dédoublonnage
     * (deux captures sans date d'enregistrement, copiées à la même minute, passent sinon pour la même partie).
     */
    fun eveningOf(sessionFiles: List<Path>): Evening {
        val wanted = sessionFiles.map { it.toAbsolutePath().normalize() }.toSet()
        val games = statistics().filter { it.sessionFile.toAbsolutePath().normalize() in wanted }.distinctBy { it.sessionFile.toAbsolutePath().normalize() }
            .sortedBy { it.playedAt }
        if (games.isEmpty()) throw InputException(Message("error.recap.noMoments"))
        val zone = java.time.ZoneId.systemDefault()
        val start = games.firstNotNullOfOrNull { it.playedAt } ?: Instant.now()
        return Evening(
            date = start.atZone(zone).minusHours(Statistics.EVENING_END.inWholeHours).toLocalDate(),
            game = games.first().game,
            profileId = games.first().profileId,
            sessionFiles = games.map { it.sessionFile },
            sources = games.map { it.source },
            kills = games.sumOf { it.kills },
            end = games.maxOf { (it.playedAt ?: start) + java.time.Duration.ofMillis(it.duration.inWholeMilliseconds) },
            games = games,
        )
    }

    /**
     * Montage kills d'une soirée entière ([killMontage] de toutes ses parties), retenu dans [eveningHistory] : le
     * montage automatique ne la refera pas. Un échec y est retenu aussi, puis relancé.
     */
    suspend fun eveningMontage(evening: Evening, music: Path, options: MontageOptions, progress: ProgressReporter): ExportResult {
        val sessions = evening.sessionFiles.map(SessionStore::load)
        return try {
            montages.killMontage(sessions, music, options, progress).also { eveningHistory.record(evening, it.videos.values.firstOrNull()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            eveningHistory.record(evening, null, e.message ?: e.toString())
            throw e
        }
    }

    /**
     * Moments (groupes de kills, comme le montage les forme) des parties analysées qui répondent à [query], du plus
     * important au moins important. Mêmes parties que les statistiques : une même partie enregistrée deux fois ne
     * donne pas deux fois ses moments. Les parties dont la capture n'existe plus (effacée depuis l'analyse) restent
     * dans les statistiques, pas dans la recherche : leurs moments ne se monteraient pas.
     */
    fun search(query: MomentQuery): List<FoundMoment> {
        val games = analyzedGames()
        val kept = Statistics.distinctGames(games.flatMap { g -> g.sessions.map { (file, session) -> g.stats(file, session) } })
            .map { it.sessionFile }.toSet()
        return games.flatMap { g ->
            g.sessions.filter { it.first in kept && it.second.media.path.isRegularFile() }.flatMap { (file, session) ->
                dev.highlights.montage.KillGrouping.groups(listOf(session), g.settings)
                    .map { FoundMoment.of(file, g.name, g.profileId, session.media.recordedAt, it, file in g.outdated) }
            }
        }.filter { query.matches(it) }.sortedWith(compareByDescending<FoundMoment> { it.rank }.thenByDescending { it.playedAt })
    }

    /**
     * Parties analysées d'un même profil, et ce qu'il sait détecter. [outdated] : sessions analysées avec d'autres
     * réglages de détection que ceux du profil aujourd'hui (empreinte de la bibliothèque).
     */
    private class AnalyzedGames(
        val profileId: String,
        val name: String,
        val settings: dev.highlights.core.model.MontageSettings,
        val sessions: List<Pair<Path, Session>>,
        val outdated: Set<Path>,
    ) {
        private val deaths = Statistics.sources(sessions.map { it.second }, settings.killStyle.deathKinds)
        private val headshots = Statistics.sources(sessions.map { it.second }, settings.killStyle.headshotEvent)
        private val clutches = Statistics.sources(sessions.map { it.second }, settings.killStyle.clutchEvent)

        fun stats(file: Path, session: Session) = Statistics.game(session, settings, file, name, deaths, headshots, file in outdated, clutches)
    }

    /**
     * Réanalyse les captures dont l'analyse date d'anciens réglages de détection (voir [GameStats.outdated]), pour que
     * leurs statistiques soient à jour. Leur session est remplacée, les moments décochés, retouchés ou ajoutés gardés. Renvoie
     * le nombre de captures réanalysées ; celles qui n'existent plus sont passées.
     */
    suspend fun refreshOutdated(progress: ProgressReporter): Int {
        val outdated = statistics().filter { it.outdated && it.source.isRegularFile() }
        outdated.forEachIndexed { i, g ->
            analyze(g.source, AnalyzeOptions(profileId = g.profileId, reuse = false, keepEdits = true), progress.child("${g.source.fileName} (${i + 1}/${outdated.size})", 1.0 / outdated.size))
        }
        return outdated.size
    }

    private fun analyzedGames(): List<AnalyzedGames> {
        val entries = library.entries()
        val fingerprints = entries.associate { it.sessionFile to it.fingerprint }
        val loaded = entries
            .distinctBy { it.source }
            .distinctBy { (it.recordedAt ?: it.analyzedAt) to it.duration }
            .mapNotNull { e ->
                runCatching { e.sessionFile to SessionStore.load(e.sessionFile) }
                    .onFailure { log.warn { "Session illisible pour les statistiques (${e.sessionFile}) : ${it.message}" } }
                    .getOrNull()
            }
        return loaded.groupBy { it.second.profileId }.mapNotNull { (profileId, found) ->
            // Clips sauvegardés deux fois de suite (tampon de rejeu) : leurs kills communs ne comptent qu'une fois.
            val list = found.map { it.first }.zip(ClipRepeats.remove(found.map { it.second }))
            val profile = runCatching { profiles.byId(profileId) }.getOrNull()
            val settings = profile?.montage ?: dev.highlights.core.model.MontageSettings()
            if (Statistics.sources(list.map { it.second }, settings.killEvent).isEmpty()) return@mapNotNull null
            val current = profile?.let(AnalysisLibrary::fingerprint)
            val outdated = list.map { it.first }.filter { file -> current != null && fingerprints[file] != null && fingerprints[file] != current }.toSet()
            AnalyzedGames(profileId, profile?.displayName ?: profileId, settings, list, outdated)
        }
    }

    /** Plateformes connues (app.yaml compris), par identifiant. */
    val platforms: Map<String, PlatformProfile> get() = config.platforms

    /** Préréglages d'export (`config/export-presets.yaml`), relus à chaque appel. */
    val exportPresets: dev.highlights.core.model.ExportPresets get() = config.loadExportPresets()

    /** Préréglage [id], vérifié ([ExportPresetRules.resolve]), ou une erreur qui liste ceux qui existent. */
    fun exportPreset(id: String): dev.highlights.core.model.ExportPreset = ExportPresetRules.resolve(id, exportPresets, platforms, montageStyles)

    /** Relit les profils sur disque (après modification d'un YAML). */
    fun reloadProfiles() {
        core.profiles = ProfileRepository.loadDirectory(config.profilesDir)
    }

    /** Profil qui serait utilisé pour ce fichier. */
    fun resolveProfile(file: Path, forcedId: String? = null): GameProfile = profiles.resolve(file, forcedId)

    private val modelDownloader = ModelDownloader()

    /** Paquets de sous-titres téléchargeables et ce qui en est déjà installé dans le dossier de configuration. */
    fun modelPacks(): List<ModelPackStatus> = ModelPacks.status(config.baseDir)

    /** Télécharge un paquet de sous-titres (reprend un téléchargement coupé ; les fichiers déjà là ne sont pas refaits). */
    suspend fun downloadModels(id: ModelPackId, progress: ProgressReporter = ProgressReporter.NONE) =
        modelDownloader.install(ModelPacks.of(id), config.baseDir, progress)

    /**
     * Paquets qu'un export de ces parties utiliserait et qui manquent : sous-titres d'un montage story (et choix des
     * répliques s'il est demandé par le profil). Vide en style simple ou sous-titres éteints.
     */
    fun missingModelPacks(sessions: List<Session>, style: EditStyle? = null): List<ModelPackId> {
        val profile = sessions.firstOrNull()?.let { profiles.byId(it.profileId) } ?: return emptyList()
        val captions = profile.edit.story.captions
        if ((style ?: profile.edit.style) != EditStyle.STORY || !captions.enabled) return emptyList()
        val missing = modelPacks().filterNot { it.installed }.map { it.id }
        return missing.filter { it == ModelPackId.SUBTITLES || (it == ModelPackId.LINES && captions.pick.enabled) }
    }

    suspend fun analyze(file: Path, options: AnalyzeOptions, progress: ProgressReporter): AnalysisOutcome =
        analyze(file, options, progress, file.nameWithoutExtension)

    /** [sessionName] : nom du fichier de session, sans extension. */
    private suspend fun analyze(file: Path, options: AnalyzeOptions, progress: ProgressReporter, sessionName: String): AnalysisOutcome {
        core.validateInput(file)
        val profileForFile = profiles.resolve(file, options.profileId)
        val fingerprint = AnalysisLibrary.fingerprint(profileForFile)
        val stamp = AnalysisLibrary.stamp(file)
        if (options.reuse) {
            library.find(file, profileForFile.id, fingerprint)?.let { entry -> reuse(entry, profileForFile, options, progress)?.let { return it } }
        }
        val probeStep = progress.child(tr("progress.probe"), 0.02)
        // Plusieurs pistes audio : on les écoute pour savoir laquelle est le jeu, le micro, le chat (AudioTracks).
        val media = RoleListener(ffmpeg).listen(TrackListener(ffmpeg).listen(ffmpeg.probe(file)))
        probeStep.complete()
        if (media.video == null) throw InputException(Message("error.input.noVideo", "file" to file))
        if (!media.duration.isPositive()) throw InputException(Message("error.input.zeroDuration", "file" to file))

        val profile = profileForFile
        val selection = profile.selection.let { s ->
            s.copy(threshold = options.threshold ?: s.threshold, target = options.target ?: s.target, requiredEvent = options.requiredEvent)
        }
        log.info { "Analyse de ${media.path} (${media.duration}, ${media.audio.size} piste(s) audio) avec le profil ${profile.id}" }

        val grid = WindowGrid(profile.window.size, profile.window.hop, media.duration)
        val warnings = Collections.synchronizedList(mutableListOf<Message>())

        val tracks = core.withJobDir { workDir ->
            detection.runDetectors(profile, media, grid, workDir, progress.child(tr("progress.analysis"), 0.93), warnings)
        }
        if (tracks.all { it.second.isMissing }) {
            throw HighlightsException(Message("error.analysis.noSignal", "file" to file, "reasons" to warnings.toList().ifEmpty { listOf(Message("notice.detectors.empty")) }))
        }

        val scoreStep = progress.child(tr("progress.scoring"), 0.05)
        val timeline = scoring.score(tracks, grid)
        val selected = scoring.select(timeline, selection, media.path)
        // Relue seulement ici : un moment décoché pendant l'analyse compte aussi.
        val previous = if (options.reuse || options.keepEdits) previousSession(file, profile) else null
        val highlights = previous?.let { MomentEdits.preserveManual(it.highlights, selected) } ?: selected
        scoreStep.complete()

        if (highlights.isEmpty()) {
            warnings += Message("notice.belowThreshold", "threshold" to selection.threshold, "max" to (timeline.total.maxOrNull() ?: 0.0))
        }
        val session = Session(
            createdAt = Instant.now(),
            media = media,
            profileId = profile.id,
            timeline = timeline,
            highlights = highlights,
            warnings = warnings.map { it.english() },
            notices = warnings.toList(),
        )
        val sessionFile = (options.outputDir ?: config.outputDir).resolve("sessions").resolve("$sessionName.session.json")
        SessionStore.save(session, sessionFile)
        log.info { "${highlights.size} moment(s) retenu(s), session : $sessionFile" }
        val outcome = AnalysisOutcome(session, sessionFile, profile)
        // Empreinte prise avant l'analyse : une capture encore en cours d'écriture ne passe pas pour analysée en entier.
        if (stamp != null && AnalysisLibrary.stamp(file) == stamp) library.record(libraryEntry(outcome, fingerprint, stamp))
        return outcome
    }

    /** Dernière session de cette capture avec ce profil, même périmée ; null s'il n'y en a pas ou si elle n'est plus lisible. */
    private fun previousSession(file: Path, profile: GameProfile): Session? {
        val entry = library.previous(file, profile.id) ?: return null
        return try {
            SessionStore.load(entry.sessionFile).takeIf { it.isOf(entry) }
        } catch (e: HighlightsException) {
            log.warn { "Analyse précédente illisible, choix des moments perdus : ${e.message}" }
            null
        }
    }

    /** Deux captures du même nom dans des dossiers différents écrivent la même session : celle-ci a pu être remplacée. */
    private fun Session.isOf(entry: LibraryEntry): Boolean =
        media.path.toAbsolutePath().normalize() == entry.source && profileId == entry.profileId

    /**
     * Reprend une analyse de la mémoire : la timeline est gardée, seule la sélection est recalculée avec les réglages
     * demandés (les moments décochés le restent). null si la session n'est plus lisible : on réanalyse alors.
     */
    private fun reuse(entry: LibraryEntry, profile: GameProfile, options: AnalyzeOptions, progress: ProgressReporter): AnalysisOutcome? {
        val stored = try {
            SessionStore.load(entry.sessionFile)
        } catch (e: HighlightsException) {
            log.warn { "Analyse enregistrée illisible, nouvelle analyse : ${e.message}" }
            return null
        }
        if (!stored.isOf(entry)) return null
        val session = core.reselect(stored, options.threshold, options.target, options.requiredEvent)
        SessionStore.save(session, entry.sessionFile)
        progress.child(tr("progress.reused"), 1.0).complete()
        log.info { "${entry.source} déjà analysé le ${entry.analyzedAt} : analyse reprise (${entry.sessionFile})" }
        return AnalysisOutcome(session, entry.sessionFile, profile, reused = true)
    }

    /**
     * Analyse plusieurs captures d'une même soirée pour en faire un seul montage. Chaque capture garde sa session ;
     * la cible (top N, durée) vaut pour l'ensemble : les meilleurs moments de toutes les parties, pas de chacune.
     * Les sessions sont rendues dans l'ordre d'enregistrement des captures.
     */
    suspend fun analyzeAll(files: List<Path>, options: AnalyzeOptions, progress: ProgressReporter): List<AnalysisOutcome> {
        if (files.isEmpty()) throw InputException(Message("error.analysis.noVideos"))
        files.forEach(core::validateInput)
        val distinct = files.map { it.toAbsolutePath().normalize() }.distinct()
        // Deux captures du même nom (dossiers différents) ne doivent pas écrire la même session.
        val names = distinct.map { it.nameWithoutExtension }
        val outcomes = distinct.mapIndexed { i, file ->
            val name = if (names.count { it == names[i] } > 1) "${file.parent?.fileName ?: "capture"}_${names[i]}_${i + 1}" else names[i]
            analyze(file, options, progress.child("${file.fileName} (${i + 1}/${distinct.size})", 1.0 / distinct.size), name)
        }.sortedWith(compareBy(MediaInfo.RECORDING_ORDER) { it.session.media })
        if (outcomes.size == 1) return outcomes
        val reselected = core.reselectAll(outcomes.map { it.session }, options.threshold, options.target, options.requiredEvent)
        return outcomes.zip(reselected) { outcome, session ->
            SessionStore.save(session, outcome.sessionFile)
            outcome.copy(session = session)
        }.also { all -> log.info { "${all.sumOf { it.session.highlights.size }} moment(s) retenu(s) sur ${all.size} captures" } }
    }

    /** Miniature YouTube de [video] (highlights ou montage kills), d'après le rapport écrit avec elle ([Thumbnails]). */
    suspend fun miniature(video: Path, style: ThumbnailStyle = ThumbnailStyle.DEFAULT): Path = core.thumbnails.make(video, style)

    /** Webcam trouvée et calée pour la capture [file] (aperçu de la disposition dans l'application) ; null si aucune. */
    suspend fun webcamFor(file: Path, profileId: String?, choice: dev.highlights.core.model.WebcamChoice, offset: Duration?): dev.highlights.core.model.WebcamFeed? {
        val media = ffmpeg.probe(file)
        val profile = profiles.resolve(file, profileId)
        return Webcams(ffmpeg).setup(listOf(media), choice, offset, core.gradedEdit(profile), profile.audio).feeds[media.path]
    }

    /** Vignette JPEG d'un instant, mise en cache dans le dossier de travail. */
    suspend fun thumbnail(media: MediaInfo, at: Duration, width: Int = 320): Path =
        exporter.thumbnail(media, at, width, cacheDir(media).resolve("thumb_${at.inWholeMilliseconds}_$width.jpg"))

    /**
     * L'image la plus lisible de [file] parmi celles des instants [at] (voir [Pictures.readability]), mise en cache. Un
     * instant illisible (après la fin) est passé ; null si aucun ne donne d'image.
     */
    suspend fun picture(file: Path, at: List<Duration>, width: Int = 480): Path? {
        if (at.isEmpty()) return null
        val dir = config.workDir.resolve("cache").resolve("${file.nameWithoutExtension}_${file.fileSize()}")
        val chosen = dir.resolve("image_${at.joinToString("_") { it.inWholeMilliseconds.toString() }}_$width.jpg")
        if (chosen.exists()) return chosen
        val best = at.distinct().mapNotNull { t ->
            val frame = try {
                exporter.thumbnail(file, t, width, dir.resolve("thumb_${t.inWholeMilliseconds}_$width.jpg"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.debug { "Pas d'image à $t dans $file : ${e.message}" }
                return@mapNotNull null
            }
            runCatching { javax.imageio.ImageIO.read(frame.toFile()) }.getOrNull()?.let { frame to Pictures.readability(it) }
        }.maxByOrNull { it.second }?.first ?: return null
        return best.copyTo(chosen, overwrite = true)
    }

    /** Image d'une série de kills : juste avant l'un d'eux. */
    suspend fun picture(moment: FoundMoment, width: Int = 480): Path? = picture(moment.source, Pictures.instants(moment.kills), width)

    /** Séries de kills de ces analyses, comme le montage les forme, dans l'ordre de la partie ; rien pour un profil sans kills. */
    fun moments(sessions: List<Pair<Path, Session>>): List<FoundMoment> = sessions.flatMap { (file, session) ->
        val profile = runCatching { profiles.byId(session.profileId) }.getOrNull()
        dev.highlights.montage.KillGrouping.groups(listOf(session), profile?.montage ?: dev.highlights.core.model.MontageSettings())
            .map { FoundMoment.of(file, profile?.displayName ?: session.profileId, session.profileId, session.media.recordedAt, it) }
            .sortedBy { it.kills.first() }
    }

    /** Vidéos déjà faites dans [dir] (le dossier de sortie). */
    fun videos(dir: Path = defaultOutputDir): List<MadeVideo> = VideoShelf.list(dir)

    /** Extrait basse résolution d'un segment (son du montage), mis en cache. */
    suspend fun clipPreview(session: Session, highlight: Highlight): Path {
        val profile = profiles.byId(session.profileId)
        val audio = profile.edit.audioIndices(AudioTracks.of(session.media.audio, profile.audio), highlight.range.start + highlight.range.length / 2).firstOrNull()
        val name = "clip_${highlight.range.start.inWholeMilliseconds}_${highlight.range.end.inWholeMilliseconds}.mp4"
        return exporter.clipPreview(session.media, highlight.range, audio, cacheDir(session.media).resolve(name))
    }

    private fun cacheDir(media: MediaInfo): Path =
        config.workDir.resolve("cache").resolve("${media.path.nameWithoutExtension}_${media.sizeBytes}")

    /** Analyse chaque musique de [dir] (ou la reprend du cache) : le prochain montage sur ce dossier n'aura plus qu'à choisir. */
    suspend fun loadMusicLibrary(dir: Path, progress: ProgressReporter): List<MusicAnalysis> = memory.musicLibrary.load(ffmpeg, dir, progress)

    /** [analyzeAll] puis un seul montage de toutes les captures. */
    suspend fun processAll(files: List<Path>, analyze: AnalyzeOptions, export: ExportOptions, progress: ProgressReporter): BatchOutcome {
        val analyses = analyzeAll(files, analyze.copy(outputDir = analyze.outputDir ?: export.outputDir), progress.child("", 0.6))
        val sessions = analyses.map { it.session }
        if (sessions.none { s -> s.highlights.any { it.enabled } }) return BatchOutcome(analyses, null)
        return BatchOutcome(analyses, exports.export(sessions, export, progress.child(tr("progress.export"), 0.4)))
    }

    suspend fun process(file: Path, analyze: AnalyzeOptions, export: ExportOptions, progress: ProgressReporter): ProcessOutcome {
        val analysis = analyze(file, analyze.copy(outputDir = analyze.outputDir ?: export.outputDir), progress.child("", 0.6))
        if (analysis.session.highlights.isEmpty()) return ProcessOutcome(analysis, null)
        val result = exports.export(analysis.session, export, progress.child(tr("progress.export"), 0.4))
        return ProcessOutcome(analysis, result)
    }

    // Le reste est fait par les classes nommées ci-dessous, où chaque fonction est documentée ; le pipeline reste la seule porte d'entrée.

    // ---------------------------------------------------------------- profils et réglages ([PipelineCore])

    val montageStyles get() = core.montageStyles

    fun montageStyle(id: String): MontageStyle =
        core.montageStyle(id)

    suspend fun probe(file: Path): MediaInfo =
        core.probe(file)

    fun introSettings(profileId: String? = null): IntroOutroSettings? =
        core.introSettings(profileId)

    fun reselect(session: Session, threshold: Double?, target: SelectionTarget?, requiredEvent: String? = null): Session =
        core.reselect(session, threshold, target, requiredEvent)

    fun reselectAll(sessions: List<Session>, threshold: Double?, target: SelectionTarget?, requiredEvent: String? = null): List<Session> =
        core.reselectAll(sessions, threshold, target, requiredEvent)

    // ---------------------------------------------------------------- musiques et goûts appris ([MontageMemory])

    val musicHistory get() = memory.musicHistory
    val tasteHistory get() = memory.tasteHistory
    val timingHistory get() = memory.timingHistory
    val layoutHistory get() = memory.layoutHistory

    fun recordLayout(planned: PlannedMontage, auto: Map<KillRef, Duration>, final: Map<KillRef, Duration>, now: Instant = Instant.now()) =
        memory.recordLayout(planned, auto, final, now)

    fun recordIntents(planned: PlannedMontage, auto: MusicIntents, final: MusicIntents, now: Instant = Instant.now()) =
        memory.recordIntents(planned, auto, final, now)

    val pinHistory get() = memory.pinHistory
    val cutHistory get() = memory.cutHistory
    val musicDropStore get() = memory.musicDropStore

    suspend fun setMusicDrop(music: Path, at: Duration?) =
        memory.setMusicDrop(music, at)

    fun forgetMusicDrop(key: String) =
        memory.forgetMusicDrop(key)

    val dropExamples get() = memory.dropExamples

    suspend fun musicDropTool(music: Path): MusicDropTool =
        memory.musicDropTool(music)

    /** Frappes de batterie de [music], pour y caler les kills posés à la main ; vide tant que le morceau n'est pas séparé. */
    suspend fun songHits(music: MusicAnalysis): List<DrumHit> = memory.songPinsOf(music)?.hits.orEmpty()

    val musicFeelStore get() = memory.musicFeelStore

    suspend fun rateMusic(music: Path, vote: FeelVote, hadFast: Boolean): FeelEntry? =
        memory.rateMusic(music, vote, hadFast)

    suspend fun setMusicFeel(music: Path, feel: MusicFeel): FeelEntry? =
        memory.setMusicFeel(music, feel)

    fun musicFeels(): MusicFeelState =
        memory.musicFeels()

    fun taste(history: TasteHistory = tasteHistory): TasteState =
        memory.taste(history)

    // ---------------------------------------------------------------- exports ([ExportJobs])

    suspend fun export(session: Session, options: ExportOptions, progress: ProgressReporter): ExportResult =
        exports.export(session, options, progress)

    suspend fun clip(session: Session, options: ClipOptions, progress: ProgressReporter): ExportResult =
        exports.clip(session, options, progress)

    suspend fun export(sessions: List<Session>, options: ExportOptions, progress: ProgressReporter): ExportResult =
        exports.export(sessions, options, progress)

    suspend fun eveningRecap(evening: Evening, options: RecapOptions, progress: ProgressReporter): ExportResult =
        exports.eveningRecap(evening, options, progress)

    suspend fun introPreview(settings: IntroOutroSettings, format: OutputFormat, intro: Boolean, output: Path, still: CardStill? = null): Path =
        exports.introPreview(settings, format, intro, output, still)

    suspend fun preview(
        file: Path, at: Duration, profileId: String?, formats: List<OutputFormat>?, outputDir: Path?,
        webcam: dev.highlights.core.model.WebcamChoice? = null, webcamOffset: Duration? = null,
    ): List<Path> =
        exports.preview(file, at, profileId, formats, outputDir, webcam, webcamOffset)

    // ---------------------------------------------------------------- réactions ([ReactionJobs])

    suspend fun listReactions(sessions: List<Session>, progress: ProgressReporter): ReactionsFound =
        reactions.listReactions(sessions, progress)

    suspend fun planReactionVideo(sessions: List<Session>, options: ReactionVideoOptions, progress: ProgressReporter): ReactionVideoPlan =
        reactions.planReactionVideo(sessions, options, progress)

    suspend fun reactionVideo(sessions: List<Session>, options: ReactionVideoOptions, progress: ProgressReporter): ExportResult =
        reactions.reactionVideo(sessions, options, progress)

    // ---------------------------------------------------------------- montage kills ([MontageJobs])

    val previewDir get() = montages.previewDir
    val previewProxies get() = montages.previewProxies

    suspend fun killMontage(sessions: List<Session>, music: Path, requested: MontageOptions, progress: ProgressReporter): ExportResult =
        montages.killMontage(sessions, music, requested, progress)

    suspend fun montagePreviews(
        sessions: List<Session>, music: Path, requested: MontageOptions, count: Int, progress: ProgressReporter,
        onReady: (VariantPreview, Int) -> Unit = { _, _ -> },
    ): MontagePreviews =
        montages.montagePreviews(sessions, music, requested, count, progress, onReady)

    fun latestVariantsFile(sessions: List<Session>, music: Path, outputDir: Path?): Path? =
        montages.latestVariantsFile(sessions, music, outputDir)

    suspend fun planKillMontage(sessions: List<Session>, music: Path, requested: MontageOptions, progress: ProgressReporter): PlannedMontage =
        montages.planKillMontage(sessions, music, requested, progress)

    companion object {
        /** Conteneurs acceptés : ceux des enregistreurs courants (Outplayed, OBS, ShadowPlay, Medal, Xbox Game Bar). */
        val SUPPORTED_EXTENSIONS = setOf("mp4", "mkv", "mov", "m4v", "avi", "flv", "ts", "mts", "m2ts", "webm", "wmv", "mpg", "mpeg")

        /** Dossier des aperçus de variantes, dans le dossier de sortie. */
        const val PREVIEW_DIR = "apercus"
    }
}
