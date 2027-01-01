package dev.highlights.ui

import dev.highlights.core.i18n.Message
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.GameAudio
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.model.aspectLabel
import dev.highlights.core.session.Session
import dev.highlights.export.ExportResult
import dev.highlights.core.config.YouTubePrivacy
import dev.highlights.core.model.PlatformProfile
import dev.highlights.core.model.SafeArea
import dev.highlights.core.serialization.toShortText
import dev.highlights.publish.UploadedVideo
import dev.highlights.publish.YouTubeMetadata
import dev.highlights.publish.YouTubeText
import java.nio.file.Path
import java.time.Instant
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class UiState(
    val config: ConfigStatus = ConfigStatus.Loading,
    /** Captures choisies, dans l'ordre d'enregistrement : plusieurs = un seul montage de toutes les parties. */
    val sources: List<SourceInfo> = emptyList(),
    val settings: SettingsState = SettingsState(),
    val job: JobState? = null,
    /** File des traitements lourds : en cours, en attente, finis (voir [JobQueue]). */
    val jobs: List<QueuedJob> = emptyList(),
    /** Fermeture demandée avec ce nombre de traitements en cours ou en attente : confirmation affichée. */
    val quitConfirm: Int? = null,
    val session: SessionState? = null,
    val lastExport: ExportResult? = null,
    /**
     * Ressenti retenu pour la musique d'un montage kills, par rapport du rendu : la réponse à la question du rythme
     * rapide sous le résultat ([MusicFeelQuestion]).
     */
    val musicFeels: Map<Path, dev.highlights.core.model.MusicFeel> = emptyMap(),
    val error: ErrorInfo? = null,
    val imagePreview: ImagePreview? = null,
    /** Segments dont l'extrait d'aperçu est en cours de génération. */
    val busyClips: Set<String> = emptySet(),
    val busyVerticalPreview: String? = null,
    /** Aperçu de la disposition de la webcam (null = fermé), et son calcul en cours. */
    val webcamPreview: WebcamPreviewState? = null,
    val busyWebcamPreview: Boolean = false,
    /** Fenêtre de réglage du montage kills (null = fermée). */
    val montage: MontageUiState? = null,
    /** Cartes d'ouverture et de fin (logo, pseudo, fond) ; [introCustom] : réglées dans l'application. */
    val introCards: dev.highlights.core.model.IntroOutroSettings = dev.highlights.core.model.IntroOutroSettings(),
    val introCustom: Boolean = false,
    /** Fenêtre de réglage des cartes (null = fermée). */
    val introDialog: IntroUiState? = null,
    /** Paquets de sous-titres téléchargeables ([SettingsView]) et question posée avant un export ([ModelsPromptDialog]). */
    val models: List<ModelPackUi> = emptyList(),
    val modelsPrompt: ModelsPrompt? = null,
    /** Fenêtre de publication sur YouTube (null = fermée). */
    val publish: PublishUiState? = null,
    /** Dernière vidéo mise en ligne. */
    val lastUpload: UploadedVideo? = null,
    /** Dernière musique choisie, proposée à la prochaine ouverture. */
    val lastMusic: Path? = null,
    /** Vue des statistiques, à la place des analyses enregistrées (null = fermée). */
    val stats: StatsState? = null,
    /** Écran des goûts appris (TasteView) ; null : fermé. */
    val taste: TasteUiState? = null,
    /** Écran « Nouveau jeu » ouvert (remplace la liste des analyses). */
    val newGame: NewGameState? = null,
    /** Vue de recherche de moments, à la place des analyses enregistrées (null = fermée). */
    val search: SearchState? = null,
    /** Analyses déjà faites, la plus récente d'abord. */
    val library: List<LibraryItem> = emptyList(),
    /** Analyses cochées dans la liste, à ouvrir ensemble pour un seul montage (fichiers de session). */
    val librarySelection: Set<Path> = emptySet(),
    /** Séances de clips dépliées dans la liste (fichier de session de leur premier clip, voir [LibraryRows]). */
    val openClipGroups: Set<Path> = emptySet(),
    /** Analyse à oublier, en attente de confirmation (null = pas de question). */
    val forget: LibraryItem? = null,
    /** Captures de la partie ouverte introuvables sur le disque, vues à l'ouverture ou à la dernière erreur. */
    val lostCaptures: Set<Path> = emptySet(),
    /** Ce que « Retrouver le fichier » vient de rattacher (null = rien à annoncer). */
    val relocation: RelocationDone? = null,
    val watch: WatchState = WatchState(),
    /** Nouvelle version proposée (null : à jour, ou pas encore vérifié). */
    val update: UpdateState? = null,
    /** L'installeur de la mise à jour attend que l'application se ferme. */
    val exitRequested: Boolean = false,
    /** Langue de l'interface (tag BCP 47) : la changer recompose tout l'écran dans la nouvelle langue. */
    val language: String = I18n.locale.toLanguageTag(),
    /** Fenêtre « Signaler un problème » (null = fermée). */
    val report: ReportUiState? = null,
    /** Plantage à proposer de signaler (exception non gérée, ou JVM tombée au lancement précédent). */
    val crash: CrashNotice? = null,
    /** Traitement retenu faute de mémoire disponible, en attente de la décision de l'utilisateur. */
    val memoryWarning: MemoryWarning? = null,
    /** Aperçus des variantes du montage kills, à regarder avant d'en rendre une (null = fermé). */
    val variants: VariantsUiState? = null,
    /** Lecteur intégré ouvert (null = fermé). */
    val player: dev.highlights.ui.player.PlayerUiState? = null,
    /** Écran « Vidéos » ouvert, vidéos du dossier de sortie (la plus récente d'abord) et celle montrée en grand (null : la dernière). */
    val videosOpen: Boolean = false,
    val madeVideos: List<dev.highlights.pipeline.MadeVideo> = emptyList(),
    val shownVideo: Path? = null,
    /** Séries de kills de toutes les parties dont la vidéo est là : images du mur des parties, écran des moments. */
    val streaks: List<dev.highlights.pipeline.FoundMoment> = emptyList(),
    /** Images des murs déjà extraites (voir [PicturesController]). */
    val pictures: Map<String, Path> = emptyMap(),
    /** Captures rangées à part (sans kill, ou sans vidéo) dépliées sous le mur des parties. */
    val asideOpen: Boolean = false,
    /** « Faire le ménage » : nombre d'analyses sans vidéo à oublier, en attente de confirmation (null = pas de question). */
    val tidy: Int? = null,
    /** Écran de premier lancement (FirstRunView), à la place de tout l'écran ; null : fermé. */
    val setup: SetupUiState? = null,
    /** Écran « Réglages » du menu de gauche, à la place du contenu ([SettingsView]). */
    val settingsOpen: Boolean = false,
    /** Parcours « Meilleurs moments » ouvert à cette étape ([MomentsFlowWindow]) ; null : fermé. */
    val moments: MomentsStep? = null,
) {
    /** Première capture : celle qui décide du profil détecté et du ratio d'origine. */
    val source: SourceInfo? get() = sources.firstOrNull()

    /** Écrans du menu fermés : revient au contenu (parties, ou partie ouverte). */
    fun withoutScreens(): UiState = copy(settingsOpen = false, stats = null, search = null, taste = null, videosOpen = false, newGame = null)

    val canAnalyze: Boolean get() = config is ConfigStatus.Ready && sources.isNotEmpty() && job == null
    val canExport: Boolean get() = session != null && job == null && session.enabledCount > 0 && (settings.formats.isNotEmpty() || settings.platform != null)

    /** Plateformes proposées (config chargée). */
    val platforms: List<PlatformInfo> get() = (config as? ConfigStatus.Ready)?.platforms.orEmpty()
    /** Préréglages d'export (`config/export-presets.yaml`), proposés en puces dans la barre d'export et la fenêtre de montage. */
    val presets: List<dev.highlights.core.model.ExportPreset> get() = (config as? ConfigStatus.Ready)?.presets.orEmpty()
}

sealed interface ConfigStatus {
    data object Loading : ConfigStatus
    data class Ready(
        val configFile: Path,
        val profilesDir: Path,
        val profiles: List<ProfileInfo>,
        val platforms: List<PlatformInfo> = emptyList(),
        val presets: List<dev.highlights.core.model.ExportPreset> = emptyList(),
    ) : ConfigStatus
    data class Failed(val message: String) : ConfigStatus
}

/** Profil proposé : [displayName] du YAML, remplacé par une traduction `profile.<id>` si les bundles en ont une. */
data class ProfileInfo(val id: String, val displayName: String) {
    val name: String get() = GameProfile.localizedName(id, displayName)
}

/** Plateforme visée à l'export : [id] (app.yaml), nom affiché et ce qu'elle impose. */
data class PlatformInfo(val id: String, val name: String, val format: OutputFormat, val profile: PlatformProfile? = null) {
    /** Ce qu'elle impose, en clair, dans la langue de l'interface. */
    fun summary(): String = profile?.let { p ->
        listOfNotNull(
            tr("ui.platform.format", "format" to p.format.label),
            p.maxDuration?.let { d -> tr("ui.platform.maxDuration", "duration" to d) },
            tr("ui.platform.loudness", "lufs" to I18n.decimal(p.loudnessLufs, 0)),
            tr("ui.platform.safeArea").takeIf { p.safeArea != SafeArea.NONE },
        ).joinToString(" · ")
    }.orEmpty()

    companion object {
        fun of(id: String, p: PlatformProfile) = PlatformInfo(id, p.name, p.format, p)
    }
}

/** [alreadyAnalyzed] : l'analyse de cette capture est en mémoire et sera reprise sans recalcul. */
data class SourceInfo(val path: Path, val media: MediaInfo, val detectedProfileId: String, val alreadyAnalyzed: Boolean = false)

/** Une analyse enregistrée, telle que la liste l'affiche. */
data class LibraryItem(
    val source: Path,
    val sessionFile: Path,
    val profileId: String,
    val analyzedAt: Instant,
    val recordedAt: Instant?,
    val duration: Duration,
    val events: Map<String, Int>,
    /** La vidéo est encore là (sinon l'analyse se rouvre, mais sans export ni aperçu). */
    val sourceExists: Boolean,
    /** Un clip plutôt qu'une partie ([dev.highlights.core.model.MediaInfo.isClip]) : rangé avec ceux de sa séance. */
    val clip: Boolean = false,
) {
    val kills: Int get() = events["kill"] ?: 0
    val playedAt: Instant get() = recordedAt ?: analyzedAt
}

/** Dossier où l'enregistreur dépose les parties : chaque nouvelle capture y est analysée en fond. */
data class WatchState(
    val folder: Path? = null,
    /** Capture en cours d'analyse en fond, et avancement. */
    val current: Path? = null,
    val fraction: Double = 0.0,
    val pending: List<Path> = emptyList(),
    /** Analyses faites en fond et pas encore ouvertes (fichiers de session). */
    val fresh: Set<Path> = emptySet(),
    val lastError: String? = null,
    /** Montage automatique des soirées finies (voir [EveningAuto]) et texte du champ de délai. */
    val evenings: EveningAuto = EveningAuto(),
    val eveningDelayText: String = I18n.duration(EveningAuto.DEFAULT_DELAY),
    /** Soirée en cours de montage (« Soirée du 16/11 ») et avancement. */
    val montaging: String? = null,
    val montageFraction: Double = 0.0,
    /** Dernier montage de soirée fait : ce que dit la notification, et la vidéo. */
    val lastEvening: EveningReady? = null,
    /** Montage de soirée impossible (pas de dossier de musiques, échec) : dit dans la carte du dossier surveillé. */
    val eveningProblem: String? = null,
    /** Styles proposés pour le montage de soirée ([dev.highlights.core.model.MontageStyles]), et celui par défaut du fichier. */
    val eveningStyles: dev.highlights.core.model.MontageStyles = dev.highlights.core.model.MontageStyles.NONE,
)

data class EveningReady(val text: String, val video: Path?)

enum class TargetMode { DURATION, TOP_N, ALL }

/** Quels moments construire : les meilleurs (score) ou un moment par kill détecté. */
enum class MomentMode(val requiredEvent: String?) { BEST(null), KILLS("kill") }

data class SettingsState(
    /** null = profil détecté automatiquement d'après le chemin. */
    val profileId: String? = null,
    val formats: Set<OutputFormat> = setOf(OutputFormat.SOURCE),
    /** story : montage façon YouTube (jump cuts, accroche, effets) ; simple : moments bout à bout. */
    val style: EditStyle = EditStyle.STORY,
    val momentMode: MomentMode = MomentMode.BEST,
    val targetMode: TargetMode = TargetMode.DURATION,
    val durationText: String = I18n.duration(60.seconds),
    val topNText: String = "8",
    val threshold: Double = 0.6,
    val outputDir: Path? = null,
    /** Plateforme visée (id) : impose le format et adapte volume, débit, textes ; null : les formats cochés. */
    val platform: String? = null,
    /** Préréglage d'export choisi (voir [choosePreset]) ; null : « Personnalisé ». */
    val preset: String? = null,
    /** Réglages changés à la main sous le préréglage ([PresetKnob]) : un changement de préréglage ne les touche plus. */
    val presetTouched: Set<String> = emptySet(),
    /** Miniature YouTube écrite à côté de chaque vidéo. */
    val thumbnail: Boolean = true,
    /** Webcam en incrustation, pour l'export et le montage kills ([WebcamSection]). */
    val webcam: WebcamUiState = WebcamUiState(),
) {
    val targetDuration: Duration? get() = I18n.parseDuration(durationText)?.takeIf { it.isPositive() }
    val topN: Int? get() = topNText.trim().toIntOrNull()?.takeIf { it > 0 }

    /** Cible de sélection, ou null si le champ actif est invalide. */
    val target: SelectionTarget?
        get() = when (targetMode) {
            TargetMode.DURATION -> targetDuration?.let { SelectionTarget(totalDuration = it) }
            TargetMode.TOP_N -> topN?.let { SelectionTarget(topN = it) }
            TargetMode.ALL -> SelectionTarget(all = true)
        }

    /** Formats dans un ordre stable (source, 16:9, 9:16). */
    val orderedFormats: List<OutputFormat> get() = OutputFormat.entries.filter { it in formats }
}

data class JobState(
    val title: String,
    val fraction: Double = 0.0,
    val stage: String = "",
    val elapsed: Duration = Duration.ZERO,
    val eta: Duration? = null,
    val cancellable: Boolean = true,
    /** Traitement bloquant de la file qu'il représente (null : traitement immédiat, hors file). */
    val queueId: Long? = null,
)

/** Analyse d'une capture et fichier où elle est enregistrée. */
data class SessionEntry(val session: Session, val file: Path)

/**
 * Un moment de la liste : [key] l'identifie parmi toutes les captures (les identifiants h001… recommencent à chaque
 * capture), [entry] est l'index de sa capture dans [SessionState.entries].
 */
data class Segment(val key: String, val entry: Int, val highlight: Highlight)

data class SessionState(
    /** Une analyse par capture, dans l'ordre d'enregistrement. */
    val entries: List<SessionEntry>,
    /** Clé du segment sélectionné (voir [Segment.key]). */
    val selectedId: String? = null,
    /** Vignettes par capture et instant du pic, pour survivre au recalcul des identifiants. */
    val thumbnails: Map<String, Path> = emptyMap(),
    /** Le profil choisi a changé depuis l'analyse. */
    val profileChanged: Boolean = false,
    /** Séries de kills de ces parties ; null tant qu'elles ne sont pas formées. */
    val streaks: List<dev.highlights.pipeline.FoundMoment>? = null,
) {
    constructor(session: Session, file: Path, selectedId: String? = null) : this(listOf(SessionEntry(session, file)), selectedId)

    val sessions: List<Session> get() = entries.map { it.session }
    val multiple: Boolean get() = entries.size > 1

    /** Tous les moments, capture par capture : l'ordre du montage chronologique. */
    val segments: List<Segment>
        get() = entries.flatMapIndexed { i, e -> e.session.highlights.map { Segment(keyOf(i, it), i, it) } }
    val highlights: List<Highlight> get() = sessions.flatMap { it.highlights }
    val enabledCount: Int get() = highlights.count { it.enabled }
    val enabledDuration: Duration get() = highlights.filter { it.enabled }.fold(Duration.ZERO) { acc, h -> acc + h.range.length }
    val selected: Segment? get() = segments.firstOrNull { it.key == selectedId }

    /** Capture dont la courbe est affichée : celle du segment sélectionné, sinon la première. */
    val shownEntry: Int get() = selected?.entry ?: 0

    fun thumbnailOf(segment: Segment): Path? = thumbnails[thumbnailKey(segment.entry, segment.highlight)]

    /** Clé d'un moment : son identifiant seul avec une capture, préfixé du numéro de la capture avec plusieurs. */
    fun keyOf(entry: Int, h: Highlight): String = if (multiple) "${entry + 1}-${h.id}" else h.id

    /** Nombre d'événements détectés dans les parties, par type. */
    val eventCounts: Map<String, Int> get() = sessions.flatMap { it.timeline.events }.groupingBy { it.kind }.eachCount()

    companion object {
        fun thumbnailKey(entry: Int, h: Highlight): String = "$entry@${h.peak.inWholeMilliseconds}"
    }
}

/**
 * Boîte d'erreur : textes déjà traduits au moment de l'erreur. [lost] : analyses (fichiers de session) dont l'erreur
 * vient de la capture introuvable ; la boîte propose alors de la retrouver.
 */
data class ErrorInfo(val title: String, val message: String, val details: List<String> = emptyList(), val lost: List<Path> = emptyList())

/** Une rubrique du rapport de problème, telle que le résumé l'affiche avant l'enregistrement. */
data class ReportItem(val part: dev.highlights.pipeline.ProblemReport.Part, val files: List<String>, val size: Long) {
    val label: String get() = tr("ui.report.part.${part.name.lowercase()}")
}

/**
 * Rapport de problème : [loading] pendant la collecte (diagnostic FFmpeg compris, quelques secondes), puis le résumé
 * [items] ; [saved] une fois le ZIP enregistré, [issueUrl] = ticket GitHub prérempli. [context] : erreur ou plantage
 * d'où vient le signalement (titre du ticket).
 */
data class ReportUiState(
    val loading: Boolean = true,
    val items: List<ReportItem> = emptyList(),
    val context: String? = null,
    val saved: Path? = null,
    val issueUrl: String? = null,
    val failed: String? = null,
) {
    val totalSize: Long get() = items.sumOf { it.size }
}

/** [task] n'a pas été lancé : [available] octets de mémoire libres pour environ [needed] nécessaires. */
data class MemoryWarning(val task: String, val available: Long, val needed: Long)

data class ImagePreview(val path: Path, val title: String, val highlightId: String, val version: Long = System.nanoTime())

fun formatLabel(format: OutputFormat, media: MediaInfo?): String = when (format) {
    OutputFormat.SOURCE -> media?.video?.let { tr("format.source.withRatio", "ratio" to aspectLabel(it.width, it.height)) } ?: tr("format.source")
    OutputFormat.LANDSCAPE -> tr("format.landscape")
    OutputFormat.VERTICAL -> tr("format.vertical")
}

/** Taille de fichier : « 4,9 Go » en français, « 4.9 GB » en anglais (unités `unit.*`). */
fun formatBytes(bytes: Long): String = when {
    bytes >= 1L shl 30 -> tr("unit.gb", "value" to I18n.fixed(bytes / (1L shl 30).toDouble(), 1))
    bytes >= 1L shl 20 -> tr("unit.mb", "value" to (bytes / (1L shl 20).toDouble()).roundToInt())
    else -> tr("unit.kb", "value" to bytes / 1024)
}

/**
 * « 2 kills · 1 assist » : types connus traduits (`event.<type>`, au pluriel). Les autres sont des repères internes des
 * détecteurs (« enemy-death », « ally-run-it-back », « round-start »), qui ne disent rien au joueur : pas affichés.
 */
fun eventsLabel(events: Map<String, Int>): String = events.entries
    .sortedBy { listOf("kill", "headshot", "assist", "revive", "death", "downed", "laughter", "shout", "feed-kill", "hud-shot", "shot").indexOf(it.key).let { i -> if (i < 0) 99 else i } }
    .mapNotNull { (kind, n) -> I18n.textOrNull("event.$kind", mapOf("count" to n)) }.joinToString(" · ")

data class MontageUiState(
    val music: Path? = null,
    /** Choisir la musique dans [musicLibrary] : celle sur laquelle le montage est le mieux noté. */
    val useLibrary: Boolean = false,
    /** Dossier de musiques ; retenu d'un montage à l'autre (voir [MusicPrefs]). */
    val musicLibrary: Path? = null,
    /** Musique prise depuis son début ; retenu pour chaque musique (voir [MusicPrefs]). */
    val musicFromStart: Boolean = false,
    /** Kills posés sur la batterie, la voix, la mélodie et les drops du morceau ; sans effet sans le modèle téléchargé. */
    val songPins: Boolean = true,
    val maxDurationText: String = I18n.duration(60.seconds),
    /** Durée tirée du nombre de kills, la durée maximale restant un plafond. */
    val fitKills: Boolean = true,
    val formats: Set<OutputFormat> = setOf(OutputFormat.VERTICAL, OutputFormat.SOURCE),
    /** Plateforme visée : impose le format, et sa durée maximale devient un plafond. */
    val platform: String? = null,
    /** Préréglage d'export choisi (voir [choosePreset]) ; null : « Personnalisé ». */
    val preset: String? = null,
    /** Réglages changés à la main sous le préréglage ([PresetKnob]). */
    val presetTouched: Set<String> = emptySet(),
    /** Miniature YouTube écrite à côté de chaque vidéo du rendu final. */
    val thumbnail: Boolean = true,
    /** Habillage de la miniature (étape 5 du parcours). */
    val thumbnailStyle: dev.highlights.montage.ThumbnailStyle = dev.highlights.montage.ThumbnailStyle.DEFAULT,
    /** Étape du parcours ([MontageStep]) et la plus loin atteinte (le fil d'Ariane y mène). */
    val step: MontageStep = MontageStep.WHAT,
    val reached: Int = 0,
    /** Nom du jeu des parties ouvertes, pour l'en-tête. */
    val gameName: String = "",
    /** Kills des parties ouvertes et leurs vignettes (panneau « Votre montage »). */
    val flowKills: List<FlowKill> = emptyList(),
    val flowThumbs: Map<String, Path> = emptyMap(),
    /** Le morceau choisi, lu pour l'aperçu ; null : pas encore (ou un dossier). */
    val song: FlowSong? = null,
    /** Un réglage qui change le plan a bougé depuis le dernier plan : l'aperçu le refait. */
    val planDirty: Boolean = false,
    /** Seulement ces moments (choisis dans la recherche) ; null : tous les kills des parties ouvertes. */
    val pick: dev.highlights.pipeline.MomentPick? = null,
    val density: EffectDensity = EffectDensity.BALANCED,
    val zoom: Boolean = true,
    val flash: Boolean = true,
    /** Souffle sur les whip pans (sans whip pan, rien à faire sonner). */
    val whoosh: Boolean = false,
    /** Couleurs boostées (vibrance, saturation, contraste), comme les kill montages de TikTok. */
    val boostColors: Boolean = true,
    /** Flou de mouvement : traînées sur les mouvements rapides, flou radial sur les coupes. */
    val motionBlur: Boolean = true,
    /** Coupes déplacées de quelques images pour raccorder sur une animation qui revient (rechargement, sort…). */
    val matchCut: Boolean = true,
    /** Kills classés selon leur round : mort juste après, ace, clutch (captures avec les morts d'Outplayed). */
    val rounds: Boolean = true,
    val text: Boolean = true,
    /** Compteur de kills à l'écran : aucun, par plan ou cumulé (voir [dev.highlights.core.model.KillCounterMode]). */
    val killCounter: dev.highlights.core.model.KillCounterMode = dev.highlights.core.model.KillCounterMode.OFF,
    /** Bandeau du score des rounds ([dev.highlights.core.model.TextEffect.roundScore]). */
    val roundScore: Boolean = false,
    /** Le profil lit le score des rounds (détecteur `round-score`) : sinon la case ne servirait à rien. */
    val roundScoreKnown: Boolean = false,
    /** Équilibre jeu / musique, de -1 (musique devant) à 1 (jeu devant). */
    val balance: Double = 0.0,
    val gameAudio: GameAudio = GameAudio.FULL,
    /** Sans les voix (micro, chat vocal) : le son du jeu seul. S'exclut avec [reactions]. */
    val muteVoices: Boolean = false,
    /** Voix et rires mis en avant ; sinon le micro reste au niveau du jeu et l'écran décide seul. */
    val reactions: Boolean = false,
    /** Montage « onetaps » : que les kills d'une balle à la tête, un plan très court chacun. */
    val oneTaps: Boolean = false,
    /** Montage des réactions au micro (rires, cris), micro devant, sous-titres, à la place des kills. */
    val reactionMontage: Boolean = false,
    /** Montage des réactions : écart minimal entre deux réactions (réglage du profil) ; décoché : aucun. */
    val reactionSpacing: Boolean = true,
    /** Kills à la capacité écartés (aucune balle au compteur de munitions), réglage du profil au départ. */
    val skipAbilityKills: Boolean = false,
    /** Le profil lit le compteur de munitions : sans lui, la case [skipAbilityKills] ne ferait rien et n'est pas montrée. */
    val abilityKillsKnown: Boolean = false,
    /** Style de montage choisi (voir [chooseStyle]) ; null : réglages du profil seuls. */
    val style: String? = null,
    /** Styles proposés (`config/montage-styles.yaml`). */
    val styles: List<dev.highlights.core.model.MontageStyle> = emptyList(),
    /** Cases telles que le profil les règle, sur lesquelles un style se pose. */
    val profileKnobs: StyleKnobs = StyleKnobs(),
    /** Cases modifiées à la main ([StyleKnobs]) : un changement de style ne les touche plus. */
    val touched: Set<String> = emptySet(),
    /** Réglages détaillés dépliés (« Avancé »). */
    val advanced: Boolean = false,
    /** Corrections de l'utilisateur sur le plan (kills écartés, groupes forcés ou épinglés), posées dans la frise. */
    val constraints: dev.highlights.montage.MontageConstraints = dev.highlights.montage.MontageConstraints.NONE,
    /** Frise du plan ouverte (voir [MontagePlanState]) ; null : fermée. */
    val plan: MontagePlanState? = null,
    /** « Montage sur la musique » ouvert ([MusicEditorUi], partage [plan]) ; null : fermé. */
    val editor: MusicEditorUi? = null,
    /** Montage des réactions ([reactionMontage]) : étape de son parcours, réactions trouvées, et celles cochées ([withChosen]). */
    val reactionStep: ReactionStep = ReactionStep.WHAT,
    val found: ReactionsUi? = null,
    val chosen: Set<String> = emptySet(),
    /** Vidéo des réactions : best-of des réactions ou partie entière sans ses temps morts. */
    val reactionCut: dev.highlights.pipeline.ReactionCut = dev.highlights.pipeline.ReactionCut.BEST_OF,
    /** Vidéo des réactions : musique de fond ([music]) ; faux, le son de la partie seul (par défaut). */
    val reactionMusic: Boolean = false,
    /** Vidéo des réactions : ce qu'elle donnera (étape d'aperçu). */
    val reactionPlan: ReactionPlanUi? = null,
) {
    val maxDuration: Duration? get() = I18n.parseDuration(maxDurationText)?.takeIf { it.isPositive() }
    /** Musique ou dossier de musiques passé au montage, selon le mode. */
    val musicSource: Path? get() = if (useLibrary) musicLibrary else music
    val canCreate: Boolean get() = musicSource != null && maxDuration != null && (formats.isNotEmpty() || platform != null)
}

/**
 * Publication d'une vidéo sur YouTube : chaque champ part de ce que propose [YouTubeText] et se modifie. [api] : envoi
 * direct par l'API ; sinon envoi manuel assisté (textes à copier, page d'envoi de YouTube ouverte). [configured] :
 * identifiant OAuth trouvé ; [connected] : compte déjà connecté (sinon connexion au premier envoi).
 */
data class PublishUiState(
    val video: Path,
    val api: Boolean = false,
    val loading: Boolean = true,
    val configured: Boolean = true,
    val connected: Boolean = false,
    val title: String = "",
    val description: String = "",
    val tagsText: String = "",
    val privacy: YouTubePrivacy = YouTubePrivacy.PRIVATE,
    val categoryText: String = "20",
    val language: String = YouTubeText.language(dev.highlights.core.config.YouTubeSettings()),
    val madeForKids: Boolean = false,
    val notify: Boolean = true,
    /** Mise en ligne programmée, heure locale ; vide : tout de suite. */
    val publishAtText: String = "",
    /** Texte proposé, pour y revenir. */
    val suggested: YouTubeMetadata? = null,
    /** Miniature écrite à côté de la vidéo (`<nom>_miniature.png`) ; null : pas encore faite. */
    val thumbnail: Path? = null,
    /** Miniature en cours de création. */
    val thumbnailBusy: Boolean = false,
) {
    val tags: List<String> get() = tagsText.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val publishAt: Instant? get() = publishAtText.takeIf { it.isNotBlank() }?.let(YouTubeText::parseSchedule)
    private val scheduleInvalid: Boolean get() = publishAtText.isNotBlank() && publishAt == null

    fun metadata() = YouTubeMetadata(
        title = title.trim(),
        description = description.trim(),
        tags = tags,
        privacy = privacy,
        categoryId = categoryText.trim(),
        madeForKids = madeForKids,
        language = language.trim().ifEmpty { YouTubeText.language(dev.highlights.core.config.YouTubeSettings()) },
        publishAt = publishAt,
        notifySubscribers = notify,
    )

    val problems: List<Message>
        get() = if (scheduleInvalid) listOf(Message("youtube.problem.scheduleUnreadable")) else metadata().problems()

    val canPublish: Boolean get() = api && !loading && configured && problems.isEmpty()

    /** Champs remplis avec le texte proposé (à l'ouverture, ou pour y revenir). */
    fun withSuggestion(m: YouTubeMetadata) = copy(
        loading = false,
        title = m.title,
        description = m.description,
        tagsText = m.tags.joinToString(", "),
        privacy = m.privacy,
        categoryText = m.categoryId,
        language = m.language,
        madeForKids = m.madeForKids,
        notify = m.notifySubscribers,
        suggested = m,
    )
}
