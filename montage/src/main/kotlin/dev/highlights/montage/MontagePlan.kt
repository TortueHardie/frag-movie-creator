package dev.highlights.montage

import dev.highlights.core.i18n.Message
import dev.highlights.core.model.CutSettings
import dev.highlights.core.model.FailMontage
import dev.highlights.core.model.KillStyle
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.TimeRange
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Kills rapprochés d'une même partie (un clip). Les instants sont dans la vidéo source, décalage du tir appliqué. */
data class KillGroup(
    val media: MediaInfo,
    val kills: List<Duration>,
    /** Meilleur score de la timeline autour des kills : départage les clips de même nombre de kills. */
    val score: Double,
    /** Segments à ne pas couper (réactions), dans la vidéo source. */
    val protectedSegments: List<TimeRange>,
    /** Réactions audibles (voix, rires) à mettre en avant au mixage, dans la vidéo source. */
    val voiceSegments: List<TimeRange>,
    /** Ce qu'on sait de chaque kill (même ordre que [kills]) ; vide : rien de particulier. */
    val traits: List<KillTraits> = emptyList(),
    /** Ce que le round dit du groupe : kill aussitôt payé, ace, clutch. */
    val outcome: RoundOutcome = RoundOutcome.NONE,
    /** Bonus de spectacle des kills (tête, flick, enchaînement, ace, clutch, mort), en kills : voir [KillStyle]. */
    val style: Double = 0.0,
    /** Visée autour des kills, pour les raccords visée sur visée (voir [MatchCutter]). */
    val aim: Aim = Aim.NONE,
    /**
     * Passage de la capture sans autre kill ni mort autour du groupe : du dernier kill ou de la dernière mort d'avant au
     * premier d'après. Un plan coupé dans son attente ([MontagePlanner.jumpCuts]) y reste : sinon il montrerait un kill
     * d'un autre plan ou l'écran de mort. Null si les morts ne sont pas connues.
     */
    val calm: TimeRange? = null,
    /** Première mort du joueur après le dernier kill du groupe ; null : aucune, ou morts pas connues. */
    val diedAt: Duration? = null,
    /** Gardé dans le montage même si le plan l'aurait écarté (voir [MontageConstraints.forced]). */
    val forced: Boolean = false,
    /** Place imposée par l'utilisateur : la drop ou un temps du morceau (voir [MontageConstraints.pins]). */
    val pin: MontagePin? = null,
    /**
     * Multi-kill posé sur des repères qui ont le même écart que ses kills ([IntentLayout.assign]) : instant du morceau de
     * chaque kill avant le dernier (lui a [pin]). Une légère rampe les y amène exactement. Vide : rien d'imposé.
     */
    val earlierPins: List<Duration> = emptyList(),
    /** Montage des morts : le joueur avait tué juste avant de mourir ([FailMontage.tradeWindow]), un échange. */
    val trade: Boolean = false,
    /** Préférence apprise des corrections de l'éditeur pour ce genre de groupe, en kills ([LearnedGroupTaste]). */
    val taste: Double = 0.0,
    /** Tient la drop de cette version proposée, quel que soit son niveau (voir [VariantTakes]). */
    val lead: Boolean = false,
    /**
     * Kills déplacés après l'inspection, à la main ([MontageConstraints.anchors]) ou par un décalage appris
     * ([KillTimingLearner]) : instant actuel → instant détecté et origine du déplacement.
     */
    val retimed: Map<Duration, KillRetime> = emptyMap(),
    /**
     * Kill d'ancrage posé à ce décalage de son temps, par l'utilisateur ([MontageConstraints.beatShifts]) ; null : celui
     * appris pour la musique ([MusicAnalysis.killShift]).
     */
    val beatShift: Duration? = null,
    /** « Couper ici » : début et fin du plan posés à la main ([MontageConstraints.cuts], [ClipMarkers.fit]). */
    val cut: ClipCut? = null,
    /** Sections de la capture à ne jamais montrer ([RangeKind.SKIP]) et à garder entières ([RangeKind.KEEP]). */
    val skips: List<TimeRange> = emptyList(),
    val keeps: List<TimeRange> = emptyList(),
) {
    val rank: Double get() = kills.size + score / 10 + style + taste

    /** Lisibilité du kill le moins visible du groupe ([KillTraits.view]) ; null si aucun n'a été regardé. */
    val leastView: Double? get() = traits.mapNotNull { it.view }.minOrNull()

    /** Le plan a des repères posés à la main : ni coupe dans l'attente, ni passage vitrine pris autour. */
    val marked: Boolean get() = (cut != null && !cut.isEmpty) || skips.isNotEmpty() || keeps.isNotEmpty()

    /** L'utilisateur tient à ce groupe : ni le plancher de qualité, ni le manque de place ne l'écartent. */
    val kept: Boolean get() = forced || pin != null
    val span: Duration get() = kills.last() - kills.first()

    /**
     * Source montrable après le dernier kill : le joueur y est encore en vie ([DEATH_MARGIN] avant sa mort). Null : rien
     * ne presse (pas de mort connue après, ou fin du plan posée à la main : elle l'emporte).
     */
    val alive: Duration? get() = diedAt?.takeIf { cut?.end == null }?.let { (it - DEATH_MARGIN - kills.last()).coerceAtLeast(Duration.ZERO) }

    /** Le plan peut-il durer [tail] après le dernier kill, ralenti au besoin ([MIN_ALIVE_FACTOR]), sans montrer la mort du joueur ? */
    fun fillsAlive(tail: Duration): Boolean = alive?.let { it >= tail * MIN_ALIVE_FACTOR } ?: true

    fun traitsOf(kill: Duration): KillTraits = traits.getOrNull(kills.indexOf(kill)) ?: KillTraits.NONE

    /** Instant du kill tel que la détection l'a donné (avant un calage à la main ou appris) : ce qui le désigne. */
    fun detectedOf(kill: Duration): Duration = retimed[kill]?.detected ?: kill

    companion object {
        /** L'instant de la mort est lu à une image d'analyse près : le plan finit un peu avant. */
        val DEATH_MARGIN = 50.milliseconds

        /** Vitesse la plus lente pour finir un plan avant la mort du joueur : 0,15 s de source tient un temps à 124 BPM. */
        const val MIN_ALIVE_FACTOR = 0.3
    }
}

/**
 * Particularités d'un kill : tir à la tête (événement du jeu), [flick] de 0 (visée posée) à 1 (balayage franc juste
 * avant le kill) et son [direction], [shift] : correction appliquée à son instant par le recalage sur le son du tir.
 */
data class KillTraits(
    val headshot: Boolean = false,
    /**
     * Tirs entendus sur la cible, celui qui tue compris (voir [KillStyle.oneTapWindow]). null : on ne sait pas (pas de
     * détecteur de tirs, ou aucun tir entendu à l'instant du kill).
     */
    val shots: Int? = null,
    val flick: Double = 0.0,
    val shift: Duration = Duration.ZERO,
    val direction: FlickDirection? = null,
    /**
     * D'où vient l'instant du kill : le détecteur de l'événement, suivi de ce qui l'a recalé (« game-events/ammo-counter »,
     * « killfeed/kill-confirm ») ; voir [KillTimingLearner.sourceOf]. Null : inconnu.
     */
    val source: String? = null,
    /**
     * Instant de la balle qui tue, vu sur le compteur de munitions (voir [MontagePlanner.hudShots]) : plus sûr que
     * l'instant annoncé, jusqu'à 0,6 s en retard. [KillInspector] y cale le kill.
     */
    val fatal: Duration? = null,
    /** Ennemi visible à l'image, de 0 (fumée, mur, flash) à 1 (net) ; null : pas regardé (voir [PictureInspector]). */
    val view: Double? = null,
) {
    /** Un seul tir, à la tête : le kill des edits « onetaps ». */
    val oneTap: Boolean get() = headshot && shots == 1

    companion object {
        val NONE = KillTraits()

        /** Flick assez net pour faire d'un plan un plan fort (ralenti, pour qu'on le voie). */
        const val STRONG_FLICK = 0.5
    }
}

/** Sens dans lequel la caméra tourne pendant un flick. */
enum class FlickDirection {
    LEFT, RIGHT, UP, DOWN;

    val horizontal: Boolean get() = this == LEFT || this == RIGHT
}

/**
 * Pose de l'arme autour d'un groupe, dans la source (voir [MatchCut]) : [head], les instants où le plan peut commencer
 * avant le premier kill en montrant la pose ; [tail], ceux où il peut finir après le dernier. La pose est la visée du
 * kill, tenue jusqu'à lui, ou l'arme au repos selon le jeu. [headPose]/[tailPose] : cette pose, pour la comparer à
 * celle du plan voisin. Null : pas de pose tenue de ce côté, ou on ne sait pas.
 */
data class Aim(val head: TimeRange? = null, val tail: TimeRange? = null, val headPose: Pose? = null, val tailPose: Pose? = null) {
    companion object {
        val NONE = Aim()
    }
}

/**
 * Place d'un groupe dans son round : [traded], le joueur meurt juste après son dernier kill ; [ace], le groupe finit un
 * round d'au moins [KillStyle.aceKills] kills ; [clutch], il finit un round survécu (voir [KillStyle.clutchKills]).
 */
data class RoundOutcome(val traded: Boolean = false, val ace: Boolean = false, val clutch: Boolean = false) {
    companion object {
        val NONE = RoundOutcome()
    }
}

/**
 * Origine d'un changement de vitesse. [SLOW] : ralenti du kill d'ancrage ; [RAMP] : rampe qui ramène un kill d'un
 * multi-kill sur un temps ; [JUMP] : saut dans la source (jump cut à l'intérieur d'un plan), joué en un instant : la
 * portion n'est pas montrée ; [FREEZE] : image figée du montage des morts (une image étirée, voir [FailMontage]).
 */
enum class SpeedKind { SLOW, RAMP, JUMP, FREEZE }

/** Portion de la source jouée à une vitesse différente de 1 : 0,5 = ralenti ×2, 1,1 = légèrement accéléré (speed ramp). */
data class SpeedSegment(val range: TimeRange, val factor: Double, val kind: SpeedKind = SpeedKind.RAMP) {
    /** Durée de sortie de la portion. */
    val outputLength: Duration get() = range.length / factor
}

/**
 * Un clip du montage, taillé pour remplir exactement son [slot] musical : [start]/[end] est l'extrait de la source,
 * le kill d'ancrage ([anchor], dernier kill du groupe) tombe sur le temps [anchorBeat] ; [speeds] : ralenti autour du
 * kill et rampes de vitesse entre les kills d'un multi-kill (chaque kill sur un temps) ;
 * [padBefore]/[padAfter] : gel d'image quand la vidéo source ne couvre pas tout le slot.
 */
data class MontageClip(
    val group: KillGroup,
    val slot: CutSlot,
    val anchorBeat: Int,
    val anchor: Duration,
    val start: Duration,
    val end: Duration,
    val padBefore: Duration,
    val padAfter: Duration,
    val speeds: List<SpeedSegment>,
    val outputLength: Duration,
    /** La coupe qui ouvre ce plan raccorde sur une animation du plan précédent (voir [MatchCutter]). */
    val matchCut: Boolean = false,
    /**
     * Plan d'un seul temps, le kill sur le temps qui l'ouvre : la coupe qui y mène avance d'autant, et le plan montre
     * ce contexte, pris sur la fin du précédent (voir [CutSettings.singleBeat]).
     */
    val leadIn: Duration = Duration.ZERO,
    /** Le kill d'ancrage tombe sur le contretemps qui suit [anchorBeat], pas sur le temps (voir [CutSettings.offbeatKills]). */
    val anchorHalf: Boolean = false,
    /** Plan de l'ouverture « vitrine » : un passage calme, sans kill (voir [MontagePlanner.showcase]). */
    val showcase: Boolean = false,
    /** Plan d'une partie rapide de la musique ([FastSections]) : rythme rapide, zoom d'approche au rendu. */
    val fastPart: Boolean = false,
    /** Le kill d'ancrage tombe à ce décalage de son temps (calage à la main ou appris, voir [KillGroup.beatShift]). */
    val beatShift: Duration = Duration.ZERO,
    /**
     * Repère posé à la main que ce plan n'a pas pu tenir à cette place ([ClipMarkers.fit]) : le planificateur en cherche
     * une autre, [MontageEdits.check] refuse le plan retenu qui le garde, avec ce message.
     */
    val markerMiss: dev.highlights.core.i18n.Message? = null,
    /** La coupe qui ouvre ce plan se fait par une transition (repère « transition ici » de l'étape 1). */
    val transitionIn: Boolean = false,
) {
    val beats: Int get() = slot.beats

    /** Instant du kill d'ancrage dans le plan, en temps du montage relatif au début du plan : sur son temps ou son contretemps. */
    fun anchorOutput(music: MusicAnalysis): Duration =
        (if (anchorHalf) music.halfTime(anchorBeat) else music.beatTime(anchorBeat)) - music.beatTime(slot.startBeat) + beatShift
    val beatsPre: Int get() = anchorBeat - slot.startBeat
    val beatsPost: Int get() = slot.endBeat - anchorBeat
    val sourceLength: Duration get() = end - start
    /** Kills visibles dans l'extrait (les premiers d'un multi-kill peuvent être coupés quand le slot est court). */
    val kills: List<Duration> get() = group.kills.filter { it >= start && it <= end }
    /** Un kill visible est un flick franc. */
    val flick: Boolean get() = kills.any { group.traitsOf(it).flick >= KillTraits.STRONG_FLICK }
    val rank: Double get() = group.rank
    /** Paliers du ralenti du kill d'ancrage : décélération avant le kill, puis vitesse pleine du ralenti. */
    val slowSteps: List<SpeedSegment> get() = speeds.filter { it.kind == SpeedKind.SLOW }
    /** Palier le plus lent du ralenti (celui qui porte le kill), s'il a été gardé. */
    val slow: SpeedSegment? get() = slowSteps.lastOrNull()
    val ramps: List<SpeedSegment> get() = speeds.filter { it.kind == SpeedKind.RAMP }
    /** Sauts dans la source : l'attente coupée en plusieurs plans (voir [MontagePlanner.jumpCuts]). */
    val jumps: List<SpeedSegment> get() = speeds.filter { it.kind == SpeedKind.JUMP }

    /** Instant de sortie (relatif au début du clip) d'un instant de la source. */
    fun toOutput(t: Duration): Duration {
        var out = padBefore
        var pos = start
        for (seg in speeds) {
            if (t <= seg.range.start) return out + (t - pos)
            out += seg.range.start - pos
            if (t <= seg.range.end) return out + (t - seg.range.start) / seg.factor
            out += seg.outputLength
            pos = seg.range.end
        }
        return out + (t - pos)
    }

    fun outputKills(): List<Duration> = kills.map(::toOutput)
}

/** Variante d'un plan : échelle de grille imposée (null : choisie par [CutGrid.select]) et décalage de la place de la drop. */
data class PlanVariant(val scale: Double? = null, val dropShift: Double = 0.0, val take: Take = Take.BASE) {
    override fun toString() = "grille ×${scale?.let { "%.0f".format(it) } ?: "auto"}, drop ${"%+.2f".format(dropShift)}" +
        (if (take == Take.BASE) "" else ", ${take.name.lowercase()}")

    companion object {
        val BASE = PlanVariant()
    }
}

data class MontagePlan(
    val clips: List<MontageClip>,
    val music: MusicAnalysis,
    val settings: MontageSettings,
    val variant: PlanVariant = PlanVariant.BASE,
    /** Durée visée d'après les kills (voir [MontagePlanner.targetDuration]) ; null : la durée maximale. */
    val target: Duration? = null,
    /**
     * Construit sur les repères de l'étape 1 ([IntentLayout]) : ralentis et transitions seulement où ils sont posés
     * ([MontageClip.transitionIn]).
     */
    val byIntents: Boolean = false,
) {
    init {
        require(clips.isNotEmpty()) { "montage vide" }
        clips.zipWithNext().forEach { (a, b) -> require(a.slot.endBeat == b.slot.startBeat) { "slots non contigus : ${a.slot} puis ${b.slot}" } }
    }

    val startBeat: Int get() = clips.first().slot.startBeat
    val endBeat: Int get() = clips.last().slot.endBeat
    val period: Duration get() = music.beatPeriod
    val totalBeats: Int get() = endBeat - startBeat
    val musicStart: Duration get() = music.beatTime(startBeat)
    val duration: Duration get() = music.beatTime(endBeat) - musicStart
    /** Instant de la drop dans le montage, si elle en fait partie. */
    val dropAt: Duration? get() = music.dropBeat.takeIf { it in startBeat until endBeat }?.let { music.beatTime(it) - musicStart }

    /** Décalage de sortie de chaque clip dans le montage : sur les temps réels de la musique, sans dérive de tempo. */
    fun clipOffsets(): List<Duration> = clips.map { music.beatTime(it.slot.startBeat) - musicStart }
}
