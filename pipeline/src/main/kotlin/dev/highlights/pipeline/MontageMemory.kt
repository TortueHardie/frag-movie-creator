package dev.highlights.pipeline

import dev.highlights.core.model.MusicFeel
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.model.MontageSettings
import dev.highlights.export.ExportResult
import dev.highlights.montage.FeelEntry
import dev.highlights.montage.LayoutExample
import dev.highlights.montage.LayoutTasteLearner
import dev.highlights.montage.LayoutHistory
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.IntentKind
import dev.highlights.montage.PinLearner
import dev.highlights.montage.PinHistory
import dev.highlights.montage.CutHistory
import dev.highlights.montage.ClipLengthLearner
import dev.highlights.montage.DropLearner
import dev.highlights.montage.DropExamples
import dev.highlights.montage.MusicPcm
import dev.highlights.montage.MusicDropStore
import dev.highlights.montage.FeelVote
import dev.highlights.montage.MontagePin
import dev.highlights.montage.KillRef
import dev.highlights.montage.MontageScorer
import dev.highlights.montage.MusicFeatures
import dev.highlights.montage.MusicFeelLearner
import dev.highlights.montage.MusicFeelStore
import dev.highlights.montage.TasteLearner
import dev.highlights.montage.TasteEdit
import dev.highlights.montage.GroupTasteLearner
import dev.highlights.montage.LearnedGroupTaste
import dev.highlights.montage.TasteChoice
import dev.highlights.montage.TasteHistory
import dev.highlights.montage.KillTimingLearner
import dev.highlights.montage.TimingHistory
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MusicAnalysis
import dev.highlights.montage.MusicAnalyzer
import dev.highlights.montage.MusicHistory
import dev.highlights.montage.MusicLibrary
import dev.highlights.montage.SongPartsStore
import dev.highlights.montage.SongPinMap
import dev.highlights.montage.SongPins
import dev.highlights.montage.SongSeparation
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import kotlin.io.path.isDirectory
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val log = KotlinLogging.logger {}

/**
 * Ce que les montages gardent d'une fois sur l'autre : musiques analysées, choix, calages, coupes, drops et ressentis,
 * et les goûts appris de tout ça.
 */
internal class MontageMemory(
    private val core: PipelineCore,
) {
    private val config = core.config
    private val ffmpeg = core.ffmpeg
    private val profiles get() = core.profiles

    /** Musiques déjà analysées : une bibliothèque se réessaie à chaque montage sans tout redécoder. */
    val musicLibrary = MusicLibrary(config.workDir.resolve("cache").resolve("music"))

    /** Morceaux séparés en pistes, et ce qu'on y a entendu : quelques secondes par morceau. */
    val songParts = SongPartsStore(config.outputDir.resolve("sessions").resolve("song-parts"))
    private val songPins = ConcurrentHashMap<List<Any?>, SongPinMap>()
    private val separation = SongSeparation(ffmpeg, songParts)

    /** Reste-t-il à séparer [music] (ou à lire ses paroles) ? Pour un dossier de musiques : peut-être, selon la choisie. */
    fun songNeedsListening(music: Path, profile: GameProfile): Boolean =
        if (music.isDirectory()) core.songModel != null else separation.needed(music, core.songModel, core.lyricsReader(profile))

    suspend fun listenToSong(music: Path, profile: GameProfile, progress: ProgressReporter) {
        if (songNeedsListening(music, profile)) {
            separation.prepare(music, core.songModel, core.lyricsReader(profile)) { progress.update(it) }
            songPins.clear()
        }
        progress.complete()
    }

    /** Où les kills ont du sens dans [music] ; null si le morceau n'est pas séparé. */
    suspend fun songPinsOf(music: MusicAnalysis): SongPinMap? {
        // L'analyse elle-même porte des tableaux, comparés par identité : la clé est ce dont les repères dépendent.
        val key = listOf(music.file, music.bpm, music.beats, music.sections, music.dropBeat, music.dropByHand)
        songPins[key]?.let { return it }
        val parts = songParts.load(ffmpeg, music.file) ?: return null
        return withContext(Dispatchers.Default) { SongPins.of(parts, music) }.also { songPins[key] = it }
    }

    /** Musiques des derniers montages : une bibliothèque ne ressort pas toujours la même. */
    val musicHistory = MusicHistory(config.outputDir.resolve("sessions").resolve("music-history.json"))

    /** Choix de variantes et corrections de l'éditeur : de quoi apprendre les goûts de l'utilisateur ([TasteLearner]). */
    val tasteHistory = TasteHistory(config.outputDir.resolve("sessions").resolve("taste-history.json"))

    /** Calages des kills à l'image faits dans la frise : de quoi apprendre le retard des détections et des morceaux. */
    val timingHistory = TimingHistory(config.outputDir.resolve("sessions").resolve("kill-timing.json"))

    /** Validations de l'étape 1 de « Montage sur la musique » : proposition et placement final, pour apprendre. */
    val layoutHistory = LayoutHistory(config.outputDir.resolve("sessions").resolve("kill-layout.json"))

    /**
     * « Placer les plans » : enregistre la proposition automatique [auto] et le placement final [final] (kill → instant
     * du morceau) avec le contexte musical de chaque instant ; les kills retirés et ajoutés vont aux goûts de groupes
     * ([GroupTasteLearner]). [planned] : le plan de la proposition (sa musique, ses groupes).
     */
    fun recordLayout(planned: PlannedMontage, auto: Map<KillRef, Duration>, final: Map<KillRef, Duration>, now: Instant = Instant.now()) {
        val music = planned.plan.music
        fun same(a: KillRef, b: KillRef) = a.toString() == b.toString()
        val moved = final.filter { (r, at) -> auto.entries.any { (a, t) -> same(a, r) && (t - at).absoluteValue > 30.milliseconds } }
        val added = final.filter { (r, _) -> auto.keys.none { same(it, r) } }
        val removed = auto.filter { (r, _) -> final.keys.none { same(it, r) } }
        val chosen = (moved.values + added.values).toSet()
        val key = MusicFeelStore.keyOf(music.file) ?: music.file.fileName.toString()
        layoutHistory.record(
            LayoutExample(
                now.toString(), planned.profile.id, key,
                LayoutTasteLearner.contexts(music, auto.values.toList()), LayoutTasteLearner.contexts(music, final.values.toList(), chosen),
                moved.size, added.size, removed.size,
                sources = sourcesOf(planned),
            ),
        )
        if (added.isEmpty() && removed.isEmpty()) return
        // Gardés ou retirés : comme un kill écarté ou forcé dans la frise (sortes de kills préférées).
        val groupsOf = { r: KillRef -> planned.candidates.firstOrNull { g -> g.kills.any { r.matches(g.media, it) } } }
        val excluded = removed.keys.flatMap { r -> groupsOf(r)?.let { g -> g.kills.map { KillRef.of(g.media, it) } } ?: listOf(r) }.toSet()
        val constraints = MontageConstraints(excluded = excluded, forced = added.keys.toSet())
        tasteHistory.record(
            TasteEdit(
                now.toString(), planned.profile.id, music.file.toString(),
                excluded = excluded.map { it.toString() }, forced = added.keys.map { it.toString() },
                groups = GroupTasteLearner.record(planned.candidates, constraints),
            ),
        )
    }

    /** Captures où le montage prend ses kills : ce qui dit que deux validations sont celles du même montage. */
    private fun sourcesOf(planned: PlannedMontage): List<String> =
        planned.candidates.map { it.media.path.fileName.toString() }.distinct().sorted()

    /**
     * « Placer les plans » avec des repères (étape 1) : la proposition [auto] et les repères finaux [final], chaque
     * repère avec son contexte musical. Les repères « kill » nourrissent l'apprentissage du placement
     * ([LayoutTasteLearner] : écart au temps, accents, densité) ; coupes, ralentis, transitions et vitrine sont gardés.
     * Les kills échangés ou retirés à l'étape 2 passent par les corrections du rendu ([GroupTasteLearner]).
     */
    fun recordIntents(planned: PlannedMontage, auto: MusicIntents, final: MusicIntents, now: Instant = Instant.now()) {
        val music = planned.plan.music
        val autoIds = auto.killMarks.associateBy { it.id }
        val finalKills = final.killMarks
        val moved = finalKills.count { m -> m.byHand && autoIds[m.id]?.let { (it.at - m.at).absoluteValue > 30.milliseconds } == true }
        val added = finalKills.count { it.id !in autoIds }
        val removed = auto.killMarks.count { a -> finalKills.none { it.id == a.id } }
        val chosen = finalKills.filter { it.byHand }.map { it.at }.toSet()
        fun ctx(kind: IntentKind) = LayoutTasteLearner.contexts(music, final.of(kind).map { it.at }, final.of(kind).filter { it.byHand }.map { it.at }.toSet())
        layoutHistory.record(
            LayoutExample(
                now.toString(), planned.profile.id, MusicFeelStore.keyOf(music.file) ?: music.file.fileName.toString(),
                LayoutTasteLearner.contexts(music, auto.killMarks.map { it.at }), LayoutTasteLearner.contexts(music, finalKills.map { it.at }, chosen),
                moved, added, removed,
                cuts = ctx(IntentKind.CUT), slows = ctx(IntentKind.SLOW), transitions = ctx(IntentKind.TRANSITION),
                showcase = final.showcases.takeIf { it.isNotEmpty() }?.flatMap { listOf(it.start.inWholeMilliseconds, it.end.inWholeMilliseconds) },
                sources = sourcesOf(planned),
            ),
        )
    }

    /** Kills posés sur un instant du morceau : de quoi apprendre où l'utilisateur met ses kills dans la musique. */
    val pinHistory = PinHistory(config.outputDir.resolve("sessions").resolve("kill-pins.json"))

    /** Coupes posées à la main (« Couper ici ») : de quoi apprendre la longueur de plan préférée avant et après le kill. */
    val cutHistory = CutHistory(config.outputDir.resolve("sessions").resolve("kill-cuts.json"))

    /** Drops posées à la main, une par morceau (outil de la drop, `montage --drop-at`), réutilisées à chaque montage. */
    val musicDropStore = MusicDropStore(config.outputDir.resolve("sessions").resolve("music-drops.json"))

    /**
     * Pose la drop de [music] à [at] (instant dans le morceau) pour tous les montages suivants ; null : l'oublie, la
     * détection reprend la main.
     */
    suspend fun setMusicDrop(music: Path, at: Duration?) {
        musicDropStore.set(music, at)
        val key = MusicFeelStore.keyOf(music) ?: return
        if (at == null) return dropExamples.forget(key)
        // L'exemple d'apprentissage : où la détection mettait la drop, où l'utilisateur l'a posée, les mesures de chaque temps.
        val detected = runCatching { musicLibrary.analysis(ffmpeg, music) }.getOrNull() ?: MusicAnalyzer.analyze(ffmpeg, music)
        dropExamples.record(DropLearner.example(key, music.fileName.toString(), detected, at))
    }

    /** Oublie la drop posée d'un morceau par sa clé, et ce qu'elle apprenait (vue des goûts). */
    fun forgetMusicDrop(key: String) {
        musicDropStore.forget(key)
        dropExamples.forget(key)
    }

    /** Drops posées gardées pour apprendre la détection de la drop ([DropLearner]). */
    val dropExamples = DropExamples(config.outputDir.resolve("sessions").resolve("drop-learning.json"))

    /**
     * De quoi poser la drop de [music] à l'oreille : son en mémoire ([MusicPcm]), analyse détectée (temps, drop
     * détectée) et drop déjà posée à la main.
     */
    suspend fun musicDropTool(music: Path): MusicDropTool {
        val analysis = runCatching { musicLibrary.analysis(ffmpeg, music) }.getOrNull() ?: MusicAnalyzer.analyze(ffmpeg, music)
        return MusicDropTool(music, MusicPcm.decode(ffmpeg, music), analysis, musicDropStore.dropOf(music))
    }

    /** Ressenti de chaque musique pour le rythme rapide (question après un montage, `app musique-ressenti`). */
    val musicFeelStore = MusicFeelStore(config.outputDir.resolve("sessions").resolve("music-feel.json"))

    /**
     * Réponse de l'utilisateur sur le rythme rapide de [music] après un montage ([hadFast] : il avait des plans
     * rapides) : retenue comme ressenti de la musique ([FeelVote.feel]), avec ses mesures pour l'apprentissage.
     */
    suspend fun rateMusic(music: Path, vote: FeelVote, hadFast: Boolean): FeelEntry? =
        musicFeelStore.record(music, vote.feel(hadFast), vote, featuresOf(music))

    /** Ressenti de [music] dit directement (`app musique-ressenti`) ; AUTO l'efface. */
    suspend fun setMusicFeel(music: Path, feel: MusicFeel): FeelEntry? =
        musicFeelStore.record(music, feel, features = if (feel == MusicFeel.AUTO) null else featuresOf(music))

    /** Ressentis gardés et modèle appris, pour `app musique-ressenti`. */
    fun musicFeels(): MusicFeelState {
        val stored = musicFeelStore.load()
        return MusicFeelState(musicFeelStore.file, stored.songs, MusicFeelLearner.learn(stored.songs))
    }

    /** Mesures de [music] (analyse gardée de la bibliothèque, faite au besoin), null si elle est inexploitable. */
    private suspend fun featuresOf(music: Path): MusicFeatures? =
        runCatching { musicLibrary.analysis(ffmpeg, music)?.features }.onFailure { log.warn { "Mesures de ${music.fileName} indisponibles : ${it.message}" } }.getOrNull()

    /**
     * Ce que l'utilisateur a montré de ses goûts sur ce rendu : la variante choisie face aux autres (critères de la note
     * de chacune), et ses corrections dans l'éditeur de plan. Enregistré même quand l'apprentissage est désactivé : le
     * jour où il l'active, ses choix passés comptent déjà.
     */
    fun recordTaste(pick: VariantPick?, planned: PlannedMontage, constraints: MontageConstraints, result: ExportResult) {
        val now = Instant.now().toString()
        val music = planned.plan.music.file.toString()
        if (pick != null) {
            val variants = planned.variantsFile?.variants?.map { it.score.criteria() }
                ?: planned.variants.map { MontageScorer.score(it).criteria() }
            if (variants.size >= 2 && pick.index - 1 in variants.indices) {
                tasteHistory.record(TasteChoice(now, planned.profile.id, music, pick.index - 1, variants, result.report.toString()))
            }
        }
        if (constraints.cuts.isNotEmpty()) cutHistory.record(ClipLengthLearner.record(planned.plan, planned.profile.id))
        if (constraints.pins.values.any { it is MontagePin.At }) pinHistory.record(PinLearner.record(planned.plan, planned.profile.id))
        if (constraints.anchors.isNotEmpty() || constraints.beatShifts.isNotEmpty()) {
            timingHistory.record(KillTimingLearner.record(planned.candidates, planned.plan, constraints, planned.profile.id, MusicFeelStore.keyOf(planned.plan.music.file), now))
        }
        // Un calage seul ne dit rien des groupes préférés : il ne compte pas comme correction pour GroupTasteLearner.
        if (constraints.excluded.isNotEmpty() || constraints.forced.isNotEmpty() || constraints.pins.isNotEmpty()) {
            tasteHistory.record(
                TasteEdit(
                    now, planned.profile.id, music,
                    excluded = constraints.excluded.map { it.toString() },
                    forced = constraints.forced.map { it.toString() },
                    pins = constraints.pins.entries.associate { (ref, pin) -> ref.toString() to (if (pin is MontagePin.At) KillRef.clock(pin.music) else "drop") },
                    report = result.report.toString(),
                    groups = GroupTasteLearner.record(planned.candidates, constraints),
                ),
            )
        }
    }

    /**
     * Goûts appris de l'historique ([TasteLearner]), et ce qu'ils changeraient au dernier choix : le classement des
     * variantes proposées avec les poids d'origine puis appris. Pour `app gouts`.
     */
    fun taste(history: TasteHistory = tasteHistory): TasteState {
        val stored = history.load()
        val learned = TasteLearner.learn(stored.choices)
        val last = stored.choices.lastOrNull()
        val layouts = layoutHistory.load()
        return TasteState(
            history.file, stored.choices.size, stored.edits.size, learned,
            enabledProfiles = profiles.all().filter { it.montage.learnTaste }.map { it.id },
            last = last,
            lastBefore = last?.variants?.map { MontageScorer.total(it, learned.base) },
            lastAfter = last?.variants?.map { MontageScorer.total(it, learned.weights) },
            allProfiles = profiles.all().map { it.id },
            groups = GroupTasteLearner.learn(stored.edits),
            timing = KillTimingLearner.learn(timingHistory.load().corrections),
            drops = musicDropStore.load().drops,
            learnedDrop = DropLearner.learn(dropExamples.load()),
            lengths = ClipLengthLearner.learn(cutHistory.load()),
            pins = PinLearner.learn(pinHistory.load()),
            layout = LayoutTasteLearner.learn(layouts),
            killsAdded = layouts.sumOf { it.added },
            killsRemoved = layouts.sumOf { it.removed },
            feels = musicFeelStore.load().songs,
        )
    }

    /** Poids appris donnés au scoreur quand le profil apprend les goûts et que l'historique a assez de choix. */
    fun withTaste(settings: MontageSettings): MontageSettings {
        if (!settings.learnTaste) return settings
        val choices = tasteHistory.load().choices
        val tasted = TasteLearner.applyTo(settings, choices)
        if (tasted.scoreWeights == null) log.info { "Goûts : ${choices.size} choix sur ${TasteLearner.MIN_CHOICES} nécessaires, poids d'origine" }
        else log.info { "Goûts appris sur ${choices.size} choix : ${tasted.scoreWeights}" }
        return tasted
    }

    /** Préférences de groupes apprises des corrections de l'éditeur, quand le profil apprend les goûts. */
    fun groupTaste(settings: MontageSettings): LearnedGroupTaste {
        if (!settings.learnTaste) return LearnedGroupTaste.NONE
        val learned = GroupTasteLearner.learn(tasteHistory.load().edits)
        if (!learned.active) log.info { "Goûts : ${learned.edits} corrections sur ${GroupTasteLearner.MIN_EDITS} nécessaires, pas de préférence de groupes" }
        return learned
    }
}
