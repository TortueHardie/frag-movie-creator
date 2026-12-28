package dev.highlights.pipeline

import dev.highlights.core.i18n.tr
import dev.highlights.core.i18n.Message
import dev.highlights.core.InputException
import dev.highlights.core.ffmpeg.Hwaccel
import dev.highlights.core.model.ClipOrder
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.core.serialization.toTimecode
import dev.highlights.editing.CardStill
import dev.highlights.export.OutputNamer
import dev.highlights.export.RecapCard
import dev.highlights.export.RecapPart
import dev.highlights.export.RecapRenderer
import dev.highlights.export.RecapSound
import dev.highlights.editing.story.StoryRenderBuilder
import dev.highlights.export.ExportRequest
import dev.highlights.export.ExportResult
import dev.highlights.export.Exporter
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/**
 * Exports de moments : highlights, clip d'un moment, récap de soirée, aperçus.
 */
internal class ExportJobs(
    private val core: PipelineCore,
    private val exporter: Exporter,
) {
    private val config = core.config
    private val ffmpeg = core.ffmpeg
    private val profiles get() = core.profiles
    private val thumbnails get() = core.thumbnails

    suspend fun export(session: Session, options: ExportOptions, progress: ProgressReporter): ExportResult =
        export(listOf(session), options, progress)

    /**
     * Clip « meilleur moment » : un seul moment de [session] (le meilleur, ou [ClipOptions.moment]) en vidéo 9:16 de
     * 15 à 30 s, montée en style story, sans musique imposée. Voir [MomentClips] et [dev.highlights.core.model.ClipSettings].
     */
    suspend fun clip(session: Session, options: ClipOptions, progress: ProgressReporter): ExportResult {
        val profile = profiles.byId(session.profileId)
        val platform = core.platform(options.platform)
        val settings = MomentClips.settings(core.gradedEdit(profile)).let { platform?.applyTo(it) ?: it }
            // Pas de musique de fond dans un clip : l'action d'origine, le son du jeu et la voix.
            .let { it.copy(story = it.story.copy(music = it.story.music.copy(file = null))) }
        val moment = MomentClips.pick(session, options.moment)
        val max = platform?.maxDuration?.let { minOf(it, settings.clip.maxDuration) } ?: settings.clip.maxDuration
        val clipped = MomentClips.window(session, moment, settings, max)
        log.info { "Clip du moment ${moment.id} : ${clipped.highlights.single().range}" }
        return core.withJobDir { workDir ->
            exporter.export(
                listOf(clipped),
                ExportRequest(
                    settings = settings,
                    outputDir = options.outputDir ?: config.outputDir,
                    workDir = workDir,
                    gameName = profile.id,
                    audioBitrate = config.app.encoder.audioBitrate,
                    hwaccel = Hwaccel.resolve(config.app.ffmpeg.hwaccelDecode),
                    audioLayout = profile.audio,
                    captionCache = config.workDir.resolve("cache").resolve("captions"),
                    platform = options.platform,
                    maxDuration = max,
                    kind = "clip_${moment.id}",
                ),
                progress,
            )
        }.let { result -> options.thumbnail?.let { result.copy(thumbnails = thumbnails.makeAll(result.videos.values, it)) } ?: result }
    }

    /** Un seul montage des segments cochés de toutes les [sessions]. Réglages du profil de la première. */
    suspend fun export(sessions: List<Session>, options: ExportOptions, progress: ProgressReporter): ExportResult {
        if (sessions.isEmpty()) throw InputException(Message("error.export.noSession"))
        val profile = profiles.byId(sessions.first().profileId)
        val edit = core.gradedEdit(profile)
        val platform = core.platform(options.platform)
        val settings: EditSettings = edit.copy(
            formats = options.formats ?: edit.formats,
            style = options.style ?: edit.style,
            order = options.order ?: if (sessions.any { s -> s.highlights.any { it.enabled && it.order != null } }) ClipOrder.MANUAL else edit.order,
            story = options.music?.let { edit.story.copy(music = edit.story.music.copy(file = it.toAbsolutePath().toString())) } ?: edit.story,
            intro = IntroOutroSupport.resolve(config, profile, options.intro, options.introSettings, options.introAnimation),
        ).let { platform?.applyTo(it) ?: it }
        val cams = Webcams(ffmpeg).setup(sessions.map { it.media }, options.webcam, options.webcamOffset, settings, profile.audio)
        return core.withJobDir { workDir ->
            exporter.export(
                sessions,
                ExportRequest(
                    settings = cams.edit,
                    webcams = cams.feeds,
                    outputDir = options.outputDir ?: config.outputDir,
                    workDir = workDir,
                    gameName = profile.id,
                    audioBitrate = config.app.encoder.audioBitrate,
                    hwaccel = Hwaccel.resolve(config.app.ffmpeg.hwaccelDecode),
                    audioLayout = profile.audio,
                    captionCache = config.workDir.resolve("cache").resolve("captions"),
                    platform = options.platform,
                    maxDuration = platform?.maxDuration?.let { it - IntroOutroSupport.reserved(settings.intro) },
                ),
                progress,
            )
        }.let { result -> result.copy(notices = result.notices + cams.notices) }.let { result -> options.thumbnail?.let { result.copy(thumbnails = thumbnails.makeAll(result.videos.values, it)) } ?: result }
    }

    /**
     * Récap d'une soirée, partie par partie : pour chaque partie (dans l'ordre joué), un intercalaire « Partie 3 – 14
     * kills » puis ses meilleurs moments, rendus par l'export habituel ; un écran de fin avec le bilan. Les moments de
     * chaque partie sont recalculés avec une cible de durée partagée sur la soirée ([reselectAll] : réglages du profil,
     * moments retouchés à la main gardés) ; une partie avec des kills garde au moins son meilleur moment. Une partie sans
     * moment n'a pas d'intercalaire mais garde son numéro. Des clips sauvegardés à la suite forment une séance
     * ([PlaySession]) : un intercalaire « 12 clips – 18 kills », puis les moments de tous ces clips.
     */
    suspend fun eveningRecap(evening: Evening, options: RecapOptions, progress: ProgressReporter): ExportResult {
        val loaded = evening.sessionFiles.mapIndexed { i, f -> i to SessionStore.load(f) }.filter { (_, s) -> s.media.path.isRegularFile() }
        if (loaded.isEmpty()) throw InputException(Message("error.recap.capturesMissing"))
        // Cible partagée : la soirée garde la durée du profil. Une partie avec des kills qui n'y a rien gardé (une partie
        // à 46 kills prenait toute la minute, celle à 15 n'avait plus d'intercalaire) garde au moins son meilleur moment.
        val selected = core.reselectAll(loaded.map { it.second }, null, null).mapIndexed { k, s ->
            val kills = evening.games.getOrNull(loaded[k].first)?.kills ?: 0
            if (kills > 0 && s.highlights.none { it.enabled }) core.reselect(s, null, dev.highlights.core.model.SelectionTarget(topN = 1)) else s
        }
        // Un clip sauvegardé juste après un autre repasse les mêmes secondes : ses moments déjà montrés sont retirés.
        val shown = loaded.map { it.first }.zip(ClipRepeats.withoutRepeatedMoments(selected)).toMap()
        // Séances ([Evening.parts]) : chaque partie seule, des clips sauvegardés à la suite ensemble sous un même carton.
        // Le numéro suit l'ordre de la soirée ; une séance sans moment n'a pas de carton mais garde son numéro.
        val games = evening.parts.mapIndexedNotNull { n, part ->
            val sessions = part.games.mapNotNull { g -> shown[evening.games.indexOf(g)] }.filter { s -> s.highlights.any { it.enabled } }
            if (sessions.isEmpty()) null else RecapPiece(n + 1, part, sessions)
        }
        if (games.isEmpty()) throw InputException(Message("error.recap.noMoments"))
        val profile = profiles.byId(games.first().sessions.first().profileId)
        val platform = core.platform(options.platform)
        val edit = core.gradedEdit(profile).let { platform?.applyTo(it) ?: it }
        val formats = platform?.let { listOf(it.format) } ?: options.formats ?: edit.formats
        val outputDir = options.outputDir ?: config.outputDir
        return core.withJobDir { workDir ->
            // Les moments de chaque partie, rendus comme un export ordinaire (mêmes transitions, même style).
            val exports = games.mapIndexed { k, piece ->
                export(piece.sessions, ExportOptions(formats, workDir.resolve("part$k"), options.style, platform = options.platform), progress.child(piece.sessions.first().media.path.fileName.toString(), 0.7 / games.size))
            }
            // Le meilleur moment d'une séance : sa capture et son pic (fond du carton).
            fun best(sessions: List<Session>) = sessions.flatMap { s -> s.highlights.filter { it.enabled }.map { s to it } }.maxBy { it.second.score }
            // Bruitages des cartons : ceux du style story (désactivés là, silence ici aussi).
            val sfx = edit.story.sfx.takeIf { it.enabled }
            val parts = { format: OutputFormat ->
                games.mapIndexed { k, piece ->
                    val title = if (piece.part.clips) RecapText.clipsTitle(piece.part.kills) else RecapText.gameTitle(piece.number, piece.part.kills)
                    val subtitle = if (piece.part.clips) RecapText.clipsSubtitle(piece.part) else RecapText.gameSubtitle(piece.part.games.first())
                    // Un impact court à l'apparition du titre, comme ceux du style story, à leur volume ; un son différent
                    // à chaque partie (variantes à tour de rôle).
                    val sound = sfx?.let { RecapSound(StoryRenderBuilder.IMPACTS[k % StoryRenderBuilder.IMPACTS.size], it.impactVolume * RecapRenderer.IMPACT_GAIN, RecapRenderer.SOUND_AT) }
                    val (still, moment) = best(piece.sessions)
                    RecapPart(RecapCard(title, subtitle, still.media.path, moment.peak, RecapRenderer.CARD, sound), exports[k].videos.getValue(format))
                }
            }
            val (last, lastMoment) = best(games.flatMap { it.sessions })
            // Le bilan s'ouvre sur un souffle, plus doux qu'un impact : la soirée se referme.
            val endSound = sfx?.let { RecapSound(StoryRenderBuilder.WHOOSHES.first(), it.whooshVolume * RecapRenderer.WHOOSH_GAIN) }
            val end = RecapCard(RecapText.endTitle(evening), RecapText.endSubtitle(evening), last.media.path, lastMoment.peak, RecapRenderer.END_CARD, endSound)
            val names = OutputNamer.reserve(outputDir, profile.id, evening.date, formats, kind = "recap")
            val renderer = RecapRenderer(ffmpeg, exporter.encoders)
            var timeline = dev.highlights.export.RecapTimeline(kotlin.time.Duration.ZERO, emptyList())
            formats.forEach { format ->
                timeline = renderer.render(
                    parts(format), end, names.videos.getValue(format), workDir, edit.story.captions.font, edit.safeArea, edit.maxBitrate,
                    config.app.encoder.audioBitrate, progress.child(tr("progress.render"), 0.3 / formats.size),
                )
            }
            val report = RecapReport(evening.date.toString(), profile.id, evening.kills, games.map { piece ->
                RecapReport.Game(piece.number, piece.sessions.first().media.path.toString(), piece.part.kills, piece.sessions.sumOf { s -> s.highlights.count { it.enabled } }, piece.part.games.size.takeIf { piece.part.clips })
            }, names.videos.values.map { it.toString() }, timeline.cards.map { it.inWholeMilliseconds / 1000.0 })
            java.nio.file.Files.writeString(names.report, SessionStore.json.encodeToString(RecapReport.serializer(), report))
            ExportResult(names.videos, names.report, timeline.duration, exporter.encoders.select().name)
        }
    }

    /**
     * Aperçu PNG d'une carte d'ouverture ([intro]) ou de fin, avec les réglages [settings] (chemins relatifs résolus
     * comme dans un export) ; fond flouté pris sur [still] s'il y en a un.
     */
    suspend fun introPreview(settings: IntroOutroSettings, format: OutputFormat, intro: Boolean, output: Path, still: CardStill? = null): Path {
        val resolved = IntroOutroSupport.resolve(config, null, true, settings) ?: throw InputException(Message("error.intro.empty"))
        return core.withJobDir { workDir -> IntroOutroSupport.preview(ffmpeg, resolved, format, intro, output, workDir, still) }
    }

    /** Aperçu PNG des formats de sortie à un instant donné, sans analyse. */
    suspend fun preview(
        file: Path, at: Duration, profileId: String?, formats: List<OutputFormat>?, outputDir: Path?,
        webcam: dev.highlights.core.model.WebcamChoice? = null, webcamOffset: Duration? = null,
    ): List<Path> {
        core.validateInput(file)
        val media = ffmpeg.probe(file)
        if (media.video == null) throw InputException(Message("error.input.noVideo", "file" to file))
        if (at < Duration.ZERO || at >= media.duration) {
            throw InputException(Message("error.preview.outOfRange", "at" to at.toTimecode(), "duration" to media.duration.toTimecode()))
        }
        val profile = profiles.resolve(file, profileId)
        val edit = core.gradedEdit(profile)
        val cams = Webcams(ffmpeg).setup(listOf(media), webcam, webcamOffset, formats?.let { edit.copy(formats = it) } ?: edit, profile.audio)
        return core.withJobDir { workDir ->
            exporter.preview(media, at, cams.edit, (outputDir ?: config.outputDir).resolve("previews"), workDir, cams.feeds[media.path])
        }
    }
}
