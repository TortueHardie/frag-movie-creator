package dev.highlights.export

import dev.highlights.core.i18n.tr
import dev.highlights.core.i18n.Message
import dev.highlights.core.HighlightsException
import dev.highlights.core.InputException
import dev.highlights.core.ffmpeg.EncoderSelector
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegException
import dev.highlights.core.ffmpeg.FfmpegProgressParser
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.CaptionSettings
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.TimeRange
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.serialization.Durations
import dev.highlights.core.serialization.toShortText
import dev.highlights.core.serialization.toTimecode
import dev.highlights.core.session.Session
import dev.highlights.editing.EditPlan
import dev.highlights.editing.EditPlanner
import dev.highlights.editing.RenderCommand
import dev.highlights.editing.RenderCommandBuilder
import dev.highlights.editing.WebcamLayout
import dev.highlights.editing.RenderRequest
import dev.highlights.editing.SourceCutter
import dev.highlights.editing.story.Caption
import dev.highlights.editing.story.Captions
import dev.highlights.editing.story.ShotRole
import dev.highlights.editing.story.Speaker
import dev.highlights.editing.story.SfxBank
import dev.highlights.editing.story.StoryPlan
import dev.highlights.editing.story.StoryPlanner
import dev.highlights.editing.story.StoryRenderBuilder
import dev.highlights.editing.story.StoryRenderRequest
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.writeText
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

data class ExportRequest(
    val settings: EditSettings,
    val outputDir: Path,
    /** Dossier temporaire du job (scripts de filtres). */
    val workDir: Path,
    val gameName: String,
    val audioBitrate: String = "192k",
    val hwaccel: String? = null,
    /** Indices de pistes imposés par le profil ; vide = rôles déduits de la capture. */
    val audioLayout: AudioLayout = AudioLayout(),
    /** Cache des transcriptions (sous-titres) ; null = pas de cache. */
    val captionCache: Path? = null,
    /** Plateforme visée (identifiant, dans le nom des fichiers) et sa durée maximale, vérifiée avant le rendu. */
    val platform: String? = null,
    val maxDuration: Duration? = null,
    /** Genre de vidéo, dans le nom des fichiers : highlights, clip. */
    val kind: String = "highlights",
    /** Webcam de chaque capture (clé : chemin de la capture) ; vide : pas d'incrustation. */
    val webcams: Map<Path, dev.highlights.core.model.WebcamFeed> = emptyMap(),
)

data class ExportResult(
    val videos: Map<OutputFormat, Path>,
    val report: Path,
    val duration: Duration,
    val encoder: String,
    /** Musique du montage kills (choisie dans une bibliothèque, ou imposée) ; null pour les highlights. */
    val music: Path? = null,
    /** Avertissements à montrer à la fin du travail (montage presque vide…), traduits à l'affichage. */
    val notices: List<dev.highlights.core.i18n.Message> = emptyList(),
    /** Miniatures écrites à côté des vidéos (une par vidéo), si elles ont été demandées. */
    val thumbnails: List<Path> = emptyList(),
    /** Montage kills : nombre de plans au rythme rapide (null pour les highlights), pour demander le ressenti de la musique. */
    val fastShots: Int? = null,
    /** Montage kills : ressenti appliqué à la musique (dit, appris ou AUTO). */
    val musicFeel: dev.highlights.core.model.MusicFeel? = null,
)

class Exporter(
    private val ffmpeg: FfmpegService,
    val encoders: EncoderSelector,
    private val planner: EditPlanner,
) {
    private val transcriber = CaptionTranscriber(ffmpeg)

    suspend fun export(session: Session, request: ExportRequest, progress: ProgressReporter): ExportResult =
        export(listOf(session), request, progress)

    /** Un seul montage pour toutes les [sessions] (une par capture). */
    suspend fun export(sessions: List<Session>, request: ExportRequest, progress: ProgressReporter): ExportResult {
        val settings = request.settings
        if (settings.formats.isEmpty()) throw HighlightsException(Message("error.export.noFormat"))
        if (sessions.isEmpty()) throw HighlightsException(Message("error.export.noSession"))
        val plan = planner.plan(sessions, settings)
        // Montage « story » : les moments retenus sont redécoupés en plans (jump cuts, accroche, effets).
        val captionModel = settings.story.captions.takeIf { settings.style == EditStyle.STORY && it.enabled }?.model
            ?.let { Path.of(it) }?.takeIf { it.exists() }
        if (settings.style == EditStyle.STORY && settings.story.captions.enabled && settings.story.captions.model != null && captionModel == null) {
            log.warn { "Modèle de transcription introuvable (${settings.story.captions.model}) : montage sans sous-titres" }
        }
        val captionWeight = if (captionModel != null) CAPTION_WEIGHT else 0.0
        // Répliques candidates au sous-titre et celles gardées, pour le rapport (montage story mot à mot).
        var captionReport: ReportCaptions? = null
        val story: StoryPlan? = if (settings.style == EditStyle.STORY) {
            val shots = StoryPlanner.plan(plan, sessions)
            if (captionModel == null) {
                shots
            } else {
                val (captions, report) = transcribe(plan, shots, sessions, captionModel, request, progress.child(tr("progress.captions"), captionWeight))
                captionReport = report
                StoryPlanner.withCaptions(shots, captions)
            }
        } else {
            null
        }
        story?.let { log.info { "Montage story : ${plan.clips.size} moments, ${it.shots.size} plans, ${it.removed.inWholeMilliseconds / 1000.0} s de temps morts retirés" } }
        val duration = story?.outputDuration ?: plan.outputDuration
        // Trop long pour la plateforme : on le dit avant le rendu, plutôt que de livrer une vidéo qu'elle refusera.
        request.maxDuration?.let { max ->
            if (duration > max) {
                // Sans plateforme, la limite vient du réglage du clip (edit.clip.maxDuration) : jamais un nom vide.
                val platform = request.platform
                throw InputException(
                    if (platform != null) Message("error.export.platformTooLong", "duration" to duration, "platform" to platform, "max" to max)
                    else Message("error.export.clipTooLong", "duration" to duration, "max" to max),
                )
            }
        }
        val encoder = encoders.select().withMaxBitrate(settings.maxBitrate)

        request.outputDir.createDirectories()
        request.workDir.createDirectories()
        val kind = request.platform?.let { "${request.kind}_${OutputNamer.slug(it)}" } ?: request.kind
        val paths = OutputNamer.reserve(request.outputDir, request.gameName, recordingDate(sessions), settings.formats, kind)
        val sources = plan.clips.map { it.media.path }.toSet()
        paths.all.forEach { ensureNotSource(it, sources) }

        // Découpe des extraits avant le rendu : une seule fois pour tous les formats. Voir SourceCuts.
        val cuts = SourceCutter.prepare(
            ffmpeg,
            story?.let(StoryRenderBuilder::sourceCuts) ?: RenderCommandBuilder.sourceCuts(plan),
            request.workDir.resolve("cuts"),
            progress.child(tr("progress.cuts"), CUT_WEIGHT),
        )

        val filterScriptOption = ffmpeg.filterScriptOption()
        val sfx = settings.story.sfx
        val sfxBank = SfxBank(SfxBank.list(sfx.whooshDir?.let { Path.of(it) }), SfxBank.list(sfx.impactDir?.let { Path.of(it) }))
        val done = mutableListOf<Path>()
        for (format in settings.formats) {
            val target = paths.videos.getValue(format)
            val temp = OutputNamer.tempFor(target)
            ensureNotSource(temp, sources)
            val step = progress.child(tr("format.${format.name.lowercase()}.short"), (1.0 - CUT_WEIGHT - captionWeight) / settings.formats.size)

            val filterScript = request.workDir.resolve("filters_${format.name.lowercase()}.txt")
            val render = if (story != null) {
                StoryRenderBuilder.build(
                    StoryRenderRequest(
                        plan = story.copy(settings = WebcamLayout.settingsFor(story.settings, format)),
                        webcams = request.webcams,
                        format = format,
                        encoder = encoder,
                        output = temp,
                        filterScript = filterScript,
                        audioBitrate = request.audioBitrate,
                        hwaccel = request.hwaccel,
                        cuts = cuts,
                        audioLayout = request.audioLayout,
                        filterScriptOption = filterScriptOption,
                        sfxBank = sfxBank,
                    ),
                )
            } else {
                RenderCommandBuilder.build(
                    RenderRequest(
                        plan = plan.copy(settings = WebcamLayout.settingsFor(plan.settings, format)),
                        webcams = request.webcams,
                        format = format,
                        encoder = encoder,
                        output = temp,
                        filterScript = filterScript,
                        audioBitrate = request.audioBitrate,
                        hwaccel = request.hwaccel,
                        cuts = cuts,
                        audioLayout = request.audioLayout,
                        filterScriptOption = filterScriptOption,
                    ),
                )
            }
            filterScript.writeText(render.filterGraph)
            log.info { "Rendu ${format.label} → $target (${plan.clips.size} clips, ${render.expectedDuration})" }

            try {
                runWithSoftwareFallback(render, request) { line ->
                    FfmpegProgressParser.parseOutTime(line)?.let { t -> step.update(t / render.expectedDuration, tr("format.${format.name.lowercase()}.short")) }
                }
                temp.moveTo(target)
                done.add(target) // pas de += : Path est lui-même un Iterable<Path>
            } catch (e: Throwable) {
                temp.deleteIfExists()
                throw e
            }
            step.complete()
        }

        val multiple = sessions.size > 1
        val report = ExportReport(
            generatedAt = Instant.now().toString(),
            source = sessions.first().media.path.toString(),
            sources = if (multiple) sessions.map { it.media.path.toString() } else emptyList(),
            profile = sessions.first().profileId,
            encoder = encoder.name,
            outputs = paths.videos.map { (f, p) -> ReportOutput(f.label, p.toString()) },
            totalDurationSeconds = duration.inWholeMilliseconds / 1000.0,
            highlights = plan.clips.mapIndexed { i, c -> ReportHighlight.of(c.highlight, i + 1, multiple) },
            skippedHighlights = sessions.flatMap { s -> s.highlights.filterNot { it.enabled } }.map { ReportHighlight.of(it, null, multiple) },
            captions = captionReport,
        )
        paths.report.writeText(reportJson.encodeToString(ExportReport.serializer(), report))
        log.info { "Export terminé : ${done.joinToString()} + ${paths.report}" }
        return ExportResult(paths.videos, paths.report, duration, encoder.name)
    }

    /** Sous-titres de la voix de chaque moment monté, par capture (instants dans la source). */
    private suspend fun transcribe(
        plan: EditPlan,
        story: StoryPlan,
        sessions: List<Session>,
        model: Path,
        request: ExportRequest,
        progress: ProgressReporter,
    ): Pair<Map<Path, List<Caption>>, ReportCaptions?> {
        val all = transcribeAll(plan, sessions, model, request, progress.child(tr("progress.captions"), 0.85))
        val settings = plan.settings.story.captions
        if (!settings.wordByWord) return (all to null).also { progress.complete() }
        val medias = plan.clips.associate { it.media.path to it.media }
        val voiced = FriendVoices(ffmpeg).assign(all, medias, request.audioLayout, settings.speakers).captions
        if (settings.pick.all) {
            progress.complete()
            // Toutes gardées ; le rapport les liste avec leur instant dans la capture (texte de la miniature des réactions).
            val lines = voiced.flatMap { (path, list) ->
                list.mapNotNull { c ->
                    onScreen(story, path, c.range.start)?.let { at ->
                        ReportCaption(
                            at.inWholeMilliseconds / 1000.0, if (c.speaker == Speaker.PLAYER) "ME" else c.voice?.let { "FRIEND ${it + 1}" } ?: "FRIEND",
                            c.text, true, null, path.toString(), c.range.start.inWholeMilliseconds / 1000.0,
                        )
                    }
                }
            }.sortedBy { it.atSeconds }
            val friends = voiced.values.flatten().mapNotNull { it.voice }.distinct().size
            return voiced.mapValues { (_, list) ->
                Captions.stack(list.filter { it.speaker == Speaker.PLAYER }, list.filter { it.speaker == Speaker.FRIEND }.map { it.copy(raised = false) })
            } to ReportCaptions("all", 0.0, friends, lines.size, lines)
        }
        val picked = pickLines(voiced, story, sessions, settings, request)
        progress.complete()
        return picked
    }

    /** Instant à l'écran d'un instant [at] de la capture [path] : le premier plan qui le montre, hors accroche (qui redit un moment plus loin). */
    private fun onScreen(story: StoryPlan, path: Path, at: Duration): Duration? {
        val offsets = story.offsets()
        val order = story.shots.indices.sortedBy { if (story.shots[it].role == ShotRole.COLD_OPEN) 1 else 0 }
        return order.firstNotNullOfOrNull { i ->
            val shot = story.shots[i]
            if (shot.media.path == path && at >= shot.range.start && at < shot.range.end) offsets[i] + shot.toOutput(at - shot.range.start) else null
        }
    }

    /**
     * Ne garde que les répliques qui valent un sous-titre ([CaptionPicker]) : le modèle voit les phrases visibles dans
     * le montage, à l'instant où elles passent à l'écran, avec les kills et les morts montrés au même endroit.
     */
    private suspend fun pickLines(
        captions: Map<Path, List<Caption>>, story: StoryPlan, sessions: List<Session>, settings: CaptionSettings, request: ExportRequest,
    ): Pair<Map<Path, List<Caption>>, ReportCaptions> {
        fun onScreen(path: Path, at: Duration): Duration? = onScreen(story, path, at)
        val candidates = captions.flatMap { (path, list) -> list.mapNotNull { c -> onScreen(path, c.range.start)?.let { Triple(path, c, it) } } }
            .sortedBy { it.third }
        val lines = candidates.mapIndexed { i, (_, c, at) ->
            val who = if (c.speaker == Speaker.PLAYER) "ME" else c.voice?.let { "FRIEND ${it + 1}" } ?: "FRIEND"
            PickLine(i + 1, at, who, c.text, c.loud)
        }
        val events = sessions.flatMap { s -> s.timeline.events.mapNotNull { e -> onScreen(s.media.path, e.at)?.let { PickEvent(it, e.kind) } } }
        val max = CaptionPicker.maxLines(story.outputDuration, settings.pick.every)
        val result = CaptionPicker().pick(lines, events, max, settings.pick, settings.emphasis, request.workDir.resolve("captions"), request.captionCache)
        val kept = result.kept.toSet()
        val friends = candidates.mapNotNull { it.second.voice }.distinct().size
        val report = ReportCaptions(
            source = result.source,
            seconds = result.seconds,
            friends = friends,
            max = max,
            lines = lines.map { l -> ReportCaption(l.at.inWholeMilliseconds / 1000.0, l.who, l.text, l.id in kept, result.reasons[l.id]) },
        )
        log.info { "Répliques sous-titrées (${result.source}, ${"%.1f".format(result.seconds)} s) : ${kept.size} sur ${lines.size}, au plus $max ; $friends ami(s) reconnus à la voix" }
        lines.filter { it.id in kept }.forEach { l -> log.info { "  ${l.at.toTimecode()} ${l.who} : ${l.text} (${result.reasons[l.id].orEmpty()})" } }
        val keep = candidates.filterIndexed { i, _ -> lines[i].id in kept }.map { it.second }.toSet()
        // Relevé seulement au-dessus d'une phrase du joueur gardée elle aussi.
        return captions.mapValues { (_, list) ->
            val kept = list.filter { it in keep }
            Captions.stack(kept.filter { it.speaker == Speaker.PLAYER }, kept.filter { it.speaker == Speaker.FRIEND }.map { it.copy(raised = false) })
        } to report
    }

    /** Transcription brute de chaque passage monté, par capture (instants dans la source). */
    private suspend fun transcribeAll(
        plan: EditPlan,
        sessions: List<Session>,
        model: Path,
        request: ExportRequest,
        progress: ProgressReporter,
    ): Map<Path, List<Caption>> {
        val timelines = sessions.associate { it.media.path to it.timeline }
        val settings = plan.settings.story.captions
        val result = mutableMapOf<Path, MutableList<Caption>>()
        val passages = passages(plan, settings.context)
        passages.forEachIndexed { i, (media, range) ->
            val label = tr("progress.moment", "done" to i + 1, "total" to passages.size)
            progress.update(i.toDouble() / passages.size, label)
            val within = TranscriptionProgress { f -> progress.update((i + f) / passages.size, label) }
            result.getOrPut(media.path) { mutableListOf() } += kotlinx.coroutines.withContext(within) {
                transcriber.transcribe(
                    media, range, timelines[media.path], settings, model, request.audioLayout,
                    request.workDir.resolve("captions"), request.captionCache,
                )
            }
        }
        progress.complete()
        log.info { "Sous-titres : ${result.values.sumOf { it.size }} sur ${plan.clips.size} moments (${passages.size} passages transcrits)" }
        // Sur le son complet, un texte redit d'un moment à l'autre est une réplique du jeu, pas le joueur.
        val medias = plan.clips.associate { it.media.path to it.media }
        return result.mapValues { (path, list) ->
            val sorted = list.sortedBy { it.range.start }
            if (transcriber.withoutMic(medias.getValue(path), settings, request.audioLayout)) Captions.withoutRecurring(sorted) else sorted
        }
    }

    /**
     * Lance le rendu, et le rejoue en décodage logiciel s'il a échoué avec le décodage matériel : sur une machine
     * où celui-ci n'aboutit pas (pilote, codec exotique), l'export marche quand même.
     */
    private suspend fun runWithSoftwareFallback(render: RenderCommand, request: ExportRequest, onLine: (String) -> Unit) {
        try {
            ffmpeg.run(render.command, StdoutHandler.Lines(onLine))
        } catch (e: FfmpegException) {
            val args = render.command.args
            if (request.hwaccel == null || "-hwaccel" !in args) throw e
            log.warn { "Rendu en échec avec -hwaccel ${request.hwaccel} (${e.message}), nouvel essai en décodage logiciel" }
            ffmpeg.run(render.command.copy(args = withoutHwaccel(args)), StdoutHandler.Lines(onLine))
        }
    }

    /** Retire les options « -hwaccel <valeur> » d'une commande. */
    private fun withoutHwaccel(args: List<String>): List<String> =
        args.filterIndexed { i, arg -> arg != "-hwaccel" && (i == 0 || args[i - 1] != "-hwaccel") }

    /** Images PNG de chaque format à l'instant [at], pour régler recadrage et HUD. */
    suspend fun preview(
        media: MediaInfo,
        at: Duration,
        settings: EditSettings,
        outputDir: Path,
        workDir: Path,
        /** Webcam de la capture : l'aperçu montre alors la disposition (bandeau du 9:16, coin du 16:9). */
        webcam: dev.highlights.core.model.WebcamFeed? = null,
    ): List<Path> {
        outputDir.createDirectories()
        workDir.createDirectories()
        val stamp = at.toTimecode().replace(":", "-").replace(".", "-")
        return settings.formats.map { format ->
            val output = outputDir.resolve("${media.path.nameWithoutExtension}_${stamp}${format.fileSuffix.ifEmpty { "_source" }}.png")
            ensureNotSource(output, setOf(media.path))
            val script = workDir.resolve("preview_${format.name.lowercase()}.txt")
            val render = RenderCommandBuilder.buildPreview(media, at, format, settings, script, output, ffmpeg.filterScriptOption(), webcam)
            script.writeText(render.filterGraph)
            ffmpeg.run(render.command)
            output
        }
    }

    /** Petite image JPEG à l'instant [at] (vignette de segment). Réutilisée si déjà générée. */
    suspend fun thumbnail(media: MediaInfo, at: Duration, width: Int, output: Path): Path = thumbnail(media.path, at, width, output)

    suspend fun thumbnail(file: Path, at: Duration, width: Int, output: Path): Path {
        if (output.exists()) return output
        ensureNotSource(output, setOf(file))
        output.parent?.createDirectories()
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-ss", Durations.ffmpegSeconds(at), "-i", file.toString(),
                    "-frames:v", "1", "-vf", "scale=$width:-2", "-q:v", "4", "-update", "1", "-y", output.toString(),
                ),
                "vignette ${at.toTimecode()}",
            ),
        )
        return output
    }

    /**
     * Extrait basse résolution d'un segment, avec le son du montage, pour le revoir dans le lecteur du système.
     * Réutilisé si déjà généré.
     */
    suspend fun clipPreview(media: MediaInfo, range: TimeRange, audioStream: Int?, output: Path): Path {
        if (output.exists()) return output
        ensureNotSource(output, setOf(media.path))
        output.parent?.createDirectories()
        val encoder = encoders.select()
        val temp = OutputNamer.tempFor(output)
        val audio = audioStream?.takeIf { s -> media.audio.any { it.audioIndex == s } }
            ?: AudioTracks.of(media.audio).mixIndices().firstOrNull()
        try {
            ffmpeg.run(
                FfmpegCommand(
                    listOf(
                        "-ss", Durations.ffmpegSeconds(range.start), "-t", Durations.ffmpegSeconds(range.length),
                        "-i", media.path.toString(),
                        "-map", "0:v:0",
                    ) + (audio?.let { listOf("-map", "0:a:$it", "-c:a", "aac", "-b:a", "128k") } ?: emptyList()) +
                        listOf("-vf", "scale=-2:720") + encoder.videoArgs + listOf("-movflags", "+faststart", "-y", temp.toString()),
                    "aperçu du segment ${range}",
                ),
            )
            temp.moveTo(output, overwrite = true)
        } catch (e: Throwable) {
            temp.deleteIfExists()
            throw e
        }
        return output
    }

    /** Date de la première partie enregistrée : c'est elle qui nomme le montage. */
    private fun recordingDate(sessions: List<Session>): LocalDate {
        val instant = sessions.mapNotNull { it.media.recordedAt }.minOrNull() ?: sessions.minOf { it.createdAt }
        return instant.atZone(ZoneId.systemDefault()).toLocalDate()
    }

    /** Garde-fou : on n'écrit jamais par-dessus une source. */
    private fun ensureNotSource(path: Path, sources: Set<Path>) {
        val normalized = path.toAbsolutePath().normalize().toString()
        if (sources.any { it.toAbsolutePath().normalize().toString().equals(normalized, ignoreCase = true) }) {
            throw HighlightsException(Message("error.export.wouldOverwriteSource", "file" to path))
        }
    }

    internal companion object {
        /**
         * Passages transcrits : les moments d'une même capture dont les contextes ([context] de chaque côté) se touchent
         * sont lus d'un bloc. Whisper devine mieux les mots avec plus de contexte (mesuré : ±2 s autour de chaque moment
         * donnait le texte le moins juste, la capture entière le plus juste), et deux moments proches transcrits chacun de
         * leur côté doublaient les phrases dites entre eux.
         */
        internal fun passages(plan: EditPlan, context: kotlin.time.Duration): List<Pair<MediaInfo, TimeRange>> =
            plan.clips.groupBy { it.media.path }.values.flatMap { clips ->
                val media = clips.first().media
                val merged = mutableListOf<TimeRange>()
                for (r in clips.map { it.range }.sortedBy { it.start }) {
                    val last = merged.lastOrNull()
                    if (last != null && r.start - last.end < context * 2) merged[merged.size - 1] = TimeRange(last.start, maxOf(last.end, r.end))
                    else merged += r
                }
                merged.map { media to it }
            }

        /** Part de la progression rendue par la pré-découpe : rapide (copie de flux) face au rendu lui-même. */
        const val CUT_WEIGHT = 0.08
        const val CAPTION_WEIGHT = 0.15
    }
}
