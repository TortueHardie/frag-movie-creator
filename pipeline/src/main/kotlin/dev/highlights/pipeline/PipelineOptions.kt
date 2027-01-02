package dev.highlights.pipeline

import dev.highlights.core.model.CardAnimation
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.forReactions
import dev.highlights.core.model.ClipOrder
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.GameAudio
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.MontageOrder
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.MontageStyle
import dev.highlights.core.model.PlatformProfile
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.model.WhipPanEffect
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.session.Session
import dev.highlights.export.ExportResult
import dev.highlights.montage.FeelEntry
import dev.highlights.montage.LearnedLayout
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.LearnedPins
import dev.highlights.montage.LearnedLengths
import dev.highlights.montage.LearnedDrop
import dev.highlights.montage.StoredDrop
import dev.highlights.montage.MusicPcm
import dev.highlights.montage.SessionReactions
import dev.highlights.montage.LearnedFeel
import dev.highlights.montage.LearnedTaste
import dev.highlights.montage.LearnedGroupTaste
import dev.highlights.montage.TasteChoice
import dev.highlights.montage.MontageVariantsFile
import dev.highlights.montage.MontageVariants
import dev.highlights.montage.MontageVariantEntry
import dev.highlights.montage.LearnedTiming
import dev.highlights.montage.KillGroup
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MontagePlan
import dev.highlights.montage.ThumbnailStyle
import dev.highlights.montage.MontageReportMusic
import dev.highlights.montage.MusicAnalysis
import dev.highlights.montage.OneTaps
import java.nio.file.Path
import kotlin.time.Duration

data class AnalyzeOptions(
    val profileId: String? = null,
    val threshold: Double? = null,
    val target: SelectionTarget? = null,
    /** Construire les moments autour d'un type d'événement (ex. "kill") plutôt que du seuil. */
    val requiredEvent: String? = null,
    /** Dossier où écrire la session (sous-dossier sessions). null = outputDir de la config. */
    val outputDir: Path? = null,
    /** Reprendre l'analyse déjà faite d'une capture inchangée (voir [AnalysisLibrary]) ; false = tout recalculer. */
    val reuse: Boolean = true,
    /**
     * Si l'analyse est refaite : garder les choix faits sur la précédente (moments décochés, retouchés, ajoutés). D'office
     * avec [reuse], quand elle est seulement périmée ; une réanalyse demandée ([reuse] = false) repart de zéro.
     */
    val keepEdits: Boolean = false,
)

data class ExportOptions(
    val formats: List<OutputFormat>? = null,
    val outputDir: Path? = null,
    /** simple ou story (montage façon YouTube) ; null = réglage du profil. */
    val style: EditStyle? = null,
    /** Musique de fond du montage story ; null = réglage du profil. */
    val music: Path? = null,
    /** Plateforme visée (tiktok, shorts, reels, youtube…) : format, volume, débit, zone sûre et durée maximale. */
    val platform: String? = null,
    /** Cartes d'ouverture et de fin (`--intro` / `--no-intro`) ; null : réglage `intro.enabled`. */
    val intro: Boolean? = null,
    /** Réglages des cartes choisis dans l'application, à la place de ceux du profil et d'app.yaml. */
    val introSettings: IntroOutroSettings? = null,
    /** Animation des cartes (`--intro-animation`) ; null : celle des réglages. */
    val introAnimation: CardAnimation? = null,
    /** Ordre des moments ; null = ordre manuel si l'interface en a fixé un ([ClipOrder.MANUAL]), sinon celui du profil. */
    val order: ClipOrder? = null,
    /** Miniature de chaque vidéo, dans cet habillage ([Thumbnails]) ; null : pas de miniature. */
    val thumbnail: ThumbnailStyle? = null,
    /** Webcam en incrustation : un fichier, ou la recherche automatique ([Webcams]) ; null : pas de webcam. */
    val webcam: dev.highlights.core.model.WebcamChoice? = null,
    /** Décalage de la webcam réglé à la main ; null : celui du profil (`edit.webcam.offset`). */
    val webcamOffset: Duration? = null,
)

/** Surcharges ponctuelles des réglages de montage du profil (null = valeur du profil). */
data class MontageOptions(
    val formats: List<OutputFormat>? = null,
    val outputDir: Path? = null,
    val maxDuration: Duration? = null,
    /** Durée tirée du nombre de kills, la durée maximale n'étant qu'un plafond ; false : remplir la durée maximale. */
    val fitKills: Boolean? = null,
    val order: MontageOrder? = null,
    val hook: Boolean? = null,
    val effectDensity: EffectDensity? = null,
    val zoom: Boolean? = null,
    val flash: Boolean? = null,
    val flashEveryCut: Boolean? = null,
    /** Ouverture vitrine : passages calmes avant le premier kill (voir [dev.highlights.core.model.ShowcaseOpening]). */
    val showcase: Boolean? = null,
    /** Whip pan dans le sens du flick aux coupes qui en suivent ou en précèdent un. */
    val whip: Boolean? = null,
    /** Souffle (whoosh) sur les whip pans ; faux : whip pan muet. */
    val whoosh: Boolean? = null,
    /** Dossier de souffles qui remplace les souffles générés (voir `WhipPanEffect.sounds`). */
    val whooshDir: Path? = null,
    /** Couleurs boostées (vibrance, saturation, contraste) comme les kill montages de TikTok. */
    val boostColors: Boolean? = null,
    /** Flou de mouvement : traînées sur les mouvements rapides et flou radial sur les coupes franches. */
    val motionBlur: Boolean? = null,
    /** Raccords sur les animations du jeu (rechargement, sprint, sort…) qui reviennent d'un clip à l'autre. */
    val matchCut: Boolean? = null,
    /** Classement des kills selon leur round (mort juste après, ace, clutch) ; false : les morts sont ignorées. */
    val rounds: Boolean? = null,
    val slowMotion: Boolean? = null,
    val speedRamp: Boolean? = null,
    val text: Boolean? = null,
    /** Compteur de kills à l'écran ([KillCounterMode]) ; null : réglage du profil (désactivé par défaut). */
    val killCounter: dev.highlights.core.model.KillCounterMode? = null,
    /** Bandeau du score des rounds (`TextEffect.roundScore`) ; null : réglage du profil (désactivé par défaut). */
    val roundScore: Boolean? = null,
    /** Équilibre jeu / musique, de -1 (musique devant) à 1 (jeu devant). */
    val audioBalance: Double? = null,
    val gameAudio: GameAudio? = null,
    /** Sans les voix, le son du jeu seul ([dev.highlights.core.model.MontageAudio.muteVoices]) ; l'emporte sur [reactions]. */
    val muteVoices: Boolean? = null,
    /** Mettre en avant voix et rires (plans prolongés, micro monté, musique baissée dessous). */
    val reactions: Boolean? = null,
    /** Musique prise depuis son début, au lieu du passage le plus intense autour de la drop. null : réglage de chaque musique. */
    val musicFromStart: Boolean? = null,
    /**
     * Musiques d'une bibliothèque à prendre depuis leur début (choix retenu pour chacune dans l'application), quand
     * [musicFromStart] ne tranche pas pour toutes.
     */
    val fromStartMusics: Set<Path> = emptySet(),
    /** Plateforme visée : format, volume, débit, zone sûre, et la durée maximale devient un plafond de plus. */
    val platform: String? = null,
    /** Seulement ces moments (résultat d'une recherche, voir [MomentPick]) ; null : tous les kills des sessions. */
    val onlyKills: MomentPick? = null,
    /**
     * Montage « onetaps » : que les kills d'une balle à la tête, un plan très court chacun ([MontageSettings.forOneTaps]) ;
     * null : celui du style, sinon non.
     */
    val oneTaps: Boolean? = null,
    /**
     * Montage des morts du joueur ([MontageSettings.forFails]) : chaque mort ancre un plan, ralenti, image figée, petit
     * texte. Les morts « à terre » de Wardogs seulement avec `killStyle.downedAsDeath`. null ou false : montage kills.
     */
    val fails: Boolean? = null,
    /**
     * Montage des réactions du joueur au micro ([forReactions] : rires, cris, éclats de voix, quelle qu'en soit la cause),
     * micro devant, sous-titres. Demande une piste micro séparée. null ou false : montage kills.
     */
    val reactionMontage: Boolean? = null,
    /** Montage des réactions : false = aucun écart minimal entre deux réactions ([ReactionMontage.spacing] à 0) ; null : réglage du profil. */
    val reactionSpacing: Boolean? = null,
    /** Rythme rapide : un kill par temps de musique ([MontageSettings.forFast]) ; null : réglage du profil. */
    val fast: Boolean? = null,
    /** Cartes d'ouverture et de fin (`--intro` / `--no-intro`) ; null : réglage `intro.enabled`. */
    val intro: Boolean? = null,
    /** Réglages des cartes choisis dans l'application, à la place de ceux du profil et d'app.yaml. */
    val introSettings: IntroOutroSettings? = null,
    /** Animation des cartes (`--intro-animation`) ; null : celle des réglages. */
    val introAnimation: CardAnimation? = null,
    /** Kills à la capacité écartés ([MontageSettings.skipAbilityKills]) ; null : réglage du profil. */
    val skipAbilityKills: Boolean? = null,
    /** Rythme rapide sur les parties rapides de la musique ([dev.highlights.core.model.FastParts]) ; null : réglage du profil. */
    val fastParts: Boolean? = null,
    /** Kills posés d'après les pistes séparées du morceau ([dev.highlights.montage.SongPins]) ; null : réglage du profil. */
    val songPins: Boolean? = null,
    /** Style de montage ([dev.highlights.core.model.MontageStyle]) : remplit les réglages laissés à null ci-dessus. */
    val style: String? = null,
    /** Corrections de l'utilisateur sur le plan : kills exclus, groupes forcés ou épinglés (voir [MontageConstraints]). */
    val constraints: MontageConstraints = MontageConstraints.NONE,
    /** Rendre une des variantes proposées en aperçu ([HighlightPipeline.montagePreviews]) ; null : la mieux notée, sans aperçu. */
    val pick: VariantPick? = null,
    /** Miniature de chaque vidéo du rendu final, dans cet habillage ([Thumbnails]) ; jamais pour les aperçus ; null : aucune. */
    val thumbnail: ThumbnailStyle? = null,
    /** Webcam en incrustation : un fichier, ou la recherche automatique ([Webcams]) ; null : pas de webcam. */
    val webcam: dev.highlights.core.model.WebcamChoice? = null,
    /** Décalage de la webcam réglé à la main ; null : celui du profil (`edit.webcam.offset`). */
    val webcamOffset: Duration? = null,
)

/**
 * Variante choisie après les aperçus : [index] de 1 (la mieux notée) à n. [variantsFile] : fichier des variantes écrit
 * par les aperçus ; le montage recalculé doit avoir la même empreinte que l'aperçu regardé, et le choix y est rattaché.
 */
data class VariantPick(val index: Int, val variantsFile: Path? = null) {
    init {
        require(index >= 1) { "variante numérotée à partir de 1" }
    }
}

/** Aperçu d'une variante : la vidéo basse résolution, son rapport, les images de sa vignette animée. */
data class VariantPreview(val entry: MontageVariantEntry, val video: Path, val report: Path, val frames: List<Path>)

/**
 * État des goûts appris ([HighlightPipeline.taste]) : [file] l'historique, [choices] et [edits] ce qu'il contient,
 * [learned] les poids, [enabledProfiles] les profils qui s'en servent (`montage.learnTaste`). [last] : le dernier choix,
 * avec la note de chacune de ses variantes selon les poids d'origine ([lastBefore]) et appris ([lastAfter]).
 */
data class TasteState(
    val file: Path,
    val choices: Int,
    val edits: Int,
    val learned: LearnedTaste,
    val enabledProfiles: List<String>,
    val last: TasteChoice?,
    val lastBefore: List<Double>?,
    val lastAfter: List<Double>?,
    /** Tous les profils chargés, pour dire lesquels n'apprennent pas. */
    val allProfiles: List<String> = emptyList(),
    /** Préférences de groupes apprises des corrections de l'éditeur. */
    val groups: LearnedGroupTaste = LearnedGroupTaste.NONE,
    /** Décalages appris des calages à l'image (sources de détection, morceaux). */
    val timing: LearnedTiming = LearnedTiming.NONE,
    /** Drops posées à la main, une par morceau. */
    val drops: List<StoredDrop> = emptyList(),
    /** Ce qui a été appris des drops posées (écart régulier, choix de la drop réappris). */
    val learnedDrop: LearnedDrop = LearnedDrop.NONE,
    /** Longueurs de plan préférées avant et après le kill, apprises des coupes posées à la main. */
    val lengths: LearnedLengths = LearnedLengths.NONE,
    /** Où l'utilisateur pose ses kills dans la musique (écart au temps, accents). */
    val pins: LearnedPins = LearnedPins.NONE,
    /** Où l'utilisateur pose ses kills à l'étape 1 (écart au temps, accents, densité). */
    val layout: LearnedLayout = LearnedLayout.NONE,
    /** Kills ajoutés et retirés à la main dans ces montages, en tout. */
    val killsAdded: Int = 0,
    val killsRemoved: Int = 0,
    /** Rythme de chaque morceau, dit par l'utilisateur après un montage. */
    val feels: List<FeelEntry> = emptyList(),
)

/** Son de la capture autour d'un kill : [pcm] commence à [start] dans la capture. */
class KillAudio(val start: Duration, val pcm: MusicPcm)

/** Demi-fenêtre du son autour d'un kill : ±2 s, la montée et la suite du kill (le calage reste borné à ±1 s). */
val KILL_AUDIO_HALF: Duration = kotlin.time.Duration.parse("2s")

/** Outil de la drop d'un morceau : [pcm] pour l'écouter et dessiner sa forme d'onde, [detected] l'analyse sans drop posée, [byHand] celle posée. */
class MusicDropTool(val music: Path, val pcm: MusicPcm, val detected: MusicAnalysis, val byHand: Duration?) {
    val detectedDrop: Duration get() = detected.beatTime(detected.dropBeat)
}

/** Aperçus des variantes d'un montage et le fichier qui les décrit (à passer à [VariantPick]). */
data class MontagePreviews(
    val variantsFile: Path,
    val previews: List<VariantPreview>,
    /** Avertissements du lot (peu de kills trouvés…), une fois pour toutes les variantes, pas une par aperçu. */
    val notices: List<Message> = emptyList(),
)

/**
 * Montage kills planifié, pas encore rendu ([HighlightPipeline.planKillMontage]) : [plan] ce qui sera rendu ; [candidates]
 * tous les groupes de kills avant les corrections de l'utilisateur (ceux que le plan écarte compris), pour les montrer.
 */
class PlannedMontage internal constructor(
    val plan: MontagePlan,
    val candidates: List<KillGroup>,
    internal val choice: List<MontageReportMusic>,
    internal val profile: GameProfile,
    internal val platform: PlatformProfile?,
    /** Variantes proposées en aperçu ([MontageVariants.distinct]), finies comme [plan] ; [plan] seul sans aperçu. */
    internal val variants: List<MontagePlan> = listOf(plan),
    /** Fichier des variantes relu pour [MontageOptions.pick] ; null sans choix ou sans fichier. */
    internal val variantsFile: MontageVariantsFile? = null,
    /** Kills trouvés dans les parties (avant le tri des one taps et les corrections), pour l'avertissement [fewKills]. */
    val killsFound: Int = candidates.sumOf { it.kills.size },
    /** Montage des réactions : réactions trouvées par session ; vide ailleurs. */
    internal val reactions: List<SessionReactions> = emptyList(),
    /** Montage onetaps : avertissement quand il y a peu de one taps ([OneTaps.Selection.notice]). */
    val oneTapsNotice: Message? = null,
    /** Repères proposés pour l'étape 1 de « Montage sur la musique » (plan automatique) ; null avec des repères posés. */
    val proposal: MusicIntents? = null,
) {
    /**
     * Avertissement quand les parties n'ont presque pas de kills ([MontageSettings.minKills]) : le montage se fait,
     * mais c'est le plus souvent une détection en défaut, à vérifier. Pas pour une sélection faite à la main (recherche).
     */
    fun fewKills(options: MontageOptions): Message? = fewKillsNotice(killsFound, plan.settings.minKills, options.onlyKills != null || options.fails == true)

    companion object {
        /** Avertissement pour [found] kills trouvés quand il en faut [minKills] ; aucun sur une sélection à la main ([picked]). */
        fun fewKillsNotice(found: Int, minKills: Int, picked: Boolean): Message? =
            Message("notice.montage.fewKills", "count" to found).takeIf { !picked && found < minKills }
    }
}

/** [reused] : analyse reprise de la mémoire, sans recalcul. */
data class AnalysisOutcome(val session: Session, val sessionFile: Path, val profile: GameProfile, val reused: Boolean = false)

data class ProcessOutcome(val analysis: AnalysisOutcome, val export: ExportResult?)

/** Analyse de plusieurs captures pour un seul montage : une session par capture, dans l'ordre d'enregistrement. */
data class BatchOutcome(val analyses: List<AnalysisOutcome>, val export: ExportResult?) {
    val sessions: List<Session> get() = analyses.map { it.session }
}

/** Ressentis gardés ([file]) et modèle appris de leurs mesures, pour `app musique-ressenti`. */
data class MusicFeelState(val file: Path, val songs: List<FeelEntry>, val learned: LearnedFeel)
