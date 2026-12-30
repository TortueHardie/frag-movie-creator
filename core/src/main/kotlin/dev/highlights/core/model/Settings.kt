package dev.highlights.core.model

import dev.highlights.core.serialization.SerialDuration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
data class SelectionPolicy(
    /** Score fusionné minimal pour qu'une fenêtre soit candidate. */
    val threshold: Double = 0.55,
    /** Deux groupes de fenêtres séparés de moins que ça sont fusionnés. */
    val mergeGap: SerialDuration = 4.seconds,
    val preRoll: SerialDuration = 3.seconds,
    val postRoll: SerialDuration = 2.seconds,
    val minClip: SerialDuration = 4.seconds,
    val maxClip: SerialDuration = 20.seconds,
    val target: SelectionTarget = SelectionTarget(totalDuration = 60.seconds),
    /** Si renseigné (ex. "kill"), les moments sont construits autour de ces événements et le seuil est ignoré. */
    val requiredEvent: String? = null,
    /** Types de segments à ne jamais couper (ex. speech, laughter) : le moment est étendu jusqu'à leur fin. */
    val keepWhole: List<String> = emptyList(),
    /** Extension maximale ajoutée de chaque côté pour ne pas couper un segment. */
    val maxExtension: SerialDuration = 8.seconds,
    /**
     * Bonus de classement d'un moment suivi d'une réaction : un rire compte plein, un cri 70 %, une phrase 30 %. À
     * score égal, un moment qui raconte quelque chose (action puis réaction) passe devant un moment muet. La réaction
     * est aussi gardée en entier dans le moment (dans la limite de [maxExtension]). 0 désactive la règle.
     */
    val reactionBonus: Double = 0.15,
    /** Délai après le pic dans lequel une réaction lui est attribuée. */
    val reactionWindow: SerialDuration = 4.seconds,
) {
    init {
        require(threshold in 0.0..1.0) { "threshold doit être dans [0, 1]" }
        require(minClip <= maxClip) { "minClip ($minClip) > maxClip ($maxClip)" }
    }
}

/** Exactement un des trois : topN, totalDuration ou all. */
@Serializable
data class SelectionTarget(val topN: Int? = null, val totalDuration: SerialDuration? = null, val all: Boolean = false) {
    init {
        require(listOf(topN != null, totalDuration != null, all).count { it } == 1) { "target : renseigner exactement un de topN, totalDuration ou all" }
        require(topN == null || topN > 0) { "target.topN doit être > 0" }
    }
}

@Serializable
data class EditSettings(
    /** simple : les moments bout à bout ; story : montage façon vidéo YouTube (voir [StorySettings]). */
    val style: EditStyle = EditStyle.SIMPLE,
    val story: StorySettings = StorySettings(),
    val order: ClipOrder = ClipOrder.CHRONOLOGICAL,
    val transition: TransitionSettings = TransitionSettings(),
    /** Cible de normalisation loudnorm en LUFS. null = pas de normalisation. */
    val loudnessLufs: Double? = -14.0,
    /**
     * Son gardé dans le montage : mix (tout le son, sans doubler une piste qui contient déjà les autres), all, game
     * ou mic. Les pistes sont retrouvées par leur rôle, donc le réglage vaut pour toutes les captures.
     */
    val audio: AudioSelection = AudioSelection.MIX,
    /** Pistes audio (0:a:N) imposées, si la capture sort de l'ordinaire. null = [audio] décide. */
    val audioStreams: List<Int>? = null,
    val formats: List<OutputFormat> = listOf(OutputFormat.SOURCE),
    /**
     * Hauteur de sortie du format "source" : la largeur suit le ratio de la capture (3440x1440 → 2580x1080).
     * Plafonnée par celle de la capture, pour ne jamais agrandir un enregistrement plus petit.
     */
    val sourceHeight: Int = 1080,
    val landscape: FrameSize = FrameSize(1920, 1080),
    val vertical: VerticalSettings = VerticalSettings(),
    val grade: GradeSettings = GradeSettings(),
    val fps: Int = 60,
    /** Marges recouvertes par l'interface de la plateforme visée : les textes du montage restent en dehors. */
    val safeArea: SafeArea = SafeArea.NONE,
    /** Plafond du débit vidéo (ex. 16M) ; null : celui de l'encodeur. */
    val maxBitrate: String? = null,
    /**
     * Cartes d'ouverture et de fin, chemins déjà résolus : posées par le pipeline (profil `intro:` ou app.yaml), jamais
     * lues dans `edit:` d'un profil.
     */
    @Transient val intro: IntroOutroSettings? = null,
    /** Clip « meilleur moment » d'un seul moment en 9:16 (voir [ClipSettings]). */
    val clip: ClipSettings = ClipSettings(),
    /** Webcam en incrustation (bandeau du 9:16, coin du 16:9), voir [WebcamSettings]. */
    val webcam: WebcamSettings = WebcamSettings(),
) {
    init {
        require(sourceHeight > 0 && sourceHeight % 2 == 0) { "sourceHeight doit être pair et > 0" }
    }

    /** Pistes (0:a:N) à mélanger pour ce montage, sur une capture dont les rôles sont [tracks], pour un plan pris vers [at]. */
    fun audioIndices(tracks: AudioTracks, at: Duration? = null): List<Int> {
        fun indexOf(role: AudioRole) = if (at == null) tracks.indexOf(role) else tracks.indexOf(role, at)
        val available = tracks.streams.map { it.audioIndex }
        audioStreams?.filter { it in available }?.ifEmpty { null }?.let { return it }
        return when (audio) {
            AudioSelection.MIX -> tracks.mixIndices()
            AudioSelection.ALL -> available
            AudioSelection.GAME -> listOfNotNull(indexOf(AudioRole.GAME)).ifEmpty { available }
            AudioSelection.MIC -> listOfNotNull(indexOf(AudioRole.MIC))
        }
    }
}

/** Son gardé dans un montage. */
@Serializable
enum class AudioSelection {
    /** Tout le son de la capture, sans doubler une piste qui contient déjà les autres. */
    @SerialName("mix") MIX,

    /** Toutes les pistes mélangées, même redondantes. */
    @SerialName("all") ALL,

    @SerialName("game") GAME,

    @SerialName("mic") MIC,
}

/**
 * Étalonnage appliqué à l'image, avant les effets du montage : il unifie des captures venues de sessions, de réglages
 * ou de jeux différents. Rien n'est appliqué tant que tout est à sa valeur neutre.
 */
@Serializable
data class GradeSettings(
    /** Table de correspondance .cube (ou .3dl) appliquée à l'image. Chemin relatif au fichier de configuration. */
    val lut: String? = null,
    /** Saturation (1 = inchangée). */
    val saturation: Double = 1.0,
    /** Contraste (1 = inchangé). */
    val contrast: Double = 1.0,
    /** Assombrissement des bords, 0 (aucun) à 1 (marqué) : ramène le regard au centre de l'image. */
    val vignette: Double = 0.0,
    /**
     * Vibrance, -2 à 2 (0 = inchangée) : renforce surtout les couleurs encore ternes, sans brûler celles qui sont déjà
     * vives (le rouge d'un skin, l'orange d'un mur au soleil), là où [saturation] pousse tout d'un même facteur.
     */
    val vibrance: Double = 0.0,
    /** Luminosité ajoutée, -1 à 1 (0 = inchangée) ; un peu en dessous de zéro, les noirs deviennent francs. */
    val brightness: Double = 0.0,
    /** Tons moyens (1 = inchangés), plus clairs au-dessus de 1 : ni les blancs ni les noirs ne bougent, au contraire de [brightness]. */
    val gamma: Double = 1.0,
) {
    init {
        require(saturation in 0.0..3.0) { "grade.saturation doit être entre 0 et 3" }
        require(contrast in 0.0..3.0) { "grade.contrast doit être entre 0 et 3" }
        require(vignette in 0.0..1.0) { "grade.vignette doit être entre 0 et 1" }
        require(vibrance in -2.0..2.0) { "grade.vibrance doit être entre -2 et 2" }
        require(brightness in -1.0..1.0) { "grade.brightness doit être entre -1 et 1" }
        require(gamma in 0.1..10.0) { "grade.gamma doit être entre 0,1 et 10" }
    }

    /** Vrai si l'étalonnage laisse l'image telle quelle. */
    val isNeutral: Boolean
        get() = lut == null && saturation == 1.0 && contrast == 1.0 && vignette == 0.0 && vibrance == 0.0 && brightness == 0.0 && gamma == 1.0
}

@Serializable
enum class ClipOrder {
    @SerialName("chronological") CHRONOLOGICAL,
    @SerialName("score") SCORE,
    /** Rang choisi dans l'interface ([Highlight.order]) ; les moments sans rang suivent, dans l'ordre chronologique. */
    @SerialName("manual") MANUAL,
}

@Serializable
data class TransitionSettings(
    val type: TransitionType = TransitionType.FADE,
    val duration: SerialDuration = 300.milliseconds,
)

@Serializable
enum class TransitionType {
    @SerialName("cut") CUT,
    @SerialName("fade") FADE,
}

@Serializable
enum class OutputFormat(val fileSuffix: String, val label: String) {
    /** Ratio de la capture conservé (21:9 pour un écran ultrawide) : fichier principal, sans suffixe. */
    @SerialName("source") SOURCE("", "source"),
    /** 16:9 avec bandes noires si la source n'est pas en 16:9. */
    @SerialName("16:9") LANDSCAPE("_16x9", "16:9"),
    @SerialName("9:16") VERTICAL("_9x16", "9:16"),
    ;

    companion object {
        fun parse(text: String): OutputFormat? = when (text.trim().lowercase()) {
            "source", "natif", "native" -> SOURCE
            else -> entries.firstOrNull { it.label == text.trim() }
        }
    }
}

@Serializable
data class FrameSize(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) { "dimensions paires > 0 attendues : ${width}x$height" }
    }
}

@Serializable
data class VerticalSettings(
    val size: FrameSize = FrameSize(1080, 1920),
    /** Zone source (coordonnées normalisées 0..1) autour de laquelle recadrer. null = centre. */
    val cropRegion: CropRegion? = null,
    /** Éléments d'interface découpés hors du recadrage et replacés par-dessus (« crop and replace »). */
    val hud: List<HudOverlay> = emptyList(),
    /**
     * Résolution de la capture sur laquelle [cropRegion] et [hud] ont été mesurés (ex. 3440x1440). Renseignée, les
     * zones sont converties au format de la capture traitée : un réglage fait en 21:9 vaut alors aussi en 16:9.
     */
    val reference: FrameSize? = null,
    /**
     * Hauteur dans la capture (0 = haut, 1 = bas) vers laquelle zooment le punch-in et le zoom d'approche en 9:16 ;
     * null = le réticule (centre de la capture). Un point sous le réticule garde l'icône du kill (sous lui) dans
     * l'image au zoom le plus fort ; le réticule remonte un peu pendant le zoom.
     */
    val zoomFocus: Double? = null,
)

/**
 * Un élément du HUD : [source] est la zone dans la capture (normalisée 0..1),
 * [target] sa position dans l'image verticale (coin haut-gauche et largeur normalisés ; la hauteur suit le ratio de la zone).
 */
@Serializable
data class HudOverlay(
    val name: String,
    val source: CropRegion,
    val target: OverlayTarget,
    val enabled: Boolean = true,
    /** Bord auquel l'élément est accroché à l'écran, pour la conversion vers un autre format (voir [ScreenGeometry]). */
    val anchor: RegionAnchor = RegionAnchor.AUTO,
)

@Serializable
data class OverlayTarget(val x: Double, val y: Double, val width: Double) {
    init {
        require(x in 0.0..1.0 && y in 0.0..1.0 && width > 0 && x + width <= 1.0001) { "target hors de [0, 1] : $this" }
    }
}

@Serializable
data class CropRegion(val x: Double, val y: Double, val width: Double, val height: Double) {
    init {
        require(x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1.0001 && y + height <= 1.0001) {
            "zone hors de [0, 1] : $this"
        }
    }
}
