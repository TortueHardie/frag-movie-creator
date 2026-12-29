package dev.highlights.pipeline

import dev.highlights.core.i18n.tr
import dev.highlights.core.i18n.Message
import dev.highlights.core.InputException
import dev.highlights.core.ffmpeg.Hwaccel
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.EditSettings
import dev.highlights.core.profile.GameProfile
import dev.highlights.editing.DefaultEditPlanner
import dev.highlights.editing.story.StoryPlanner
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.export.ExportRequest
import dev.highlights.export.ExportResult
import dev.highlights.export.Exporter
import dev.highlights.montage.MicLevels
import dev.highlights.montage.ReactionFinder
import dev.highlights.montage.Reactions
import dev.highlights.montage.SessionReactions
import dev.highlights.montage.ThumbnailStyle
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/** Filtre de mesure de la sonie. */
private const val LOUDNESS = "ebur128"

/**
 * Réactions à la voix : repérage, liste, vidéo de réactions.
 */
internal class ReactionJobs(
    private val core: PipelineCore,
    private val exporter: Exporter,
) {
    private val config = core.config
    private val ffmpeg = core.ffmpeg
    private val profiles get() = core.profiles
    private val thumbnails get() = core.thumbnails

    /**
     * Plan du montage kills de [killMontage], sans le rendre : la musique, les kills inspectés (repris du cache
     * d'inspection d'un plan à l'autre), le plan. Sert à la frise de l'application, qui le recalcule à chaque correction.
     */
    /**
     * Réactions au micro de chaque session ([ReactionFinder]), la session annotée de leurs ancres ([Reactions.annotate]).
     * Les causes sont les événements du jeu du profil : kills, morts (et « à terre »), aides. Une session sans piste micro
     * séparée n'en donne aucune ; aucune session avec micro : refus, plutôt qu'un montage de réactions inventées.
     */
    suspend fun findReactions(sessions: List<Session>, base: MontageSettings, profile: GameProfile, progress: ProgressReporter): List<SessionReactions> {
        val r = base.reactionMontage
        val causes = setOf(base.killEvent, "downed", "assist") + base.anchorEvents + base.killStyle.copy(deathEvent = base.killStyle.deathEvent.ifEmpty { "death" }).deathKinds
        val found = sessions.mapIndexedNotNull { i, session ->
            progress.update(i.toDouble() / sessions.size)
            if (!session.media.path.isRegularFile()) return@mapIndexedNotNull null
            val levels = MicLevels.measure(ffmpeg, session.media, profile.audio)
            if (levels == null) {
                log.info { "Pas de piste micro séparée dans ${session.media.path.fileName} : aucune réaction cherchée" }
                return@mapIndexedNotNull null
            }
            val reactions = ReactionFinder.find(levels, session.timeline, r, causes)
            reactions.forEach { log.info { "Réaction ${session.media.path.fileName} : ${Reactions.describe(it)}" } }
            SessionReactions(Reactions.annotate(session, reactions, r), reactions)
        }
        progress.complete()
        if (found.isEmpty()) throw InputException(Message("error.montage.noMicTrack"))
        return found
    }

    /**
     * Réactions au micro de chaque partie, avant tout plan : l'application les montre à cocher (étape 2 du montage des
     * réactions). Toutes, sans l'écart minimal (l'application l'applique à l'affichage avec [ReactionFinder.spaced], sans
     * relire le micro quand on coupe l'écart) ; [GameReactions.reactions] null : pas de piste micro séparée. Mêmes causes et
     * mêmes réglages que [findReactions], donc les mêmes instants que les ancres du plan ([MomentPick] les retrouve).
     */
    suspend fun listReactions(sessions: List<Session>, progress: ProgressReporter): ReactionsFound {
        if (sessions.isEmpty()) throw InputException(Message("error.montage.noSession"))
        val profile = profiles.byId(sessions.first().profileId)
        val base = profile.montage
        val r = base.reactionMontage
        val causes = setOf(base.killEvent, "downed", "assist") + base.anchorEvents + base.killStyle.copy(deathEvent = base.killStyle.deathEvent.ifEmpty { "death" }).deathKinds
        val games = sessions.mapIndexed { i, session ->
            progress.update(i.toDouble() / sessions.size)
            val levels = if (session.media.path.isRegularFile()) MicLevels.measure(ffmpeg, session.media, profile.audio) else null
            GameReactions(session.media.path, levels?.let { ReactionFinder.find(it, session.timeline, r.copy(spacing = Duration.ZERO), causes) })
        }
        progress.complete()
        return ReactionsFound(games, r.spacing, r.perClip)
    }

    /**
     * Vidéo des réactions ([ReactionVideo]) : best-of des réactions au micro ou partie entière sans ses temps morts,
     * sous-titrée, sans effet à l'écran, musique facultative. Rendue par l'export story ; fichier `…_reactions` ou
     * `…_reactions_full`. La voix du joueur lue au micro ([MicLevels.voice]) retient les jump cuts même sans détecteur
     * de voix dans le profil ; sans piste micro séparée, le best-of est refusé, la partie entière reste possible.
     */
    /**
     * Musique de la vidéo des réactions mise à son niveau ([ReactionVideo.musicVolumes]) : sonie intégrée du morceau et
     * de la voix du joueur (piste micro de la première partie, sinon le son complet), mesurées par `ebur128`. Mesure
     * impossible : volumes du profil, prudemment divisés par quatre.
     */
    private suspend fun leveledMusic(settings: EditSettings, music: Path, session: Session, profile: GameProfile): EditSettings {
        val tracks = dev.highlights.core.model.AudioTracks.of(session.media.audio, profile.audio)
        val voiceTrack = tracks.mapping(dev.highlights.core.model.AudioRole.MIC, LOUDNESS)
            ?: tracks.mixIndices().firstOrNull()?.let { dev.highlights.core.model.AudioTracks.mapping(it, LOUDNESS) }
        val musicLufs = integratedLufs(music, dev.highlights.core.model.AudioTracks.mapping(0, LOUDNESS))
        val voiceLufs = voiceTrack?.let { integratedLufs(session.media.path, it) }
        val bed = settings.story.music
        val (volume, under) = if (musicLufs != null && voiceLufs != null) ReactionVideo.musicVolumes(musicLufs, voiceLufs) else bed.volume / 4 to bed.underVoice / 4
        log.info { "Musique des réactions : morceau ${musicLufs ?: "?"} LUFS, voix ${voiceLufs ?: "?"} LUFS → volume ${"%.3f".format(volume)}, sous la voix ${"%.3f".format(under)}" }
        return settings.copy(story = settings.story.copy(music = bed.copy(volume = volume, underVoice = under)))
    }

    /** Sonie intégrée (LUFS) de [file], lu par [map] ([LOUDNESS] compris), lue dans le bilan d'`ebur128` ; null si illisible. */
    private suspend fun integratedLufs(file: Path, map: List<String>): Double? = runCatching {
        val result = ffmpeg.run(
            dev.highlights.core.ffmpeg.FfmpegCommand(
                listOf("-nostats", "-i", file.toString()) + map + listOf("-vn", "-f", "null", "-"),
                "sonie de ${file.fileName}",
            ),
        )
        result.stderrTail.mapNotNull { Regex("""^\s*I:\s*(-?[0-9.]+) LUFS""").find(it)?.groupValues?.get(1)?.toDouble() }.lastOrNull()
    }.onFailure { log.warn(it) { "Sonie illisible : $file" } }.getOrNull()

    /**
     * Miniature de chaque vidéo des réactions : la réaction la plus forte qui y passe, avec ce que le joueur y dit
     * ([ReactionVideo.thumbnailMoments]) ; sans phrase lue, la miniature habituelle. Un échec n'empêche pas l'export.
     */
    private suspend fun reactionThumbnails(result: ExportResult, reactions: List<Pair<Path, dev.highlights.montage.Reaction>>, style: dev.highlights.montage.ThumbnailStyle): List<Path> {
        val lines = runCatching {
            SessionStore.json.decodeFromString(dev.highlights.export.ExportReport.serializer(), java.nio.file.Files.readString(result.report)).captions?.lines
        }.getOrNull().orEmpty()
        val moments = ReactionVideo.thumbnailMoments(reactions, lines)
        if (moments.isEmpty()) return thumbnails.makeAll(result.videos.values, style)
        return result.videos.values.mapNotNull { video ->
            runCatching { thumbnails.makeFrom(video, moments, 0, style) }.onFailure { log.warn(it) { "Miniature impossible pour $video" } }.getOrNull()
        }
    }

    /**
     * Ce que rendra [reactionVideo], sans le rendre : durée, moments, plans (micro relu : quelques secondes par partie).
     * L'aperçu de l'application et `app reactions --plan` le montrent.
     */
    suspend fun planReactionVideo(sessions: List<Session>, options: ReactionVideoOptions, progress: ProgressReporter): ReactionVideoPlan {
        val (_, settings, moments) = prepareReactionVideo(sessions, options, progress)
        val plan = StoryPlanner.plan(DefaultEditPlanner.plan(moments, settings), moments)
        return ReactionVideoPlan(plan.outputDuration, moments.sumOf { it.highlights.size }, plan.shots.size, plan.removed)
    }

    private data class PreparedReactions(
        val profile: GameProfile,
        val settings: EditSettings,
        val moments: List<Session>,
        /** Réactions trouvées, par capture : la miniature prend la plus forte de celles montrées. */
        val reactions: List<Pair<Path, dev.highlights.montage.Reaction>> = emptyList(),
    )

    private suspend fun prepareReactionVideo(sessions: List<Session>, options: ReactionVideoOptions, progress: ProgressReporter): PreparedReactions {
        if (sessions.isEmpty()) throw InputException(Message("error.montage.noSession"))
        val profile = profiles.byId(sessions.first().profileId)
        val base = profile.montage
        val r = ReactionVideo.spacing(base.reactionMontage, options.spacing)
        val causes = setOf(base.killEvent, "downed", "assist") + base.anchorEvents + base.killStyle.copy(deathEvent = base.killStyle.deathEvent.ifEmpty { "death" }).deathKinds
        val platform = core.platform(options.platform)
        val edit = core.gradedEdit(profile)
        val settings = ReactionVideo.settings(
            edit.copy(
                formats = options.formats ?: edit.formats,
                intro = IntroOutroSupport.resolve(config, profile, options.intro, options.introSettings, options.introAnimation),
            ).let { platform?.applyTo(it) ?: it },
            options.cut, options.music,
        )
        val present = sessions.filter { it.media.path.isRegularFile() }
        if (present.isEmpty()) throw InputException(Message("error.recap.capturesMissing"))
        val listen = progress.child(tr("progress.reactions"), 0.05)
        val heard = present.mapIndexed { i, session ->
            listen.update(i.toDouble() / present.size)
            val levels = MicLevels.measure(ffmpeg, session.media, profile.audio)
            val voiced = ReactionVideo.withVoice(session, levels?.voice(r.silenceDb).orEmpty())
            val reactions = levels?.let { ReactionFinder.find(it, session.timeline, r, causes) }
            reactions?.forEach { log.info { "Réaction ${session.media.path.fileName} : ${Reactions.describe(it)}" } }
            SessionReactions(reactions?.let { ReactionVideo.annotate(voiced, it, r) } ?: voiced, reactions.orEmpty()) to (levels != null)
        }
        listen.complete()
        val reserved = IntroOutroSupport.reserved(settings.intro)
        val moments = when (options.cut) {
            ReactionCut.BEST_OF -> {
                if (heard.none { it.second }) throw InputException(Message("error.montage.noMicTrack"))
                val chosen = ReactionVideo.bestOf(heard.map { it.first }, options.pick, r)
                val max = listOfNotNull(options.maxDuration ?: r.bestOfMax.takeIf { options.pick == null }, platform?.maxDuration)
                    .minOrNull()?.let { it - reserved }
                if (max != null && chosen.isNotEmpty()) ReactionVideo.fit(chosen, settings, max) else chosen
            }
            ReactionCut.FULL -> heard.map { ReactionVideo.full(it.first.session, causes + r.event + base.killStyle.headshotEvent + base.killStyle.clutchEvent) }
        }
        ReactionVideo.requireMoments(moments)
        val leveled = options.music?.let { music -> leveledMusic(settings, music, present.first(), profile) } ?: settings
        log.info { "Vidéo des réactions (${options.cut}) : ${moments.sumOf { it.highlights.size }} moment(s), musique ${options.music?.fileName ?: "aucune"}" }
        return PreparedReactions(profile, leveled, moments, heard.flatMap { (s, _) -> s.reactions.map { s.session.media.path to it } })
    }

    suspend fun reactionVideo(sessions: List<Session>, options: ReactionVideoOptions, progress: ProgressReporter): ExportResult {
        val (profile, settings, moments, reactions) = prepareReactionVideo(sessions, options, progress)
        val reserved = IntroOutroSupport.reserved(settings.intro)
        val platform = core.platform(options.platform)
        val cams = Webcams(ffmpeg).setup(moments.map { it.media }, options.webcam, options.webcamOffset, settings, profile.audio)
        return core.withJobDir { workDir ->
            exporter.export(
                moments,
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
                    maxDuration = platform?.maxDuration?.let { it - reserved },
                    kind = if (options.cut == ReactionCut.FULL) "reactions_full" else "reactions",
                ),
                progress,
            )
        }.let { result -> result.copy(notices = result.notices + cams.notices) }
            .let { result -> options.thumbnail?.let { style -> result.copy(thumbnails = reactionThumbnails(result, reactions, style)) } ?: result }
    }
}
