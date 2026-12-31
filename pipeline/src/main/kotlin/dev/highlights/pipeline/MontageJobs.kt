package dev.highlights.pipeline

import dev.highlights.pipeline.HighlightPipeline.Companion.PREVIEW_DIR
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.MusicFeel
import dev.highlights.core.i18n.Message
import dev.highlights.core.HighlightsException
import dev.highlights.core.InputException
import dev.highlights.core.ffmpeg.Hwaccel
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.forReactions
import dev.highlights.core.model.WhipPanEffect
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.core.serialization.toTimecode
import dev.highlights.export.OutputNamer
import dev.highlights.export.ExportResult
import dev.highlights.montage.LayoutTasteLearner
import dev.highlights.montage.KillLayout
import dev.highlights.montage.IntentLayout
import dev.highlights.montage.PinLearner
import dev.highlights.montage.ClipLengthLearner
import dev.highlights.montage.LearnedDrop
import dev.highlights.montage.DropLearner
import dev.highlights.montage.MusicDrops
import dev.highlights.montage.Reactions
import dev.highlights.montage.FeelSource
import dev.highlights.montage.PreviewProxies
import dev.highlights.montage.MusicFeelStore
import dev.highlights.montage.MusicFeels
import dev.highlights.montage.GroupTasteLearner
import dev.highlights.montage.MontageVariantsFile
import dev.highlights.montage.MontageVariants
import dev.highlights.montage.MontageVariantEntry
import dev.highlights.montage.MontagePreview
import dev.highlights.montage.MontageChoiceRecord
import dev.highlights.montage.InspectionCache
import dev.highlights.montage.KillInspector
import dev.highlights.montage.KillTimingLearner
import dev.highlights.montage.LearnedTiming
import dev.highlights.montage.KillMontageExporter
import dev.highlights.montage.KillGroup
import dev.highlights.montage.MatchCutter
import dev.highlights.montage.MontageEdits
import dev.highlights.montage.MontageExportRequest
import dev.highlights.montage.MontagePlan
import dev.highlights.montage.KillGrouping
import dev.highlights.montage.JumpCuts
import dev.highlights.montage.MontagePlanner
import dev.highlights.montage.PictureInspector
import dev.highlights.montage.MontageReportMusic
import dev.highlights.montage.MusicAnalysis
import dev.highlights.montage.MusicAnalyzer
import dev.highlights.montage.MusicChoice
import dev.highlights.montage.OneTaps
import dev.highlights.montage.ScopeCuts
import dev.highlights.core.model.MontageOrder
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.SongIntents
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/** Part de la progression des aperçus prise par leurs proxies : un décodage pleine taille de chaque passage, la première fois. */
private const val PROXY_WEIGHT = 0.3

/** Part de la progression d'un montage ou d'aperçus prise par la préparation du plan ; calculé seul, le plan la prend toute. */
private const val PLAN_SHARE = 0.2

/** Part de la préparation du plan prise par l'écoute d'un morceau encore jamais séparé en pistes. */
private const val LISTEN_SHARE = 0.6

/**
 * Montage de kills calé sur une musique : préparation du plan, aperçus de variantes, rendu.
 */
internal class MontageJobs(
    private val core: PipelineCore,
    private val memory: MontageMemory,
    private val reactions: ReactionJobs,
    private val montageExporter: KillMontageExporter,
) {
    private val config = core.config
    private val ffmpeg = core.ffmpeg
    private val profiles get() = core.profiles
    private val cutHistory get() = memory.cutHistory
    private val dropExamples get() = memory.dropExamples
    private val layoutHistory get() = memory.layoutHistory
    private val musicDropStore get() = memory.musicDropStore
    private val musicFeelStore get() = memory.musicFeelStore
    private val musicHistory get() = memory.musicHistory
    private val musicLibrary get() = memory.musicLibrary
    private val pinHistory get() = memory.pinHistory
    private val thumbnails get() = core.thumbnails
    private val timingHistory get() = memory.timingHistory

    /**
     * Instants où un montage poserait les kills de [session], calés comme lui sur la balle qui tue (compteur de munitions,
     * killfeed, son du tir), sans les calages appris de l'utilisateur : c'est le moteur qu'on mesure (`app verite`).
     */
    suspend fun killMoments(session: Session): List<Duration> {
        val profile = profiles.byId(session.profileId)
        val settings = profile.montage.let { it.copy(killStyle = it.killStyle.copy(flick = false)) }
        return KillInspector(ffmpeg).inspect(KillGrouping.groups(listOf(session), settings), settings, profile.audio, ProgressReporter.NONE)
            .flatMap { it.kills }.sorted()
    }

    /** Dossier des aperçus temporaires (hors dossier de sortie). */
    val previewDir: Path get() = config.workDir.resolve("cache").resolve("previews")

    /** Kills et poses de l'arme déjà inspectés : un nouveau montage des mêmes parties ne redécode que les nouveaux. */
    val inspections = InspectionCache(config.workDir.resolve("cache").resolve("kills"))

    /** Passages réduits des captures lus par les aperçus de montage ([PreviewProxies]) ; gardés d'un aperçu à l'autre. */
    val previewProxies = PreviewProxies(config.workDir.resolve("cache").resolve("proxies"))

    /** Détecteurs qui comptent les balles d'un kill (montage onetaps). */
    private val SHOT_SOURCES = setOf("ammo-counter", "game-sounds")

    /**
     * Montage « tous les kills » calé sur [music] à partir d'une ou plusieurs sessions analysées.
     * Les réglages viennent du profil de la première session, surchargés par [options].
     * [music] peut être un dossier : la musique y est choisie ([MusicChoice]), celle sur laquelle le montage est le mieux noté.
     */
    suspend fun killMontage(sessions: List<Session>, music: Path, requested: MontageOptions, progress: ProgressReporter): ExportResult {
        val options = core.styled(requested)
        val planned = planMontage(sessions, music, options, progress.child("", PLAN_SHARE), count = options.pick?.index)
        val plan = planned.plan
        val pick = options.pick
        val signature = MontageVariants.signature(plan)
        val entry = planned.variantsFile?.variants?.firstOrNull { it.index == pick?.index }
        if (planned.variantsFile != null && entry?.signature != signature) {
            // Réglages, captures ou analyses changés depuis l'aperçu : ce ne serait pas le montage regardé.
            log.warn { "Variante ${pick?.index} : empreinte $signature, aperçu ${entry?.signature}" }
            throw InputException(Message("error.montage.variantChanged", "index" to (pick?.index ?: 0)))
        }
        val result = core.withJobDir { workDir ->
            montageExporter.export(
                plan,
                montageRequest(planned, sessions, options, workDir, options.outputDir ?: config.outputDir, notices = listOfNotNull(planned.fewKills(options), planned.oneTapsNotice)),
                progress.child(tr("progress.render"), 1 - PLAN_SHARE),
            )
        }
        musicHistory.record(plan.music.file) // Choisie ou imposée : elle a servi, elle se repose un peu.
        if (pick != null) recordChoice(pick, plan, planned.variants, planned.variantsFile, planned.profile.id, result)
        memory.recordTaste(pick, planned, options.constraints, result)
        val felt = result.copy(fastShots = plan.clips.count { it.fastPart }, musicFeel = plan.settings.fastParts.feel)
        // Rendu final seulement (variante choisie comprise) : les aperçus de variantes n'en ont pas.
        return options.thumbnail?.let { felt.copy(thumbnails = thumbnails.makeAll(felt.videos.values, it)) } ?: felt
    }

    /** Demande de rendu du montage [planned] ; [preview] : aperçu basse résolution ([MontagePreview]). */
    private suspend fun montageRequest(
        planned: PlannedMontage, sessions: List<Session>, options: MontageOptions, workDir: Path, outputDir: Path,
        kind: String? = null, preview: Boolean = false, notices: List<Message> = emptyList(),
    ): MontageExportRequest {
        val profile = planned.profile
        // Cartes d'ouverture et de fin : rendu final seulement, les aperçus servent à comparer les coupes.
        val edit = core.gradedEdit(profile).let { planned.platform?.applyTo(it) ?: it }
            .copy(intro = if (preview) null else IntroOutroSupport.resolve(config, profile, options.intro, options.introSettings, options.introAnimation))
        val cams = Webcams(ffmpeg).setup(sessions.map { it.media }, options.webcam, options.webcamOffset, edit, profile.audio)
        return MontageExportRequest(
            formats = planned.plan.settings.formats,
            edit = cams.edit,
            webcams = cams.feeds,
            outputDir = outputDir,
            workDir = workDir,
            gameName = profile.id,
            date = KillMontageExporter.recordingDate(sessions),
            audioBitrate = config.app.encoder.audioBitrate,
            hwaccel = Hwaccel.resolve(config.app.ffmpeg.hwaccelDecode),
            audioLayout = profile.audio,
            musicChoice = planned.choice,
            platform = options.platform,
            kind = kind ?: montageKind(options),
            preview = preview,
            notices = notices + cams.notices,
            reactions = planned.reactions,
            captionCache = config.workDir.resolve("cache").resolve("captions"),
            roundScores = dev.highlights.montage.RoundScores.from(sessions),
        )
    }

    private fun montageKind(options: MontageOptions) = when {
        options.reactionMontage == true -> "reactions"
        options.fails == true -> "fails"
        options.oneTaps == true -> "onetaps"
        else -> "killmontage"
    }

    /**
     * Aperçus de [count] variantes du montage ([MontageVariants.distinct]) : basse résolution, rendu rapide, même calage
     * que le rendu final ([MontagePreview]), corrections de l'utilisateur ([MontageOptions.constraints]) comprises.
     * Écrits dans `<sortie>/apercus`, avec le fichier des variantes ([MontageVariantsFile]). La variante choisie se rend
     * ensuite par [killMontage] avec [MontageOptions.pick].
     *
     * Les extraits sont lus dans des copies réduites des captures ([PreviewProxies]), faites une fois pour toutes les
     * variantes et gardées pour les aperçus suivants, et les aperçus se rendent en même temps quand elles sont petites
     * ([MontagePreview.parallelism]). [onReady] reçoit chaque aperçu dès qu'il est prêt, dans l'ordre où ils finissent,
     * un appel à la fois : on peut regarder le premier pendant que les autres se rendent.
     */
    suspend fun montagePreviews(
        sessions: List<Session>, music: Path, requested: MontageOptions, count: Int, progress: ProgressReporter,
        onReady: (VariantPreview, Int) -> Unit = { _, _ -> },
    ): MontagePreviews {
        val options = core.styled(requested)
        val planned = planMontage(sessions, music, options.copy(pick = null), progress.child("", PLAN_SHARE), count = count)
        val plans = planned.variants
        val dir = (options.outputDir ?: config.outputDir).resolve(PREVIEW_DIR)
        val kind = montageKind(options)
        val proxyStep = progress.child(tr("progress.proxies", "done" to 0, "total" to plans.size), PROXY_WEIGHT)
        val frames = arrayOfNulls<List<Path>>(plans.size)
        val results = core.withJobDir { workDir ->
            val base = montageRequest(planned, sessions, options, workDir, dir, preview = true)
            val sources = previewProxies.prepare(ffmpeg, plans, base, proxyStep)
            // Plusieurs aperçus à la fois quand les images lues sont petites (voir MontagePreview.PARALLELISM).
            val gate = Semaphore(MontagePreview.parallelism(plans, sources, MontagePreview.edit(base.edit).fps))
            val steps = plans.indices.map { i -> progress.child(tr("progress.preview", "index" to i + 1, "total" to plans.size), (1 - PLAN_SHARE - PROXY_WEIGHT) / plans.size) }
            coroutineScope {
                plans.mapIndexed { i, plan ->
                    async {
                        gate.withPermit {
                            val request = montageRequest(planned, sessions, options, workDir.resolve("variante${i + 1}"), dir, "${kind}_variante${i + 1}", preview = true)
                            montageExporter.export(plan, request.copy(proxies = sources), steps[i]).also { r ->
                                val video = r.videos.values.first()
                                val shown = runCatching { MontagePreview.frames(ffmpeg, video, plan.duration, previewDir.resolve("variantes").resolve("${video.nameWithoutExtension}_${MontageVariants.signature(plan)}")) }
                                    .onFailure { log.warn { "Vignette animée impossible pour $video : ${it.message}" } }
                                    .getOrDefault(emptyList())
                                frames[i] = shown
                                runCatching { synchronized(frames) { onReady(VariantPreview(MontageVariantEntry.of(i + 1, plan, plans.take(i), video, r.report), video, r.report, shown), plans.size) } }
                                    .onFailure { log.warn { "Aperçu ${i + 1} prêt mais non montré : ${it.message}" } }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
        val file = OutputNamer.reserve(dir, planned.profile.id, KillMontageExporter.recordingDate(sessions), emptyList(), kind = "${kind}_variantes").report
        val entries = plans.mapIndexed { i, plan -> MontageVariantEntry.of(i + 1, plan, plans.take(i), results[i].videos.values.first(), results[i].report) }
        MontageVariantsFile.save(
            file,
            MontageVariantsFile(
                createdAt = Instant.now().toString(),
                profile = planned.profile.id,
                music = plans.first().music.file.toString(),
                sessions = sessions.map { it.media.path.toString() },
                variants = entries,
            ),
        )
        log.info { "Aperçus : ${plans.size} variante(s) dans $dir, décrites dans ${file.fileName}" }
        return MontagePreviews(
            file,
            results.mapIndexed { i, r -> VariantPreview(entries[i], r.videos.values.first(), r.report, frames[i].orEmpty()) },
            notices = listOfNotNull(planned.fewKills(options), planned.oneTapsNotice),
        )
    }

    /**
     * Fichier des variantes le plus récent de [outputDir] (dossier `apercus`) pour ces captures et cette musique (un
     * dossier de musiques : n'importe laquelle de ses musiques) ; null si aucun.
     */
    fun latestVariantsFile(sessions: List<Session>, music: Path, outputDir: Path?): Path? {
        val dir = (outputDir ?: config.outputDir).resolve(PREVIEW_DIR)
        if (!dir.isDirectory()) return null
        val media = sessions.map { normalized(it.media.path) }.toSet()
        return dir.listDirectoryEntries("*_variantes*.json").sortedByDescending { it.getLastModifiedTime() }.firstOrNull { f ->
            val v = runCatching { MontageVariantsFile.load(f) }.getOrNull() ?: return@firstOrNull false
            val m = Path.of(v.music)
            v.sessions.map { normalized(Path.of(it)) }.toSet() == media &&
                (normalized(m) == normalized(music) || (music.isDirectory() && normalized(m.parent) == normalized(music)))
        }
    }

    /**
     * Kills à la capacité écartés ([MontageSettings.skipAbilityKills], voir [dev.highlights.montage.AbilityKills]), sauf
     * ceux que l'utilisateur a forcés ou épinglés dans l'éditeur. Une recherche les perd aussi : elle coche tous ses
     * kills d'office, ce n'est pas un choix kill par kill (30/12 : 22 kills à la capacité sur 180 dans un montage).
     */
    private fun withoutAbilityKills(groups: List<KillGroup>, sessions: List<Session>, settings: MontageSettings, options: MontageOptions): List<KillGroup> {
        if (!settings.skipAbilityKills) return groups
        val chosen = options.constraints.forced + options.constraints.pins.keys
        val ability = dev.highlights.montage.AbilityKills.find(groups, sessions, settings)
        val kept = dev.highlights.montage.AbilityKills.remove(groups, ability) { g, kill -> chosen.any { it.matches(g.media, kill) } }
        val removed = groups.sumOf { it.kills.size } - kept.sumOf { it.kills.size }
        if (removed > 0) log.info { "$removed kill(s) à la capacité (aucune balle au compteur) écarté(s) du montage : ${ability.joinToString { (f, at) -> "${f.fileName}@${at.toTimecode()}" }}" }
        // Tout serait écarté : mieux vaut un montage de ces kills que pas de montage du tout.
        return kept.ifEmpty { groups }
    }

    /** Kills aussitôt suivis de la mort du joueur écartés ([MontageSettings.skipDeathWithin]), sauf ceux que l'utilisateur a choisis ou placés. */
    private fun withoutPaidKills(groups: List<KillGroup>, settings: MontageSettings, options: MontageOptions): List<KillGroup> {
        val c = options.constraints
        val chosen = c.forced + c.pins.keys + c.layout?.keys.orEmpty() + c.intents?.fixed?.values.orEmpty()
        val paid = dev.highlights.montage.AbilityKills.paid(groups, settings)
        val kept = dev.highlights.montage.AbilityKills.remove(groups, paid) { g, kill -> chosen.any { it.matches(g.media, kill) } }
        val removed = groups.sumOf { it.kills.size } - kept.sumOf { it.kills.size }
        if (removed > 0) log.info { "$removed kill(s) aussitôt suivi(s) de la mort du joueur écarté(s) du montage : ${paid.joinToString { (f, at) -> "${f.fileName}@${at.toTimecode()}" }}" }
        return kept.ifEmpty { groups }
    }

    private fun normalized(p: Path) = p.toAbsolutePath().normalize().toString().lowercase()

    /** Choix enregistré à côté du rapport du rendu final ([MontageChoiceRecord]). */
    private fun recordChoice(pick: VariantPick, plan: MontagePlan, plans: List<MontagePlan>, variants: MontageVariantsFile?, profileId: String, result: ExportResult) {
        val entries = variants?.variants ?: plans.mapIndexed { i, p -> MontageVariantEntry.of(i + 1, p, plans.take(i)) }
        val record = MontageChoiceRecord(
            chosenAt = MontageChoiceRecord.now(),
            chosen = pick.index,
            signature = MontageVariants.signature(plan),
            variantsFile = pick.variantsFile?.toString(),
            profile = profileId,
            music = plan.music.file.toString(),
            variants = entries,
            outputs = result.videos.values.map { it.toString() },
            report = result.report.toString(),
        )
        MontageChoiceRecord.save(MontageChoiceRecord.fileFor(result.report), record)
        log.info { "Choix enregistré : variante ${pick.index} sur ${entries.size} → ${MontageChoiceRecord.fileFor(result.report).fileName}" }
    }

    suspend fun planKillMontage(sessions: List<Session>, music: Path, requested: MontageOptions, progress: ProgressReporter): PlannedMontage =
        planMontage(sessions, music, requested.copy(pick = null), progress, count = null)

    /**
     * [planKillMontage] ; [count] : nombre de variantes à proposer ([MontageVariants.distinct]) au lieu du seul plan de
     * [MontagePlanner.best]. Avec [MontageOptions.pick], [PlannedMontage.plan] est la variante choisie.
     */
    // Parts mesurées à froid sur 170 kills de 14 parties (30/12) : kills 24 s, image 21 s, pose de l'arme 45 s, plan 1 s.
    private suspend fun planMontage(given: List<Session>, music: Path, requested: MontageOptions, progress: ProgressReporter, count: Int?): PlannedMontage {
        // Deux clips qui partagent un passage (touche pressée deux fois) : un kill vu par les deux n'est monté qu'une fois.
        val sessions = ClipRepeats.remove(given)
        // Style déjà appliqué par [killMontage] : le rejouer ne change rien (il ne remplit que les réglages restés à null).
        val options = core.styled(requested)
        if (sessions.isEmpty()) throw InputException(Message("error.montage.noSession"))
        val profile = profiles.byId(sessions.first().profileId)
        val base = profile.montage
        val platform = core.platform(options.platform)
        val intro = IntroOutroSupport.resolve(config, profile, options.intro, options.introSettings, options.introAnimation)
        // Les cartes comptent dans la durée maximale de la plateforme : le montage se planifie dans ce qui reste.
        val maxDuration = (options.maxDuration ?: base.maxDuration).let { d -> platform?.maxDuration?.let { minOf(it - IntroOutroSupport.reserved(intro, montage = true), d) } ?: d }
        val pins = PinLearner.learn(pinHistory.load())
        // Où l'utilisateur pose ses kills à l'étape 1 : appliqué à la proposition automatique seulement.
        val layoutTaste = LayoutTasteLearner.learn(layoutHistory.load())
        val settings = base.copy(
            formats = platform?.let { listOf(it.format) } ?: options.formats ?: base.formats,
            maxDuration = maxDuration,
            length = base.length.copy(fitKills = options.fitKills ?: base.length.fitKills),
            order = options.order ?: base.order,
            hook = options.hook ?: base.hook,
            cuts = base.cuts.copy(fromStart = options.musicFromStart ?: base.cuts.fromStart),
            effectDensity = options.effectDensity ?: base.effectDensity,
            zoom = base.zoom.copy(enabled = options.zoom ?: base.zoom.enabled),
            flash = base.flash.copy(
                enabled = options.flash ?: base.flash.enabled,
                onEveryCut = options.flashEveryCut ?: base.flash.onEveryCut,
            ),
            whip = base.whip.copy(
                enabled = options.whip ?: base.whip.enabled,
                // Souffle muet par défaut : le demander (case, --whoosh, un dossier de souffles) le remet à son volume.
                whoosh = when {
                    options.whoosh == false -> 0.0
                    options.whoosh == true || options.whooshDir != null -> base.whip.whoosh.takeIf { it > 0 } ?: WhipPanEffect.DEFAULT_WHOOSH
                    else -> base.whip.whoosh
                },
                sounds = (options.whooshDir?.toString() ?: base.whip.sounds)?.let { config.resolve(it).toString() },
            ),
            motionBlur = base.motionBlur.copy(enabled = options.motionBlur ?: base.motionBlur.enabled),
            colors = base.colors.copy(
                enabled = options.boostColors ?: base.colors.enabled,
                lut = base.colors.lut?.let { config.resolve(it).toString() },
            ),
            matchCut = base.matchCut.copy(
                enabled = options.matchCut ?: base.matchCut.enabled,
                weapon = base.matchCut.weapon?.let { it.copy(template = config.resolve(it.template).toString()) },
            ),
            // Sans événement de mort, ni round, ni ace, ni clutch, ni pénalité : le classement redevient celui d'avant.
            killStyle = if (options.rounds == false) base.killStyle.copy(deathEvent = "") else base.killStyle,
            slowMotion = base.slowMotion.copy(enabled = options.slowMotion ?: base.slowMotion.enabled),
            speedRamp = base.speedRamp.copy(enabled = options.speedRamp ?: base.speedRamp.enabled),
            text = base.text.copy(enabled = options.text ?: base.text.enabled, killCounter = options.killCounter ?: base.text.killCounter, roundScore = options.roundScore ?: base.text.roundScore),
            showcase = base.showcase.copy(enabled = options.showcase ?: base.showcase.enabled),
            fastParts = base.fastParts.copy(enabled = options.fastParts ?: base.fastParts.enabled),
            songPins = options.songPins ?: base.songPins,
            // Sans les voix, rien ne doit s'arranger autour d'elles : ni plans prolongés, ni musique baissée.
            reactions = (options.reactions ?: base.reactions) && !(options.muteVoices ?: base.audio.muteVoices),
            reactionMontage = if (options.reactionSpacing == false) base.reactionMontage.copy(spacing = Duration.ZERO) else base.reactionMontage,
            skipAbilityKills = options.skipAbilityKills ?: base.skipAbilityKills,
            audio = base.audio.copy(
                balance = options.audioBalance ?: base.audio.balance,
                game = options.gameAudio ?: base.audio.game,
                muteVoices = options.muteVoices ?: base.audio.muteVoices,
                loudnessLufs = platform?.loudnessLufs ?: base.audio.loudnessLufs,
            ),
        ).let {
            when {
                options.reactionMontage == true -> it.forReactions()
                options.fails == true -> it.forFails()
                options.oneTaps == true -> it.forOneTaps()
                options.fast ?: base.fast.enabled -> it.forFast()
                else -> it
            }
        }.let(memory::withTaste).let { s ->
            // Longueurs avant et après le kill apprises des coupes posées à la main (sans effet sous ClipLengthLearner.MIN_CUTS).
            if (!s.learnTaste) s
            else ClipLengthLearner.learn(cutHistory.load()).let { l ->
                // Préférence pour les accents apprise des kills posés sur la musique (sans effet sous PinLearner.MIN_PINS).
                s.copy(
                    cuts = s.cuts.copy(preferredLead = l.beforeFor(profile.id), preferredTail = l.afterFor(profile.id), accentBonus = maxOf(pins.accentBonus, layoutTaste.accentBonus)),
                    length = s.length.copy(perClip = s.length.perClip * layoutTaste.perClipFactor),
                )
            }
        }
        // Premier montage sur ce morceau : l'écouter prend plus de temps que tout le reste du plan.
        val listens = followsSong(settings, options) && memory.songNeedsListening(music, profile)
        val steps = if (listens) progress.child("", 1 - LISTEN_SHARE) else progress
        val listening = if (listens) progress.child(tr("progress.songParts"), LISTEN_SHARE) else null
        val musicStep = steps.child(tr(if (music.isDirectory()) "progress.musics" else "progress.music"), 0.05)
        // Calages appris (retard d'une détection, temps décalés d'un morceau) : sans effet sous les seuils du learner.
        val timing = if (settings.learnTaste) KillTimingLearner.learn(timingHistory.load().corrections) else LearnedTiming.NONE
        // Écart au temps appris des kills posés sur la musique : pour les morceaux qui n'ont pas le leur.
        val musics = (if (music.isDirectory()) musicLibrary.load(ffmpeg, music, musicStep) else listOf(MusicAnalyzer.analyze(ffmpeg, music)))
            .map { m -> (timing.songOffset(MusicFeelStore.keyOf(m.file)) ?: (layoutTaste.killShift ?: pins.killShift).takeIf { settings.learnTaste })?.let { m.copy(killShift = it) } ?: m }
            // Drop posée à la main : elle remplace la drop détectée (grille des temps recalée autour, voir MusicDrops).
            // Sinon, ce qui a été appris des drops posées sur d'autres morceaux (sans effet sous les seuils de DropLearner).
            .let { list ->
                val learned = if (settings.learnTaste) DropLearner.learn(dropExamples.load()) else LearnedDrop.NONE
                list.map { m -> musicDropStore.dropOf(m.file)?.let { MusicDrops.apply(m, it) } ?: learned.dropFor(m)?.let { MusicDrops.apply(m, it, byHand = false) } ?: m }
            }
        musicStep.complete()
        // Ressenti de chaque musique : dit par l'utilisateur, appris de ses réponses, ou la règle par défaut.
        val musicFeels = MusicFeels(musicFeelStore, settings.learnTaste)
        val feels = musics.associate { it.file to musicFeels.resolve(it) }
        feels.forEach { (file, r) -> if (r.source != FeelSource.DEFAULT) log.info { "Ressenti de ${file.fileName} : ${r.feel} (${r.source}${r.probability?.let { p -> ", %.2f".format(p) } ?: ""})" } }
        fun feelOf(file: Path) = feels[file]?.feel ?: MusicFeel.AUTO
        // Montage des réactions : les réactions au micro deviennent les ancres des plans, classées par leur force.
        val reactions = if (settings.reactionMontage.enabled) reactions.findReactions(sessions, base.copy(reactionMontage = settings.reactionMontage), profile, steps.child(tr("progress.reactions"), 0.04)) else emptyList()
        val anchored = if (settings.reactionMontage.enabled) reactions.map { it.session } else sessions
        val picked = KillGrouping.groups(anchored, settings).let { all -> withoutAbilityKills(options.onlyKills?.let { pick -> all.filter(pick::keeps) } ?: withoutPaidKills(all, settings, options), sessions, settings, options) }
            .let { if (settings.reactionMontage.enabled) Reactions.rescore(it, reactions) else it }
        if (settings.reactionMontage.enabled && picked.isEmpty()) throw InputException(Message("error.montage.noReactions"))
        if (options.fails == true && picked.isEmpty()) throw InputException(Message("error.montage.noDeaths"))
        if (picked.isEmpty()) throw InputException(Message("error.montage.pickedMissing"))
        // Une capture effacée ou déplacée depuis l'analyse : ses kills ne se rendraient pas, et FFmpeg ferait échouer
        // tout le montage. On monte les autres.
        val missing = picked.map { it.media.path }.distinct().filterNot { it.isRegularFile() }.toSet()
        missing.forEach { log.warn { "Capture introuvable, ses kills sont écartés du montage : $it" } }
        val available = picked.filterNot { it.media.path in missing }
        if (available.isEmpty()) throw InputException(Message("error.montage.capturesMissing", "files" to missing.joinToString()))
        val oneTaps = if (options.oneTaps == true) OneTaps.select(available, sessions, settings, countsShots = profile.detectors.any { it.enabled && it.type in SHOT_SOURCES }) else null
        val found = oneTaps?.groups ?: available
        // Les multi-kills étalés deviennent plusieurs plans (classement, aces et clutchs déjà tirés du groupe entier).
        val inspected = KillGrouping.split(KillInspector(ffmpeg, inspections).inspect(found, settings, profile.audio, steps.child(tr("progress.kills"), 0.25)), settings)
        // L'ennemi se voit-il au kill ? Le classement en tient compte.
        val seen = PictureInspector(ffmpeg, inspections).inspect(inspected, settings, steps.child(tr("progress.picture"), 0.22))
        // Corrections de l'utilisateur : kills exclus retirés, groupes forcés ou épinglés marqués pour le planificateur.
        // Préférences de groupes apprises des corrections passées (sans effet sous GroupTasteLearner.MIN_EDITS).
        val corrected = memory.groupTaste(settings).applyTo(MontageEdits.apply(seen, options.constraints, settings.killStyle))
            .let { KillTimingLearner.applyTo(it, timing, profile.id) }
        // Kills choisis ou posés à la main : aucun n'est écarté. L'éditeur montre toujours tous les kills ([inspected]).
        val byHand = options.onlyKills != null || options.constraints.layout != null || options.constraints.intents != null
        val edited = if (byHand) corrected else PictureInspector.withoutHidden(corrected, settings.picture)
        if (edited.size < corrected.size) log.info { "Image : ${corrected.size - edited.size} groupe(s) écarté(s), ennemi invisible au kill" }
        if (edited.isEmpty()) throw InputException(Message("error.montage.edit.allExcluded"))
        // La pose de l'arme ne sert qu'aux groupes qui peuvent entrer dans le montage : la lire coûte un décodage par groupe.
        // Ouverture vitrine : sa place est réservée dans la durée maximale, les kills se planifient dans le reste.
        val leaning = if (musicFeels.lean == 0.0) settings else settings.copy(fastParts = settings.fastParts.copy(lean = musicFeels.lean))
        val planning = if (!settings.showcase.enabled) leaning
        else leaning.copy(maxDuration = (settings.maxDuration - settings.showcase.length).coerceAtLeast(settings.maxDuration / 2))
        val groups = MatchCutter(ffmpeg, inspections).inspect(edited, settings, steps.child(tr("progress.aim"), 0.43), MontagePlanner.placeable(edited, musics, planning))
        val fromStart = options.fromStartMusics.map { it.toAbsolutePath().normalize() }.toSet()
        // Le réglage « depuis le début » de chaque musique, sauf si l'appel l'impose à toutes.
        val fromStartOf = { f: Path -> options.musicFromStart ?: (f.toAbsolutePath().normalize() in fromStart || base.cuts.fromStart) }
        val variants = options.pick?.variantsFile?.let(MontageVariantsFile::load)
        // Recherche du plan : du calcul pur, sans point d'arrêt à elle. Annulée, elle continuait des minutes en fond.
        val planStep = steps.child(tr("progress.plan"), 0.05)
        val job = currentCoroutineContext()
        val onPlan = { fraction: Double ->
            job.ensureActive()
            planStep.update(fraction)
        }
        onPlan(0.0)
        // Variantes : le choix est glouton dans l'ordre des notes, la liste pour n commence par celle pour n − 1 : la
        // variante choisie se retrouve parmi les [index] premières sans savoir combien d'aperçus ont été faits.
        fun plans(prepared: MusicAnalysis, own: MontageSettings) = when {
            // Kills posés sur la musique : les plans se construisent autour de leurs instants, rien n'est refusé.
            options.constraints.layout != null -> listOf(KillLayout.plan(groups, prepared, own))
            // Repères d'intention (étape 1) : l'étape 2 choisit quel kill va sur quel repère, puis construit les plans.
            options.constraints.intents != null -> listOf(IntentLayout.plan(groups, prepared, own, options.constraints.intents!!))
            count == null -> listOf(MontagePlanner.best(groups, prepared, own, onPlan))
            else -> MontageVariants.distinct(groups, prepared, own, count, onPlan).map { it.plan }
        }
        val (chosen, choice) = if (music.isDirectory()) {
            // Variante choisie après les aperçus : la musique des aperçus, même si le classement des musiques a bougé
            // depuis (une autre a servi entre-temps et se repose).
            val tried = variants?.let { v -> musics.filter { normalized(it.file) == normalized(Path.of(v.music)) }.ifEmpty { null } } ?: musics
            val ranked = MusicChoice.rank(groups, tried, planning, musicHistory.recent(), feels.mapValues { it.value.feel }, onPlan, fromStartOf)
            val best = ranked.first()
            val plan = best.plan ?: throw HighlightsException(Message("error.montage.noMusicFits", "dir" to music, "reason" to best.error))
            log.info { "Musique choisie : ${best.music.file.fileName} (note ${"%.3f".format(best.score)}, ${best.groups} groupe(s), parmi ${ranked.size})" }
            (if (count == null) listOf(plan) else plans(best.music, MusicChoice.withFeel(MusicChoice.settingsFor(planning, fromStartOf(best.music.file)), feelOf(best.music.file)))) to ranked.map(MontageReportMusic::of)
        } else {
            val own = MusicChoice.withFeel(planning, feelOf(musics.single().file))
            plans(MusicChoice.prepare(musics.single(), own), own) to emptyList()
        }
        // Raccords d'abord : un plan raccordé garde son début dans la pose, il n'est pas coupé dans l'attente.
        // Morceau séparé en pistes : le plan automatique (le premier des aperçus) pose ses kills sur ce qu'on y entend.
        val heard = if (followsSong(settings, options)) {
            listening?.let { memory.listenToSong(chosen.first().music.file, profile, it) }
            onSong(chosen.first(), groups)
        } else null
        progress.complete()
        val finished = (if (heard == null) chosen else listOf(heard.first) + chosen.drop(1)).map { c ->
            JumpCuts.jumpCuts(ScopeCuts.apply(c)).let { it.copy(settings = it.settings.copy(maxDuration = settings.maxDuration)) }
                // Avec des repères, la vitrine est celle posée (plage, repères en trop) : pas d'ouverture ajoutée.
                .let { if (it.byIntents) it else JumpCuts.showcase(it) }
        }
        val pick = options.pick
        val plan = if (pick == null) {
            finished.first()
        } else {
            finished.getOrNull(pick.index - 1)
                ?: throw InputException(Message("error.montage.variantMissing", "index" to pick.index, "total" to finished.size))
        }
        log.info { "Montage : ${plan.clips.size} clips, ${plan.totalBeats} temps à ${"%.1f".format(plan.music.bpm)} BPM (${plan.duration}), départ musique ${plan.musicStart}" }
        // Proposition de l'étape 1 de « Montage sur la musique » : les repères tirés du plan automatique.
        val proposal = heard?.second ?: if (options.constraints.intents == null && options.constraints.layout == null) runCatching { IntentLayout.propose(plan) }.getOrNull() else null
        return PlannedMontage(plan, inspected, choice, profile, platform, finished, variants, killsFound = available.sumOf { it.kills.size }, reactions = reactions, oneTapsNotice = oneTaps?.notice, proposal = proposal)
    }

    /**
     * Les kills suivent-ils les pistes du morceau ? Pas quand l'utilisateur a déjà placé quelque chose (ses choix portent sur
     * le plan automatique), ni pour les montages qui ont leur propre rythme (rapide, onetaps, réactions, morts, chronologique).
     */
    private fun followsSong(settings: MontageSettings, options: MontageOptions): Boolean =
        settings.songPins && options.constraints.copy(excluded = emptySet(), forced = emptySet()).isEmpty &&
            settings.order != MontageOrder.CHRONOLOGICAL && !settings.fast.enabled &&
            options.oneTaps != true && options.fails != true && !settings.reactionMontage.enabled

    /** [auto] refait sur les repères du morceau, et ces repères ; null si le morceau n'est pas séparé ou n'en donne pas. */
    private suspend fun onSong(auto: MontagePlan, groups: List<KillGroup>): Pair<MontagePlan, MusicIntents>? {
        val pins = memory.songPinsOf(auto.music) ?: return null
        val good = groups.filter { it.score >= auto.settings.minScore || it.kept }.ifEmpty { groups }
        return SongIntents.plan(auto, pins, good)
    }
}
