package dev.highlights.montage

import dev.highlights.core.i18n.Message
import dev.highlights.core.HighlightsException
import dev.highlights.core.model.CutSettings
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.FailMontage
import dev.highlights.core.model.KillStyle
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageOrder
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import dev.highlights.core.session.Session
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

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
    /** Gardé dans le montage même si le plan l'aurait écarté (voir [MontageConstraints.forced]). */
    val forced: Boolean = false,
    /** Place imposée par l'utilisateur : la drop ou un temps du morceau (voir [MontageConstraints.pins]). */
    val pin: MontagePin? = null,
    /** Montage des morts : le joueur avait tué juste avant de mourir ([FailMontage.tradeWindow]), un échange. */
    val trade: Boolean = false,
    /** Préférence apprise des corrections de l'éditeur pour ce genre de groupe, en kills ([LearnedGroupTaste]). */
    val taste: Double = 0.0,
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

    /** Le plan a des repères posés à la main : ni coupe dans l'attente, ni passage vitrine pris autour. */
    val marked: Boolean get() = (cut != null && !cut.isEmpty) || skips.isNotEmpty() || keeps.isNotEmpty()

    /** L'utilisateur tient à ce groupe : ni le plancher de qualité, ni le manque de place ne l'écartent. */
    val kept: Boolean get() = forced || pin != null
    val span: Duration get() = kills.last() - kills.first()

    fun traitsOf(kill: Duration): KillTraits = traits.getOrNull(kills.indexOf(kill)) ?: KillTraits.NONE

    /** Instant du kill tel que la détection l'a donné (avant un calage à la main ou appris) : ce qui le désigne. */
    fun detectedOf(kill: Duration): Duration = retimed[kill]?.detected ?: kill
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

/**
 * Planifie le montage : la musique dicte la grille de coupes ([CutGrid]), les clips sont étendus ou coupés pour remplir
 * exactement leur slot, le meilleur groupe atterrit sur la drop, les multi-kills fusionnent des slots voisins.
 */
object MontagePlanner {
    /** Écart minimal entre deux kills pour tenter une rampe de vitesse. */
    private val MIN_RAMP_GAP = 200.milliseconds

    /** Groupes gardés malgré le plancher de qualité, pour ne jamais rendre un montage vide. */
    private const val MIN_KEPT = 3

    /**
     * Plans comptés en plus de ceux que la durée maximale permet ([placeable]) : le premier plan d'un temps qui prend le
     * suivant, le temps entamé au bout de la fenêtre.
     */
    private const val PLACEABLE_MARGIN = 2

    /** Recul d'importance d'un slot dont un voisin porte déjà un clip qui se ressemble. */
    private const val MONOTONY_PENALTY = 0.5

    /** Avance d'un plan tenu ([CutSlot.held]) sur les plans rapides de sa partie, dans le choix de la place d'un kill. */
    private const val HELD_IMPORTANCE = 0.3

    /** Fenêtre où chercher la balle qui tue sur le compteur de munitions, autour de l'instant annoncé (voir [hudShots]). */
    private val HUD_FATAL_BEFORE = 1.seconds
    private val HUD_FATAL_AFTER = 300.milliseconds

    /** Écart maximal entre un kill et l'événement « tir à la tête » qui l'accompagne. */
    private val HEADSHOT_MATCH = 250.milliseconds

    /** Recherche de la confirmation d'un kill autour de son annonce (Outplayed s'en écarte de 0,55 s au plus mesuré). */
    private val CONFIRM_WINDOW = 800.milliseconds

    /** Le compteur descend jusqu'à 0,05 s après le kill enregistré : la balle qui tue est vue jusque-là, avec de la marge. */
    private val CONFIRM_AFTER = 120.milliseconds

    /** Retard de la ligne du killfeed (lue à 30 img/s) sur l'icône de kill : 0,065 s en médiane sur 13 kills. */
    private val CONFIRM_LAG = 65.milliseconds

    /** Mort annoncée un peu avant le kill (le même instant, à la précision des annonces près) : un échange aussi. */
    private val DEATH_TIE = 200.milliseconds

    /**
     * Poids de la saillance dans le choix du temps du kill, face à l'attaque (0..1) et au premier temps de mesure (0,4) :
     * une note qui ressort nettement (0,8 et plus) l'emporte sur un premier temps de mesure ordinaire.
     */
    private const val SALIENCE_WEIGHT = 1.0

    /**
     * Prix d'un changement de vitesse dans une rampe, en force de frappe : 10 % de vitesse en plus ou en moins valent
     * 0,3 d'accent. Une frappe franchement plus forte justifie d'aller la chercher un peu plus loin.
     */
    private const val RAMP_COST = 3.0

    /** Un contretemps vaut un peu moins qu'un temps de même force : le temps reste le repère du spectateur. */
    private const val OFF_BEAT_DISCOUNT = 0.85

    /**
     * Variantes : écarts essayés sur la place de la drop, et part minimale des clips du plan de base qu'une variante
     * doit garder (une grille plus lâche serait sinon mieux notée en se contentant de moins de clips).
     */
    internal val DROP_SHIFTS = listOf(-0.15, 0.0, 0.15)
    internal val SCALES = listOf(1.0, 2.0, 4.0, 8.0)
    internal const val MIN_CLIP_SHARE = 0.85

    /** Allongement de la durée visée quand elle fait perdre des clips. */
    private const val TARGET_STEP = 1.5

    /**
     * Prix d'un raccord visée sur visée rendu possible par la place du kill dans son plan, en force de frappe : un peu
     * plus qu'un premier temps de mesure, moins qu'une attaque franchement plus forte.
     */
    private const val MATCH_BONUS = 0.8

    /**
     * Valeur d'un raccord visée sur visée, en note de montage ([MontageScorer]) : ce qu'on accepte de perdre ailleurs
     * (un kill qui arrive un peu plus tard, un passage sans kill un peu plus long) pour en gagner un.
     */
    private const val MATCH_VALUE = 0.005

    /**
     * Écart d'importance ([KillGroup.rank], en kills) en deçà duquel deux groupes peuvent échanger leurs places pour se
     * raccorder : un kill de plus, c'est une autre place dans la montée en puissance.
     */
    internal const val ORDER_TOLERANCE = 0.5

    /** Gain de note en dessous duquel le plan de base est gardé : on ne change pas pour du bruit. */
    internal const val MIN_GAIN = 0.005

    /** Regroupe les kills de chaque session (multi-kills) avec leurs segments de réaction. */
    fun groups(sessions: List<Session>, settings: MontageSettings): List<KillGroup> = sessions.flatMap { session ->
        // Morts de Phoenix pendant son ultime (« Run it Back ») retirées : le joueur revient, ce n'en sont pas.
        val timeline = session.timeline.let { it.copy(events = TeamRounds.withoutRevived(it.events, settings.killStyle)) }
        val bounds = session.media.bounds
        val killEvents = timeline.events.filter { it.kind == settings.killEvent || it.kind in settings.anchorEvents }
        val allKills = killEvents.map { (it.at + settings.killOffset).coerceIn(bounds.start, bounds.end) }.sorted()
        // Détecteur de chaque kill : d'où vient son instant, pour apprendre le retard propre à chaque source ([KillTimingLearner]).
        val detectorOf = killEvents.associate { (it.at + settings.killOffset).coerceIn(bounds.start, bounds.end) to it.detectorId }
        // Rythme rapide : un kill aussitôt suivi de la mort du joueur ne montrerait que l'écran de mort.
        val kills = if (!settings.skipDeathWithin.isPositive() || settings.killStyle.deathEvent.isEmpty()) allKills else {
            val died = timeline.events.filter { it.kind in settings.killStyle.deathKinds }.map { it.at + settings.killOffset }
            allKills.filter { k -> died.none { it >= k - DEATH_TIE && it - k <= settings.skipDeathWithin } }
        }
        // Tirs à la tête : l'événement du jeu tombe au même instant que le kill (même retard de notification).
        val style = settings.killStyle
        val headshots = if (style.headshotEvent.isEmpty()) emptyList()
        else timeline.events.filter { it.kind == style.headshotEvent }.map { it.at + settings.killOffset }
        fun headshot(k: Duration) = headshots.any { (it - k).absoluteValue <= HEADSHOT_MATCH }
        fun instants(kind: String) = if (kind.isEmpty()) emptyList() else timeline.events.filter { it.kind == kind }.map { it.at }
        // Confirmation à l'image de chaque kill (killfeed) : l'instant où le jeu l'enregistre, à 0,1 s près.
        val confirmations = instants(style.confirmEvent).sorted()
        val confirmed = kills.mapNotNull { k ->
            confirmations.filter { (it - k).absoluteValue <= CONFIRM_WINDOW }.minByOrNull { (it - k).absoluteValue }?.let { k to it }
        }.toMap()
        // Les balles du compteur de munitions quand la partie en a : le son en manque dans les rafales et en invente.
        val hud = instants(style.hudShotEvent).takeIf { it.isNotEmpty() }?.let { hudShots(kills, it, settings, confirmed) }
        val shots = hud?.mapValues { it.value.count } ?: shotCounts(kills, instants(style.shotEvent), settings)
        val deaths = if (style.deathEvent.isEmpty()) emptyList()
        else timeline.events.filter { it.kind in style.deathKinds }.map { it.at + settings.killOffset }.sorted()
        val rounds = rounds(kills, deaths, style.roundGap)
        val clutches = if (style.clutchEvent.isEmpty()) null
        else timeline.events.filter { it.kind == style.clutchEvent }.map { it.at + settings.killOffset }.sorted()
        // Sans clutch annoncé par le jeu dans la partie : le clutch réel, compté sur les morts des deux équipes du killfeed.
        val known = clutches?.takeIf { it.isNotEmpty() } ?: TeamRounds.clutchTimes(timeline.events, deaths, style, settings.killOffset) ?: clutches
        val roundOf = rounds.flatMapIndexed { i, r -> r.kills.map { it to i } }.toMap()
        // Un groupe ne déborde jamais sur le round suivant : une mort entre deux kills les sépare.
        val grouped = mutableListOf<MutableList<Duration>>()
        for (k in kills) {
            val last = grouped.lastOrNull()
            if (last != null && k - last.last() <= settings.mergeGap && roundOf[k] == roundOf[last.last()]) last += k else grouped += mutableListOf(k)
        }
        // Sans aucune mort annoncée, on ne sait pas si le joueur survit : ni round survécu, ni clutch, ni ace à déduire.
        // Un clutch annoncé par le jeu, lui, vaut même sans mort.
        val outcomes = grouped.map { g ->
            val base = if (deaths.isEmpty()) RoundOutcome.NONE else outcome(g, deaths, rounds, style)
            if (known == null) base else base.copy(clutch = announcedClutch(g, known, kills, deaths, style.roundGap))
        }
        if (outcomes.any { it != RoundOutcome.NONE }) {
            log.info {
                "${session.media.path.fileName} : ${rounds.size} round(s) déduit(s), ${outcomes.count { it.ace }} ace(s), " +
                    "${outcomes.count { it.clutch }} clutch(s), ${outcomes.count { it.traded }} kill(s) aussitôt payé(s)"
            }
        }
        // Sans mise en avant des réactions, la voix ne décide de rien : ni durée des plans, ni volume, ni débordement.
        val protectedSegments = if (settings.reactions) timeline.segments.filter { it.kind in settings.keepWhole }.map { it.range } else emptyList()
        val voice = if (settings.reactions) timeline.segments.filter { it.kind in setOf("speech", "laughter", "shout") }.map { it.range } else emptyList()
        // Morts lues sans le filtre du rythme rapide : tous les kills de la capture comptent.
        val calmDeaths = if (style.deathEvent.isEmpty()) null else deaths
        grouped.mapIndexed { i, ks ->
            val window = TimeRange(ks.first() - settings.preRoll, ks.last() + settings.postRoll)
            val calm = calmDeaths?.let { died ->
                val before = (allKills.filter { it < ks.first() } + died.filter { it < ks.first() }).maxOrNull() ?: bounds.start
                val after = (allKills.filter { it > ks.last() } + died.filter { it > ks.last() }).minOrNull() ?: bounds.end
                TimeRange(before, after)
            }
            val indices = timeline.grid.let { g -> (0 until g.count).filter { g.rangeOf(it).isWithin(window) } }
            // Sans balle au compteur (capacité, couteau, capture sans compteur), la confirmation situe tout de même le kill.
            val traits = ks.map {
                val fromHud = hud?.get(it)?.fatal
                val source = detectorOf[it]?.let { d -> d + when { fromHud != null -> "/ammo-counter"; confirmed[it] != null -> "/kill-confirm"; else -> "" } }
                KillTraits(headshot = headshot(it), shots = shots[it], fatal = fromHud ?: confirmed[it]?.minus(CONFIRM_LAG), source = source)
            }
            KillGroup(
                media = session.media,
                kills = ks,
                score = indices.maxOfOrNull { timeline.total[it] } ?: 0.0,
                protectedSegments = protectedSegments.filter { it.isWithin(window, settings.postRoll * 4) },
                voiceSegments = voice.filter { it.isWithin(window, settings.postRoll * 4) },
                traits = traits,
                outcome = outcomes[i],
                style = style(ks, traits, outcomes[i], style),
                calm = calm,
                trade = settings.fails.enabled && timeline.events.any { e ->
                    e.kind == settings.fails.killEvent && (ks.last() - (e.at + settings.killOffset)).let { !it.isNegative() && it <= settings.fails.tradeWindow }
                },
            )
        }
    }

    /**
     * Ouverture « vitrine » ([ShowcaseOpening]) : plans sans kill ajoutés avant le premier plan, sur les temps de musique
     * qui le précèdent. Un passage par plan du montage, dans l'ordre, pris dans le calme qui précède ce qu'il montre ;
     * un plan qui n'en a pas assez est passé. Inchangé si la musique ne laisse pas de place avant le montage (prise
     * depuis son début) ou si la durée maximale est déjà atteinte.
     */
    fun showcase(plan: MontagePlan): MontagePlan {
        val s = plan.settings.showcase
        if (!s.enabled) return plan
        val music = plan.music
        val maxBeats = minOf(
            ceil(s.length / music.beatPeriod).toInt(),
            // Dans la durée maximale : la plateforme visée peut l'imposer.
            ((plan.settings.maxDuration - plan.duration) / music.beatPeriod).toInt(),
            plan.startBeat,
        ) / s.shotBeats
        if (maxBeats <= 0) {
            log.info { "Ouverture vitrine : pas de place (musique prise depuis son début ou durée maximale atteinte)" }
            return plan
        }
        val sources = plan.clips.distinctBy { it.group.media.path to it.group.kills.first() }
        val shots = mutableListOf<MontageClip>()
        for (c in sources) {
            if (shots.size == maxBeats) break
            val calm = c.group.calm ?: continue
            // Longueur provisoire au tempo moyen : le slot exact n'est connu qu'une fois tous les passages trouvés.
            val length = music.beatPeriod * s.shotBeats * 1.1
            val end = c.start - s.beforeClip
            if (end - length < maxOf(calm.start + s.afterEvent, c.group.media.bounds.start)) continue
            // Ni dans une section sans kill, ni avant un plan dont les bornes ont été posées à la main.
            if (c.group.marked) continue
            shots += c.copy(end = end, speeds = emptyList(), padBefore = Duration.ZERO, padAfter = Duration.ZERO, matchCut = false, leadIn = Duration.ZERO, anchorHalf = false, showcase = true, fastPart = false)
        }
        if (shots.isEmpty()) {
            log.info { "Ouverture vitrine : aucun passage calme assez long avant les plans du montage" }
            return plan
        }
        val first = plan.startBeat - shots.size * s.shotBeats
        val placed = shots.mapIndexed { i, c ->
            val from = first + i * s.shotBeats
            val slot = CutSlot(from, from + s.shotBeats, music.sectionIndexAt(from))
            val length = music.beatTime(slot.endBeat) - music.beatTime(slot.startBeat)
            c.copy(slot = slot, anchorBeat = slot.startBeat, start = c.end - length, outputLength = length)
        }
        log.info { "Ouverture vitrine : ${placed.size} plan(s), ${Durations.format(music.beatTime(plan.startBeat) - music.beatTime(first))} avant le premier kill" }
        return plan.copy(clips = placed + plan.clips)
    }

    /** Plus courte partie d'un plan coupé par [jumpCuts] : deux temps, assez pour se lire. */
    private const val JUMP_MIN_PART = 2

    /**
     * Coupe l'attente des plans longs ([CutSettings.jumpCuts]) : sur le temps le plus marqué à au moins deux temps des
     * bords et du premier kill, le plan saute ; avant, la même partie [CutSettings.jumpBack] plus tôt, après, l'approche
     * du kill telle qu'elle était. Kills, coupes et longueurs ne bougent pas. Seulement sur des plans lus à vitesse
     * normale jusqu'à leur premier kill, sans image gelée, hors drop, raccords et plans d'un temps, et quand la source
     * d'avant ne contient pas un kill du même groupe (il compterait comme montré).
     */
    fun jumpCuts(plan: MontagePlan): MontagePlan {
        val cuts = plan.settings.cuts
        if (!cuts.jumpCuts) return plan
        val music = plan.music
        val clips = plan.clips.map { c -> jumpBefore(c, music, cuts) ?: jumpAfter(c, music, cuts) ?: c }
        val jumped = clips.count { it.jumps.isNotEmpty() }
        if (jumped > 0) log.info { "Plans coupés dans l'attente : $jumped sur ${clips.size}" }
        return plan.copy(clips = clips)
    }

    /** Temps du plan où couper : le plus marqué (attaque, premier temps de mesure) parmi [beats]. */
    private fun jumpBeat(beats: List<Int>, music: MusicAnalysis): Int? =
        beats.maxByOrNull { b -> music.strength(b) + (if (music.isDownbeat(b)) 0.4 else 0.0) }

    /** Plan dont l'attente précède le kill : sa première partie est prise [CutSettings.jumpBack] plus tôt. */
    private fun jumpBefore(c: MontageClip, music: MusicAnalysis, cuts: CutSettings): MontageClip? {
        val first = c.kills.firstOrNull() ?: return null
        val calm = c.group.calm ?: return null
        if (!jumpable(c, cuts) || c.padBefore.isPositive() || c.speeds.any { it.range.start < first }) return null
        val slotStart = music.beatTime(c.slot.startBeat)
        val killOut = c.toOutput(first)
        val split = jumpBeat(
            (c.slot.startBeat + JUMP_MIN_PART until c.slot.endBeat).filter { b -> killOut - (music.beatTime(b) - slotStart) >= music.beatPeriod * JUMP_MIN_PART },
            music,
        ) ?: return null
        val out = music.beatTime(split) - slotStart
        val start = c.start - cuts.jumpBack
        if (start < c.group.media.bounds.start || start <= calm.start) return null
        return c.copy(start = start, speeds = listOf(SpeedSegment(TimeRange(start + out, c.start + out), Double.POSITIVE_INFINITY, SpeedKind.JUMP)) + c.speeds)
    }

    /** Plan dont l'attente suit le kill : sa fin est prise [CutSettings.jumpBack] plus tard (le joueur qui repart). */
    private fun jumpAfter(c: MontageClip, music: MusicAnalysis, cuts: CutSettings): MontageClip? {
        val last = c.kills.lastOrNull() ?: return null
        val calm = c.group.calm ?: return null
        if (!jumpable(c, cuts) || c.padAfter.isPositive() || c.speeds.any { it.range.end > last }) return null
        val slotStart = music.beatTime(c.slot.startBeat)
        val killOut = c.toOutput(last)
        val split = jumpBeat(
            (c.slot.startBeat + 1..c.slot.endBeat - JUMP_MIN_PART).filter { b -> music.beatTime(b) - slotStart - killOut >= music.beatPeriod * JUMP_MIN_PART },
            music,
        ) ?: return null
        val at = c.toOutput(c.end).let { end -> c.end - (end - (music.beatTime(split) - slotStart)) }
        val end = c.end + cuts.jumpBack
        if (end > c.group.media.duration || end >= calm.end) return null
        return c.copy(end = end, speeds = c.speeds + SpeedSegment(TimeRange(at, at + cuts.jumpBack), Double.POSITIVE_INFINITY, SpeedKind.JUMP))
    }

    private fun jumpable(c: MontageClip, cuts: CutSettings): Boolean =
        c.beats >= cuts.jumpMinBeats && c.slot.dropBeat == null && !c.matchCut && !c.leadIn.isPositive() && !c.group.marked

    /**
     * Multi-kills découpés pour le montage (voir [MontageSettings.splitGap]) : un groupe dont deux kills consécutifs sont
     * plus éloignés que l'écart voulu devient autant de parties, chacune un plan calé sur la musique. Chaque partie garde
     * l'importance du combat entier (un triplé reste mis en avant, découpé ou non) ; l'issue du round (ace, clutch)
     * revient à la dernière, celle qui le finit, les précédentes ne gardent que l'échange. La visée avant le premier kill
     * va à la première partie, celle après le dernier à la dernière.
     */
    fun split(groups: List<KillGroup>, settings: MontageSettings): List<KillGroup> {
        if (!settings.splitGap.isPositive()) return groups
        return groups.flatMap { g ->
            if (g.kills.size < 2) return@flatMap listOf(g)
            val parts = mutableListOf(mutableListOf(0))
            for (i in 1 until g.kills.size) {
                if (g.kills[i] - g.kills[i - 1] > settings.splitGap) parts += mutableListOf(i) else parts.last() += i
            }
            if (parts.size == 1) return@flatMap listOf(g)
            parts.mapIndexed { p, idx ->
                val kills = idx.map { g.kills[it] }
                val last = p == parts.lastIndex
                val window = TimeRange(kills.first() - settings.preRoll, kills.last() + settings.postRoll)
                g.copy(
                    kills = kills,
                    traits = if (g.traits.isEmpty()) emptyList() else idx.map { g.traits[it] },
                    protectedSegments = g.protectedSegments.filter { it.isWithin(window, settings.postRoll * 4) },
                    voiceSegments = g.voiceSegments.filter { it.isWithin(window, settings.postRoll * 4) },
                    outcome = if (last) g.outcome else RoundOutcome(traded = g.outcome.traded),
                    // Même rang que le combat entier : rank = kills + score / 10 + style.
                    style = g.style + (g.kills.size - kills.size),
                    aim = g.aim.copy(
                        head = g.aim.head.takeIf { p == 0 }, headPose = g.aim.headPose.takeIf { p == 0 },
                        tail = g.aim.tail.takeIf { last }, tailPose = g.aim.tailPose.takeIf { last },
                    ),
                    // Entre les parties voisines : les kills des autres parties sont montrés ailleurs.
                    calm = g.calm?.let { c ->
                        TimeRange(if (p == 0) c.start else g.kills[parts[p - 1].last()], if (last) c.end else g.kills[parts[p + 1].first()])
                    },
                )
            }
        }
    }

    /**
     * Tirs sur la cible de chaque kill, d'après les tirs entendus ([shots], instants réels du son). Le tir qui tue est
     * celui le plus proche de l'instant annoncé, dans la fenêtre de recalage ([MontageSettings.shotAlign]) : la
     * notification suit le tir. Comptent avec lui les tirs des [KillStyle.oneTapWindow] d'avant, sans remonter au-delà
     * du tir qui a tué la cible précédente. Un kill sans tir entendu reste inconnu, comme tous si aucun tir n'est connu.
     */
    fun shotCounts(kills: List<Duration>, shots: List<Duration>, settings: MontageSettings): Map<Duration, Int> {
        if (shots.isEmpty()) return emptyMap()
        val sorted = shots.sorted()
        val align = settings.shotAlign
        val window = settings.killStyle.oneTapWindow
        val counts = mutableMapOf<Duration, Int>()
        var previous: Duration? = null
        for (kill in kills.sorted()) {
            val fatal = sorted.filter { it in (kill - align.before)..(kill + align.after) }.minByOrNull { (it - kill).absoluteValue }
            if (fatal == null) {
                // Tir non entendu : la cible précédente a été tuée au plus tard à l'annonce.
                previous = kill
                continue
            }
            val from = previous?.let { maxOf(it, fatal - window) } ?: (fatal - window)
            counts[kill] = sorted.count { it > from && it <= fatal }
            previous = fatal
        }
        return counts
    }

    /**
     * Balles de chaque kill d'après le compteur de munitions du HUD ([shots], une par changement des chiffres). Celle
     * qui tue est la dernière vue de [HUD_FATAL_BEFORE] avant l'instant annoncé à [HUD_FATAL_AFTER] après : Outplayed
     * l'annonce jusqu'à 0,6 s après la balle (ligne du killfeed déjà affichée), et le compteur descend jusqu'à 0,1 s
     * après l'annonce. Comptent avec elle les balles des [KillStyle.oneTapWindow] d'avant (sans remonter au-delà de celle
     * qui a tué la cible précédente) et des [KillStyle.oneTapAfter] d'après (la rafale qui continue, sans aller jusqu'à la
     * balle du kill suivant). Aucune balle autour du kill : 0 (capacité, couteau), jamais un one tap.
     *
     * Kill confirmé à l'image ([confirmed] : kill → instant de la confirmation, voir [KillStyle.confirmEvent]) : la balle
     * qui tue est la dernière vue jusqu'à [CONFIRM_AFTER] après la confirmation, au lieu de [HUD_FATAL_AFTER] après
     * l'annonce, que les balles de la rafale qui continue après le kill pouvaient dépasser.
     */
    fun hudShots(kills: List<Duration>, shots: List<Duration>, settings: MontageSettings, confirmed: Map<Duration, Duration> = emptyMap()): Map<Duration, HudShot> {
        val sorted = shots.sorted()
        val style = settings.killStyle
        val ordered = kills.sorted()
        val fatals = mutableListOf<Duration?>()
        var previous: Duration? = null
        for (kill in ordered) {
            val window = confirmed[kill]?.let { c -> (c - HUD_FATAL_BEFORE)..(c + CONFIRM_AFTER) } ?: ((kill - HUD_FATAL_BEFORE)..(kill + HUD_FATAL_AFTER))
            val fatal = sorted.lastOrNull { it in window && (previous == null || it > previous!!) }
            fatals += fatal
            if (fatal != null) previous = fatal
        }
        val counts = mutableMapOf<Duration, HudShot>()
        var last: Duration? = null
        ordered.forEachIndexed { i, kill ->
            val fatal = fatals[i]
            if (fatal == null) {
                counts[kill] = HudShot(0, null)
                return@forEachIndexed
            }
            val from = last?.let { maxOf(it, fatal - style.oneTapWindow) } ?: (fatal - style.oneTapWindow)
            val next = fatals.drop(i + 1).firstOrNull { it != null }
            val until = next?.let { minOf(it, fatal + style.oneTapAfter) } ?: (fatal + style.oneTapAfter)
            counts[kill] = HudShot(sorted.count { it > from && it <= fatal } + sorted.count { it > fatal && it <= until && it != next }, fatal)
            last = fatal
        }
        return counts
    }

    /** Balles d'un kill lues sur le compteur ([count]) et instant de celle qui tue ([fatal], null sans balle). */
    data class HudShot(val count: Int, val fatal: Duration?)

    /** Round déduit des événements du joueur : ses kills, et s'il y est mort. */
    data class Round(val kills: List<Duration>, val died: Boolean)

    /**
     * Découpe les kills et les morts en rounds : une mort clôt le sien, un silence de plus de [gap] aussi. Les kills
     * d'avant la première mort et d'après la dernière forment leurs propres rounds, survécus.
     */
    fun rounds(kills: List<Duration>, deaths: List<Duration>, gap: Duration): List<Round> {
        val events = (kills.map { it to false } + deaths.map { it to true }).sortedBy { it.first }
        val rounds = mutableListOf<Round>()
        var current = mutableListOf<Duration>()
        var previous: Duration? = null
        for ((at, death) in events) {
            if (previous != null && at - previous > gap && current.isNotEmpty()) {
                rounds += Round(current, died = false)
                current = mutableListOf()
            }
            if (death) {
                // Une mort sans kill dans son round ne dit rien d'un groupe : inutile de la garder.
                if (current.isNotEmpty()) rounds += Round(current, died = true)
                current = mutableListOf()
            } else {
                current += at
            }
            previous = at
        }
        if (current.isNotEmpty()) rounds += Round(current, died = false)
        return rounds
    }

    /** Ce que le round dit d'un groupe : mort juste après, ace ou clutch s'il en porte le dernier kill. */
    internal fun outcome(group: List<Duration>, deaths: List<Duration>, rounds: List<Round>, style: KillStyle): RoundOutcome {
        val last = group.last()
        val traded = deaths.any { it >= last && it - last <= style.deathGap }
        val round = rounds.firstOrNull { last in it.kills } ?: return RoundOutcome(traded = traded)
        val closes = round.kills.last() == last
        return RoundOutcome(
            traded = traded,
            ace = closes && round.kills.size >= style.aceKills,
            clutch = closes && !round.died && group.size >= style.clutchKills,
        )
    }

    /**
     * Le jeu annonce-t-il un clutch conclu par ce groupe ? Un clutch de [clutches] le suit à moins de [gap], sans kill
     * ni mort entre son dernier kill et lui : c'est ce groupe qui a fini le round.
     */
    internal fun announcedClutch(group: List<Duration>, clutches: List<Duration>, kills: List<Duration>, deaths: List<Duration>, gap: Duration): Boolean {
        val last = group.last()
        return clutches.any { c ->
            c >= last && c - last <= gap && kills.none { it > last && it <= c } && deaths.none { it > last && it <= c }
        }
    }

    /** Bonus de spectacle d'un groupe, en kills : tirs à la tête, flicks, kills enchaînés, ace, clutch ; une mort aussitôt après le coûte. */
    fun style(kills: List<Duration>, traits: List<KillTraits>, outcome: RoundOutcome, style: KillStyle): Double =
        traits.sumOf { (if (it.headshot) style.headshotBonus else 0.0) + style.flickBonus * it.flick } +
            style.pictureBonus * (traits.mapNotNull { it.view }.takeIf { it.isNotEmpty() }?.average()?.let { 2 * it - 1 } ?: 0.0) +
            style.quickBonus * kills.zipWithNext().count { (a, b) -> b - a <= style.quickGap } +
            (if (outcome.ace) style.aceBonus else 0.0) + (if (outcome.clutch) style.clutchBonus else 0.0) -
            (if (outcome.traded) style.deathPenalty else 0.0)

    /** Même groupe, kills recalés et particularités mises à jour (voir [KillInspector]) ; le bonus est recalculé. */
    fun withTraits(group: KillGroup, kills: List<Duration>, traits: List<KillTraits>, style: KillStyle): KillGroup {
        val sorted = kills.zip(traits).sortedBy { it.first }
        return group.copy(kills = sorted.map { it.first }, traits = sorted.map { it.second }, style = style(sorted.map { it.first }, sorted.map { it.second }, group.outcome, style))
    }

    /**
     * Durée visée : de quoi montrer chaque groupe sans l'étirer ([MontageLength]), bornée par la durée maximale. Un
     * groupe compte aussi la réaction qu'on garde entière après son dernier kill, et le temps que prend son ralenti
     * s'il y a droit (multi-kill, flick, les deux meilleurs : la drop et l'accroche ; tous avec beaucoup d'effets). Sans [MontageLength.fitKills],
     * la durée maximale.
     */
    fun targetDuration(groups: List<KillGroup>, settings: MontageSettings): Duration {
        val length = settings.length
        if (!length.fitKills) return settings.maxDuration
        val slow = settings.slowMotion
        val slowExtra = if (slow.enabled) (slow.before + slow.after) * (1 / slow.factor - 1) else Duration.ZERO
        val best = groups.sortedByDescending { it.rank }.take(2).toSet()
        val wanted = groups.fold(Duration.ZERO) { acc, g ->
            val anchor = g.kills.last()
            val reaction = g.protectedSegments.filter { it.end > anchor }.maxOfOrNull { it.end - anchor } ?: Duration.ZERO
            val strong = settings.effectDensity == EffectDensity.HEAVY || g.kills.size > 1 || g in best ||
                g.traits.any { it.flick >= KillTraits.STRONG_FLICK }
            acc + length.perClip + length.perExtraKill * (g.kills.size - 1) + reaction + (if (strong) slowExtra else Duration.ZERO)
        }
        return wanted.coerceIn(minOf(length.min, settings.maxDuration), settings.maxDuration)
    }

    /**
     * Meilleur plan parmi des variantes (échelle de la grille, place de la drop), d'après [MontageScorer]. Sans
     * [MontageSettings.variants], le plan de base. Une variante doit garder presque tous les clips du plan de base et le
     * battre nettement : sinon le plan de base, dont les choix sont les plus prévisibles, reste.
     */
    fun best(all: List<KillGroup>, music: MusicAnalysis, settings: MontageSettings): MontagePlan {
        val base = plan(all, music, settings)
        if (!settings.variants) return base
        val baseScore = MontageScorer.score(base).total
        val minClips = ceil(base.clips.size * MIN_CLIP_SHARE).toInt()
        val candidates = SCALES.flatMap { scale -> DROP_SHIFTS.map { PlanVariant(scale, it) } }.mapNotNull { variant ->
            runCatching { plan(all, music, settings, variant) }.getOrNull()
                ?.takeIf { it.clips.size >= minClips }
                ?.let { it to MontageScorer.score(it).total }
        }
        val (winner, score) = candidates.maxByOrNull { it.second } ?: return base
        if (score < baseScore + MIN_GAIN) {
            log.info { "Variantes : ${candidates.size} essayées, plan de base gardé (note ${"%.3f".format(baseScore)})" }
            return base
        }
        log.info {
            "Variantes : ${candidates.size} essayées, retenue ${winner.variant} (note ${"%.3f".format(score)} contre ${"%.3f".format(baseScore)}, " +
                "${winner.clips.size} clips contre ${base.clips.size})"
        }
        return winner
    }

    /**
     * Groupes que [plan] peut mettre à l'écran sur l'une de [musics], quelles que soient la grille et la variante : les
     * autres n'ont pas besoin de leur pose de l'arme ([MatchCutter]), qu'on ne lit alors que pour ceux-ci. Un plan ne
     * dépasse pas [MontageSettings.maxDuration] et dure au moins un temps : il en a au plus autant que de temps (les plus
     * courts de la musique) dans cette durée. Les multi-kills sont placés les premiers par ordre de [KillGroup.rank],
     * puis les kills seuls par ordre de rank (montée en puissance), ou les meilleurs tous ensemble (chronologique) : au
     * plus autant de chaque sorte que de plans, les premiers par rank, égalités comprises.
     */
    fun placeable(all: List<KillGroup>, musics: List<MusicAnalysis>, settings: MontageSettings): List<KillGroup> {
        val shortest = musics.mapNotNull { m -> m.beats.zipWithNext { a, b -> b - a }.filter { it.isPositive() }.minOrNull() }.minOrNull()
            ?: return all
        val slots = (settings.maxDuration / shortest).toInt() + PLACEABLE_MARGIN
        val groups = if (settings.minScore > 0.0) all.filter { it.score >= settings.minScore || it.kept }.ifEmpty { all.sortedByDescending { it.rank }.take(MIN_KEPT) } else all
        fun best(kind: List<KillGroup>): List<KillGroup> {
            if (kind.size <= slots) return kind
            val floor = kind.map { it.rank }.sortedDescending()[slots - 1]
            return kind.filter { it.rank >= floor }
        }
        val kept = (best(groups.filter { it.kills.size > 1 }) + best(groups.filter { it.kills.size <= 1 }) + groups.filter { it.kept }).toSet()
        return all.filter { it in kept }
    }

    fun plan(all: List<KillGroup>, music: MusicAnalysis, settings: MontageSettings, variant: PlanVariant = PlanVariant.BASE): MontagePlan {
        if (all.isEmpty()) throw HighlightsException(Message("error.montage.noKills"))
        // Plancher de qualité : mieux vaut un montage plus court qu'un plan sans intérêt. Les meilleurs passent toujours.
        val groups = if (settings.minScore > 0.0) {
            all.filter { it.score >= settings.minScore || it.kept }
                .ifEmpty { all.sortedByDescending { it.rank }.take(MIN_KEPT) }
                .also { if (it.size < all.size) log.info { "Plancher de qualité : ${all.size - it.size} groupe(s) écarté(s) sur ${all.size}" } }
        } else {
            all
        }
        // Durée visée tirée des kills ; si elle fait perdre quelque chose face au montage plein (un clip, le début d'un
        // multi-kill, la fin d'une réaction), elle s'allonge par paliers : raccourcir ne doit rien coûter à l'écran.
        var target = targetDuration(groups, settings)
        var result = layout(groups, music, settings, variant, target)
        // Corrections de l'utilisateur : un montage raccourci qui n'a plus la place d'un groupe forcé s'allonge aussi.
        val edited = groups.any { it.kept || it.marked }
        fun respected(plan: MontagePlan) = !edited || runCatching { MontageEdits.check(plan, groups) }.isSuccess
        if (target < settings.maxDuration) {
            val full = Shown.of(layout(groups, music, settings, variant, settings.maxDuration).first)
            while ((!Shown.of(result.first).covers(full) || !respected(result.first)) && target < settings.maxDuration) {
                target = (target * TARGET_STEP).coerceAtMost(settings.maxDuration)
                result = layout(groups, music, settings, variant, target)
            }
        }
        val (plan, describe) = result
        // Garde-fou du rythme rapide par partie : peu de kills, un plan d'un temps chacun, et le montage tenait en 1,5 s
        // (3 kills, depuis que le tempo ne retient plus les musiques lentes). Sous [MontageLength.min], le même montage au
        // rythme du style. Pas sous la durée visée : 10 kills WARDOGS au rythme rapide font 17 à 26 s, et l'utilisateur les
        // a préférés (18/11).
        val floor = minOf(settings.length.min, settings.maxDuration)
        if (settings.fastParts.enabled && plan.duration < floor && plan.clips.any { it.fastPart }) {
            log.info { "Rythme rapide : ${Durations.format(plan.duration)} seulement, sous ${Durations.format(floor)} ; montage au rythme du style" }
            return plan(all, music, settings.copy(fastParts = settings.fastParts.copy(enabled = false)), variant)
        }
        if (edited) MontageEdits.check(plan, groups)
        // Les variantes essayées par [best] ne méritent pas une ligne chacune : seul le plan de base est détaillé.
        if (variant == PlanVariant.BASE) log.info(describe) else log.debug(describe)
        return plan
    }

    /**
     * Ce qu'un plan montre : kills à l'écran, réactions gardées jusqu'au bout, flicks et multi-kills ralentis (sans
     * ralenti, un flick passe trop vite pour être vu), et tous les ralentis quand on les a demandés partout. Pas les
     * autres : ceux de l'accroche et de la drop dépendent de la forme du plan (les deux peuvent tomber sur le même
     * clip), pas de ce qu'on voit des parties.
     */
    private data class Shown(val kills: Int, val reactions: Int, val slowed: Int) {
        fun covers(other: Shown) = kills >= other.kills && reactions >= other.reactions && slowed >= other.slowed

        companion object {
            fun of(plan: MontagePlan) = Shown(
                kills = plan.clips.sumOf { it.kills.size },
                reactions = plan.clips.sumOf { c -> c.group.protectedSegments.count { it.end > c.anchor && it.end <= c.end } },
                slowed = plan.clips.count { it.slow != null && (it.flick || it.kills.size > 1 || plan.settings.effectDensity == EffectDensity.HEAVY) },
            )
        }
    }

    /** Plan pour une durée visée donnée, et sa description pour le journal. */
    private fun layout(groups: List<KillGroup>, source: MusicAnalysis, settings: MontageSettings, variant: PlanVariant, target: Duration): Pair<MontagePlan, () -> String> {
        // Parties rapides de la musique : leur propre cadence de coupes, un kill par plan, sans ralenti. Le plan travaille
        // sur la musique dont les sections intenses sont coupées à leurs creux (voir [FastSections]).
        val fast = FastSections.of(source, settings)
        val music = fast?.music ?: source
        val cuts = settings.cuts.let { it.copy(dropPosition = (it.dropPosition + variant.dropShift).coerceIn(0.0, 1.0)) }
        val period = music.beatPeriod
        val minLeadBeats = beatsCeil(cuts.minLead, period).coerceAtLeast(1)
        val minTailBeats = beatsCeil(cuts.minTail, period).coerceAtLeast(1)
        val single = singleBeat(settings, period)
        val minBeats = if (single) 1 else maxOf(2, minLeadBeats + minTailBeats)

        // Grille : plus grossière quand il y a moins de clips que de plans dans la durée visée. Un montage raccourci
        // garde un plan de réserve par multi-kill et par réaction à garder : ils s'étendent sur un voisin, sans prendre
        // la place d'un autre groupe (un montage plein a des plans assez longs pour s'en passer).
        val spare = if (target < settings.maxDuration) {
            groups.count { g -> g.kills.size > 1 || g.protectedSegments.any { it.end > g.kills.last() } }
        } else {
            0
        }
        // Montage chronologique : le passage de la musique où le meilleur groupe tombe sur la drop sans changer l'ordre.
        // Le compter d'avance ne marche pas : un groupe prend des plans entiers, deux plans courts s'il déborde d'un.
        // Sans perdre de groupe face au passage qu'on aurait pris sans cela.
        // Groupes épinglés : seules les fenêtres qui contiennent leur place (la drop, leur temps) leur conviennent.
        val dropPinned = groups.firstOrNull { it.pin == MontagePin.Drop }
        val pinnedBeats = groups.mapNotNull { (it.pin as? MontagePin.At)?.let { pin -> MontageEdits.nearestBeat(music, pin.music) } }
        fun holdsPins(w: List<CutSlot>) = (dropPinned == null || w.any { it.dropBeat != null }) &&
            pinnedBeats.all { b -> w.first().startBeat <= b && b < w.last().endBeat }
        fun select(accept: (List<CutSlot>) -> Boolean = { true }) =
            CutGrid.select(music, cuts, minBeats, settings.maxDuration, groups.size + spare + (if (single) 1 else 0), variant.scale?.let(::listOf), target, fast) { w ->
                holdsPins(w) && accept(w)
            }
        fun assigned(w: List<CutSlot>) = runCatching { assign(w, groups, music, settings, minLeadBeats, minTailBeats, fast) }.getOrNull()
        val best = dropPinned ?: groups.maxByOrNull { it.rank }
        val (scale, _, selected) = if (settings.order == MontageOrder.CHRONOLOGICAL && best != null) {
            val shown = assigned(select().window)?.size ?: 0
            // Le meilleur, ou un groupe qui le vaut ([ORDER_TOLERANCE]) : exiger le meilleur seul envoyait la drop à 95 %
            // du montage quand il est joué en dernier, alors qu'un double kill de même valeur la tenait à 41 %. Épinglé
            // sur la drop par l'utilisateur : lui seul.
            select { w ->
                assigned(w)?.let { cells ->
                    cells.size >= shown && cells.any { (slot, g) ->
                        slot.dropBeat != null && (if (dropPinned != null) g === dropPinned else g.rank >= best.rank - ORDER_TOLERANCE)
                    }
                } == true
            }
        } else {
            select()
        }
        if (selected.isEmpty()) throw HighlightsException(Message("error.montage.musicTooShortForClip", "duration" to music.duration))
        // Le premier plan n'a pas de précédent sur lequel prendre le contexte d'avant le kill : pas d'un seul temps. Il
        // prend le suivant, d'où le slot de plus demandé à la grille.
        val window = if (selected.size > 1 && selected.first().beats == 1) {
            listOf(selected[1].copy(startBeat = selected[0].startBeat)) + selected.drop(2)
        } else {
            selected
        }

        val cells = assign(window, groups, music, settings, minLeadBeats, minTailBeats, fast)
        val preferred = preferredOffsets(cells.map { it.first }, music, minLeadBeats, minTailBeats)
        val failSlow = if (settings.fails.enabled) failSlows(cells, settings.fails) else emptySet()
        fun build(i: Int, aim: AimFit): MontageClip {
            val cell = cells[i]
            val offset = preferred[cell.first.section to cell.first.beats]
            // Partie rapide : contexte du rythme rapide autour du kill, jamais de ralenti (pas la place dans un temps). Le
            // plan de la drop en fait partie (« fast from the drop », 18/11) : le meilleur kill y tombe, sans ralenti.
            val inFast = fast != null && cell.first.section in fast.sections && !cell.first.held
            val s = if (inFast) fast!!.settings else settings
            val lead = if (inFast) beatsCeil(s.cuts.minLead, period).coerceAtLeast(1) else minLeadBeats
            val tail = if (inFast) beatsCeil(s.cuts.minTail, period).coerceAtLeast(1) else minTailBeats
            // Le plan sans ralenti d'abord : c'est lui qui dit combien de kills seront réellement à l'écran, donc si le
            // plan mérite le ralenti. Un multi-kill dont tout le début serait coupé n'en est pas un pour le spectateur.
            val plain = clipFor(cell, music, s, lead, tail, offset, allowSlow = false, aim = aim)
            val slow = !inFast && (if (settings.fails.enabled) i in failSlow else allowsSlow(settings, i, cell.first, plain.kills.size, plain.flick))
            val clip = if (slow) {
                clipFor(cell, music, s, lead, tail, offset, allowSlow = true, aim = aim)
            } else {
                plain
            }
            return if (inFast) clip.copy(fastPart = true) else clip
        }
        val blind = cells.indices.map { build(it, AimFit.NONE) }
        val fits = cells.indices.map { i -> aimFit(cells.getOrNull(i - 1)?.second, cells[i].second, cells.getOrNull(i + 1)?.second, settings) }
        val clips = arbitrate(blind, fits.mapIndexed { i, fit -> if (fit == AimFit.NONE) blind[i] else build(i, fit) }) { MontagePlan(it, music, settings, variant, target) }
        val describe = {
            "Grille ×${"%.0f".format(scale)}, durée visée ${Durations.format(target)} : ${window.size} slots, ${clips.size} clips, ${clips.sumOf { it.beats }} temps, " +
                clips.joinToString(" ") { "${it.beats}${if (it.slot.dropBeat != null) "*" else ""}" }
        }
        return MontagePlan(clips, music, settings, variant, target) to describe
    }

    /**
     * Places des kills retenues, plan par plan : celle choisie pour la musique ([blind]), ou celle qui rend un raccord
     * visée sur visée possible ([fitted]), si le montage n'y perd pas plus que les raccords gagnés ne valent. Chaque plan
     * est essayé à son tour, seul puis avec le suivant, en gardant les choix déjà faits.
     */
    private fun arbitrate(blind: List<MontageClip>, fitted: List<MontageClip>, plan: (List<MontageClip>) -> MontagePlan): List<MontageClip> {
        if (fitted == blind) return blind
        fun value(clips: List<MontageClip>) = plan(clips).let { MontageScorer.score(it).total + MATCH_VALUE * ScopeCuts.count(it) }
        var current = blind
        var best = value(current)
        for (i in blind.indices) {
            if (fitted[i] == blind[i]) continue
            // Le plan seul, puis avec le suivant : les deux côtés d'une coupe ne valent souvent rien l'un sans l'autre.
            for (moved in listOf(listOf(i), listOf(i, i + 1))) {
                if (moved.any { it !in blind.indices || fitted[it] == current[it] }) continue
                val candidate = current.toMutableList().also { c -> moved.forEach { c[it] = fitted[it] } }
                val v = value(candidate)
                if (v >= best) {
                    current = candidate
                    best = v
                    break
                }
            }
        }
        return current
    }

    /**
     * Durées de sortie avant le kill d'ancrage ([pre]) et après ([post]) pour que le début et la fin du plan tombent dans
     * leur fenêtre de pose aux vitesses permises ([ScopeCuts.speeds]) : le raccord avec le plan
     * précédent, ou le suivant, devient possible. Null : pas de raccord à chercher de ce côté.
     */
    internal data class AimFit(val pre: ClosedRange<Duration>? = null, val post: ClosedRange<Duration>? = null) {
        companion object {
            val NONE = AimFit()
        }
    }

    /**
     * Ce que la visée demande à la place du kill dans le plan de [group], entre [previous] et [next] : un côté ne compte
     * que si le voisin vise lui aussi de son côté de la coupe.
     */
    internal fun aimFit(previous: KillGroup?, group: KillGroup, next: KillGroup?, settings: MontageSettings): AimFit {
        val scope = settings.matchCut
        if (!scope.enabled) return AimFit.NONE
        val first = group.kills.first()
        val last = group.kills.last()
        val allowed = ScopeCuts.speeds(settings)
        // Source avant le kill (ou après) que le plan peut montrer : de quoi calculer la sortie aux deux vitesses extrêmes.
        val pre = group.aim.head?.takeIf { previous != null && ScopeCuts.compatible(previous, group, scope) }
            ?.let { h -> (first - h.start) to (first - minOf(h.end, first - ScopeCuts.MIN_AIM_BEFORE)) }
            ?.takeIf { (far, near) -> near <= far }
            ?.let { (far, near) -> (group.span + near / allowed.endInclusive)..(group.span + far / allowed.start) }
        val post = group.aim.tail?.takeIf { next != null && ScopeCuts.compatible(group, next, scope) }
            ?.let { t -> (maxOf(t.start, last + ScopeCuts.MIN_AIM_AFTER) - last) to (t.end - last) }
            ?.takeIf { (near, far) -> near <= far }
            ?.let { (near, far) -> (near / allowed.endInclusive)..(far / allowed.start) }
        return AimFit(pre, post)
    }

    /**
     * Plans d'un seul temps possibles : demandés, et un temps couvre le contexte voulu avant et après le kill (au-delà
     * de 142 BPM avec les réglages onetaps, deux temps).
     */
    internal fun singleBeat(settings: MontageSettings, period: Duration): Boolean =
        settings.cuts.singleBeat && period >= settings.cuts.minLead + settings.cuts.minTail

    /**
     * Temps nécessaires pour montrer tous les kills du groupe (et finir une réaction) sans couper ; [onDrop] : le plan de la
     * drop, dont le ralenti a sa place réservée.
     */
    private fun need(g: KillGroup, settings: MontageSettings, period: Duration, minLeadBeats: Int, minTailBeats: Int, onDrop: Boolean = false): Int {
        val cuts = settings.cuts
        // Pas de place réservée au ralenti (sauf sur la drop et en effets appuyés) : c'est la musique qui donne la longueur des plans, un
        // plan ne s'allonge que pour montrer ses kills, et le ralenti n'est gardé que s'il tient (voir [clipFor]), sur le
        // plan de la drop ou dans une section calme. Réservé aux meilleurs groupes, placés en premier dans la drop, il en
        // faisait des plans de 8 temps quand la musique en voulait 4 : un kill toutes les 2,4 à 3,8 s.
        val slowTail = if (settings.slowMotion.enabled && (onDrop || settings.effectDensity == EffectDensity.HEAVY)) settings.slowMotion.after / settings.slowMotion.factor else Duration.ZERO
        val reaction = g.protectedSegments.filter { it.end > g.kills.last() }.maxOfOrNull { it.end - g.kills.last() } ?: Duration.ZERO
        // Un kill seul tient dans un temps : le contexte d'avant est pris sur le plan précédent.
        if (singleBeat(settings, period) && g.span == Duration.ZERO && slowTail == Duration.ZERO && reaction + cuts.minTail <= period && g.cut == null) return 1
        val post = maxOf(minTailBeats, beatsCeil(maxOf(reaction + cuts.minTail, slowTail + cuts.minTail), period))
        // Coupe posée à la main : de quoi montrer la source choisie, accélérée ×2 au plus ([ClipMarkers.MAX_FACTOR]).
        val anchor = g.kills.last()
        val cutPre = g.cut?.start?.let { beatsCeil((anchor - it) / ClipMarkers.MAX_FACTOR, period) } ?: 0
        val cutPost = g.cut?.end?.let { beatsCeil((it - anchor) / ClipMarkers.MAX_FACTOR, period) } ?: 0
        return maxOf(beatsCeil(g.span + cuts.minLead, period).coerceAtLeast(minLeadBeats), cutPre) + maxOf(post, cutPost)
    }

    /** Les parties dans l'ordre où elles ont été jouées, pas dans celui des noms de fichiers. */
    private fun chronological(groups: List<KillGroup>): List<KillGroup> =
        groups.sortedWith(compareBy(MediaInfo.RECORDING_ORDER) { g: KillGroup -> g.media }.thenBy { it.kills.first() })

    private class Cell(var startBeat: Int, var endBeat: Int, val section: Int, val dropBeat: Int?, val held: Boolean = false) {
        var group: KillGroup? = null
        val beats: Int get() = endBeat - startBeat
        fun toSlot() = CutSlot(startBeat, endBeat, section, dropBeat, held)
    }

    /** Attribue un groupe à chaque slot ; les multi-kills et réactions fusionnent des slots libres voisins. */
    private fun assign(
        window: List<CutSlot>,
        groups: List<KillGroup>,
        music: MusicAnalysis,
        settings: MontageSettings,
        minLeadBeats: Int,
        minTailBeats: Int,
        fast: FastSections.Rhythm? = null,
    ): List<Pair<CutSlot, KillGroup>> {
        val cuts = settings.cuts
        val period = music.beatPeriod
        val cells = window.map { Cell(it.startBeat, it.endBeat, it.section, it.dropBeat, it.held) }.toMutableList()

        fun inFast(section: Int) = fast != null && section in fast.sections

        /** Temps que [g] demande dans une cellule de la section [section] : au rythme rapide dans une partie rapide. */
        fun need(g: KillGroup, onDrop: Boolean = false, section: Int = -1): Int =
            if (inFast(section)) {
                val s = fast!!.settings
                need(g, s, period, beatsCeil(s.cuts.minLead, period).coerceAtLeast(1), beatsCeil(s.cuts.minTail, period).coerceAtLeast(1), onDrop)
            } else {
                need(g, settings, period, minLeadBeats, minTailBeats, onDrop)
            }

        // Un plan tenu se regarde : les meilleurs kills d'abord.
        fun importance(c: Cell) = (if (c.dropBeat != null) 10.0 else 0.0) + (if (c.held) HELD_IMPORTANCE else 0.0) + music.sections[c.section].intensity + 1e-4 * c.startBeat

        /**
         * Recul d'un slot pour ce groupe : ses voisins déjà pourvus viennent-ils de la même capture, au même moment de
         * la partie ? Deux plans consécutifs du même endroit se ressemblent et cassent l'impression de variété.
         */
        fun monotony(index: Int, g: KillGroup): Double {
            if (!settings.varietyGap.isPositive()) return 0.0
            val similar = listOf(index - 1, index + 1).count { i ->
                val neighbour = cells.getOrNull(i)?.group ?: return@count false
                Lookalikes.alike(neighbour, g, settings.varietyGap)
            }
            return MONOTONY_PENALTY * similar
        }

        /** Meilleur slot libre pour un groupe : le plus important, à variété égale. */
        fun bestFree(g: KillGroup): Int? =
            cells.indices.filter { cells[it].group == null }.maxByOrNull { importance(cells[it]) - monotony(it, g) }

        // Plus petit plan qui porte encore un kill : celui de la grille (celui du rythme rapide dans une partie rapide).
        val normalRest = if (singleBeat(settings, period)) 1 else maxOf(2, minLeadBeats + minTailBeats)
        fun minRestOf(section: Int) = if (inFast(section)) fast!!.minBeats else normalRest

        /**
         * Une cellule de [beats] temps peut-elle en céder [taken] ? Le reste doit porter un kill et garder au moins la
         * moitié de sa longueur, pour que la cadence de sa section reste lisible : un plan de 16 temps d'une section
         * calme, réduit à 3 par la drop qui s'étendait vers l'arrière, laissait un plan éclair avant la drop.
         */
        fun keeps(beats: Int, taken: Int, section: Int): Boolean = beats - taken >= maxOf(minRestOf(section), (beats + 1) / 2)

        /** Temps qu'une cellule libre voisine peut céder (voir [keeps]) ; aucun si elle est prise, absente ou la drop. */
        fun spare(index: Int): Int {
            val c = cells.getOrNull(index) ?: return 0
            if (c.group != null || c.dropBeat != null) return 0
            return (c.beats - maxOf(minRestOf(c.section), (c.beats + 1) / 2)).coerceAtLeast(0)
        }

        /**
         * Temps manquants pris sur les deux voisines libres, la suivante d'abord (le plan s'allonge après le kill), la
         * précédente pour le reste. Un doublé qui demandait 6 temps dans une suite de plans de 4 ne trouvait pas 2 temps
         * à prendre sur la suivante seule (un reste de 2 temps ne porte pas de kill) et la fusionnait entière : 8 temps.
         * Pris un sur chaque voisine, il en a 6 et les voisines 3. Faux si les deux ensemble ne suffisent pas.
         */
        fun share(index: Int, needed: Int): Boolean {
            val cell = cells[index]
            val missing = needed - cell.beats
            if (missing <= 0 || needed > cuts.maxBeats) return false
            val after = minOf(missing, spare(index + 1))
            val before = missing - after
            if (before > spare(index - 1)) return false
            if (after > 0) {
                cells[index + 1].startBeat += after
                cell.endBeat = cells[index + 1].startBeat
            }
            if (before > 0) {
                cells[index - 1].endBeat -= before
                cell.startBeat = cells[index - 1].endBeat
            }
            return true
        }

        /**
         * Fusionne des cellules libres voisines jusqu'à [needed] temps, sans dépasser maxBeats : les suivantes (le clip
         * s'allonge après le kill), ou d'abord les précédentes pour la drop (les kills d'un multi-kill la précèdent).
         * D'une voisine plus longue que ce qui manque, seuls les temps manquants sont pris si le reste porte encore un
         * kill : prise entière, elle faisait d'un doublé de 5 temps un plan de 8 dans la drop (deux plans de 4), un
         * kill toutes les 1,9 s là où la musique en voulait un toutes les 1,6 s.
         */
        fun grow(index: Int, needed: Int): Int {
            var i = index
            val cell = cells[i]
            if (cell.dropBeat == null && share(i, needed)) return i
            val directions = if (cell.dropBeat != null) listOf(-1, 1) else listOf(1)
            for (dir in directions) {
                while (cell.beats < needed) {
                    val next = i + dir
                    if (next !in cells.indices || cells[next].group != null || cells[next].dropBeat != null) break
                    val neighbour = cells[next]
                    val missing = needed - cell.beats
                    if (needed <= cuts.maxBeats && keeps(neighbour.beats, missing, neighbour.section)) {
                        if (dir < 0) {
                            neighbour.endBeat -= missing
                            cell.startBeat = neighbour.endBeat
                        } else {
                            neighbour.startBeat += missing
                            cell.endBeat = neighbour.startBeat
                        }
                        break
                    }
                    if (cell.beats + neighbour.beats > cuts.maxBeats) break
                    if (dir < 0) cell.startBeat = neighbour.startBeat else cell.endBeat = neighbour.endBeat
                    cells.removeAt(next)
                    if (dir < 0) i--
                }
            }
            return i
        }

        /** Vrai si la cellule peut atteindre [needed] temps en fusionnant des cellules libres. */
        fun canGrow(index: Int, needed: Int): Boolean {
            val cell = cells[index]
            if (cell.beats >= needed) return true
            if (cell.dropBeat == null && needed <= cuts.maxBeats && cell.beats + spare(index + 1) + spare(index - 1) >= needed) return true
            var total = cell.beats
            for (dir in if (cell.dropBeat != null) listOf(-1, 1) else listOf(1)) {
                var next = index + dir
                while (next in cells.indices && cells[next].group == null && cells[next].dropBeat == null) {
                    if (needed <= cuts.maxBeats && keeps(cells[next].beats, needed - total, cells[next].section)) return true
                    if (total + cells[next].beats > cuts.maxBeats) break
                    total += cells[next].beats
                    if (total >= needed) return true
                    next += dir
                }
            }
            return false
        }

        fun place(index: Int, g: KillGroup) {
            val i = grow(index, need(g, cells[index].dropBeat != null, cells[index].section))
            cells[i].group = g
        }

        when (settings.order) {
            MontageOrder.BUILD_UP -> {
                val remaining = groups.sortedWith(compareByDescending<KillGroup> { it.rank }.thenBy { it.kills.first() }).toMutableList()
                val dropIndex = cells.indexOfFirst { it.dropBeat != null }
                // La drop : le groupe que l'utilisateur y a épinglé, sinon le meilleur qui n'a pas d'autre place imposée.
                val onDrop = remaining.firstOrNull { it.pin == MontagePin.Drop } ?: remaining.firstOrNull { it.pin == null }
                if (dropIndex >= 0 && onDrop != null) {
                    place(dropIndex, onDrop)
                    remaining -= onDrop
                }
                // Épinglés sur un temps : le plan qui le contient. Pris ou absent, le groupe reste dehors et
                // [MontageEdits.check] dit pourquoi.
                for (g in remaining.filter { it.pin != null }) {
                    val beat = (g.pin as? MontagePin.At)?.let { MontageEdits.nearestBeat(music, it.music) }
                    val index = beat?.let { b -> cells.indexOfFirst { b >= it.startBeat && b < it.endBeat } } ?: -1
                    if (index >= 0 && cells[index].group == null) place(index, g)
                    remaining -= g
                }
                // Accroche : le meilleur groupe restant ouvre le montage, là où le spectateur décide de rester.
                if (settings.hook && cells.size >= 3 && remaining.size >= 2 && cells[0].group == null) {
                    place(0, remaining.removeAt(0))
                }
                // Pas de traitement particulier pour le dernier plan : l'importance croît avec la position dans la
                // section, si bien que les meilleurs groupes restants finissent déjà le montage.
                // Multi-kills (et plans aux bornes posées à la main) : le slot le plus important qui peut les contenir entièrement.
                for (g in remaining.filter { it.kills.size > 1 || it.marked }) {
                    val free = cells.indices.filter { cells[it].group == null }.sortedByDescending { importance(cells[it]) - monotony(it, g) }
                    val index = free.firstOrNull { canGrow(it, need(g, section = cells[it].section)) } ?: free.firstOrNull() ?: break
                    place(index, g)
                    remaining -= g
                }
                remaining.removeAll { it.kills.size > 1 || it.marked }
                for (g in remaining) {
                    place(bestFree(g) ?: break, g)
                }
                // Forcés restés dehors faute de place : ils prennent le plan du groupe le moins bon que rien n'impose,
                // un plan assez long pour eux de préférence. Le moins bon ouvre la montée : elle tient.
                val placed = cells.mapNotNull { it.group }.toSet()
                for (g in groups.filter { it.forced && it.pin == null && it !in placed }) {
                    val victims = cells.indices.filter { cells[it].group?.kept == false }
                    val index = victims.filter { cells[it].beats >= need(g, cells[it].dropBeat != null, cells[it].section) }.minByOrNull { cells[it].group!!.rank }
                        ?: victims.minByOrNull { cells[it].group!!.rank } ?: break
                    cells[index].group = g
                }
                pairUp(cells.filter { it.group != null }, settings) { g, c -> need(g, c.dropBeat != null, c.section) }
            }
            MontageOrder.CHRONOLOGICAL -> {
                // Les groupes que l'utilisateur impose d'abord, puis les meilleurs.
                val kept = groups.sortedWith(compareByDescending<KillGroup> { it.kept }.thenByDescending { it.rank }).take(cells.size)
                val ordered = chronological(kept)
                val dropIndex = cells.indexOfFirst { it.dropBeat != null }
                val best = kept.firstOrNull { it.pin == MontagePin.Drop } ?: kept.maxByOrNull { it.rank }
                // Le meilleur groupe sur la drop, les autres dans l'ordre de part et d'autre : possible si chaque côté a
                // assez de plans. Sinon (grille qui ne s'y prête pas), l'ordre seul, comme avant.
                val snapshot = cells.map { Cell(it.startBeat, it.endBeat, it.section, it.dropBeat, it.held) }
                fun sequential(from: Int, until: () -> Int, list: List<KillGroup>): Boolean {
                    var i = from
                    for (g in list) {
                        if (i >= until()) return false
                        i = grow(i, need(g, section = cells[i].section))
                        if (cells[i].group != null) return false
                        cells[i].group = g
                        i++
                    }
                    return true
                }
                fun bestAt() = cells.indexOfFirst { it.group === best }
                fun restore() {
                    cells.clear()
                    cells += snapshot.map { Cell(it.startBeat, it.endBeat, it.section, it.dropBeat, it.held) }
                }
                fun align(list: List<KillGroup>): Boolean {
                    val before = list.indexOf(best)
                    if (best == null || before !in 0..dropIndex) return false
                    restore()
                    place(dropIndex, best)
                    return sequential(0, ::bestAt, list.take(before)) && sequential(bestAt() + 1, { cells.size }, list.drop(before + 1))
                }
                var shown = ordered
                var aligned = align(shown)
                // Épinglé sur la drop par l'utilisateur : tant qu'il n'y tombe pas, le moins bon des groupes joués avant lui
                // (puis après) que rien n'impose lui cède sa place. Une partie jouée tard n'atteignait jamais une drop placée
                // au premier tiers du montage.
                while (!aligned && best?.pin == MontagePin.Drop && dropIndex >= 0) {
                    val at = shown.indexOf(best)
                    val victim = shown.take(at).filter { !it.kept }.minByOrNull { it.rank }
                        ?: shown.drop(at + 1).filter { !it.kept }.minByOrNull { it.rank } ?: break
                    shown = shown - victim
                    aligned = align(shown)
                }
                if (!aligned) {
                    if (best != null && dropIndex >= 0) log.debug { "Montage chronologique : le meilleur groupe ne peut pas tomber sur la drop" }
                    restore()
                    sequential(0, { cells.size }, ordered)
                }
            }
        }

        // Slots restés vides (plus de clips) : absorbés par le voisin.
        var i = 0
        while (i < cells.size) {
            if (cells[i].group == null) {
                if (i > 0) {
                    cells[i - 1].endBeat = cells[i].endBeat
                    cells.removeAt(i)
                    continue
                } else if (cells.size > 1) {
                    cells[1].startBeat = cells[0].startBeat
                    cells.removeAt(0)
                    continue
                }
            }
            i++
        }
        if (cells.isEmpty() || cells.any { it.group == null }) throw HighlightsException(Message("error.montage.noClipFits"))
        return cells.map { it.toSlot() to it.group!! }
    }

    /**
     * Rapproche les groupes qui se raccordent (voir [ScopeCuts.compatible]) : échange deux groupes de place tant que cela
     * met plus de plans raccordables côte à côte. Seuls s'échangent des groupes d'importance voisine ([ORDER_TOLERANCE],
     * la montée en puissance tient), hors drop et accroche, sans qu'aucun ne perde la place dont il a besoin, et sans
     * mettre côte à côte deux plans du même moment d'une partie.
     */
    private fun pairUp(cells: List<Cell>, settings: MontageSettings, need: (KillGroup, Cell) -> Int) {
        val scope = settings.matchCut
        if (!scope.enabled || cells.size < 3) return
        val groups = cells.map { it.group!! }
        val n = groups.size
        val compatible = Array(n) { a -> BooleanArray(n) { b -> a != b && ScopeCuts.compatible(groups[a], groups[b], scope) } }
        if (compatible.none { row -> row.any { it } }) return
        val similar = Array(n) { a ->
            BooleanArray(n) { b ->
                settings.varietyGap.isPositive() && groups[a].media.path == groups[b].media.path &&
                    (groups[a].kills.first() - groups[b].kills.first()).absoluteValue < settings.varietyGap
            }
        }
        // Place demandée par chaque groupe dans chaque plan : elle dépend du rythme de la section où il irait.
        val needs = Array(n) { g -> IntArray(n) { c -> need(groups[g], cells[c]) } }
        val ranks = DoubleArray(n) { groups[it].rank }
        val beats = IntArray(n) { cells[it].beats }
        val fixed = BooleanArray(n) { it == 0 || cells[it].dropBeat != null || groups[it].pin != null || groups[it].marked }
        // Place de chaque groupe (indice dans [groups]) le long du montage.
        val order = IntArray(n) { it }
        fun links() = (0 until n - 1).count { compatible[order[it]][order[it + 1]] }
        fun monotony() = (0 until n - 1).count { similar[order[it]][order[it + 1]] }
        // Un échange ne change que les coupes de part et d'autre des deux places : on ne recompte qu'elles. Recompter
        // tout le montage à chaque essai (des millions d'essais pour 76 plans) prenait 10 s par plan.
        val edges = IntArray(4)
        fun touched(i: Int, j: Int): Int {
            var count = 0
            for (e in intArrayOf(i - 1, i, j - 1, j)) {
                if (e < 0 || e >= n - 1) continue
                var seen = false
                for (k in 0 until count) if (edges[k] == e) seen = true
                if (!seen) edges[count++] = e
            }
            return count
        }
        fun linksAt(count: Int): Int {
            var l = 0
            for (k in 0 until count) if (compatible[order[edges[k]]][order[edges[k] + 1]]) l++
            return l
        }
        fun alikeAt(count: Int): Int {
            var m = 0
            for (k in 0 until count) if (similar[order[edges[k]]][order[edges[k] + 1]]) m++
            return m
        }
        fun swap(i: Int, j: Int) {
            order[i] = order[j].also { order[j] = order[i] }
        }
        fun allowed(i: Int, j: Int): Boolean {
            if (fixed[i] || fixed[j]) return false
            val a = order[i]
            val b = order[j]
            if (abs(ranks[a] - ranks[b]) > ORDER_TOLERANCE) return false
            // Un groupe ne perd pas de place à l'échange : le nouveau slot le contient, ou n'est pas plus court que l'ancien.
            return (needs[a][j] <= beats[j] || beats[j] >= beats[i]) && (needs[b][i] <= beats[i] || beats[i] >= beats[j])
        }
        /** Échange [i] et [j], et l'effet sur les raccords et la monotonie ([Pair] des écarts). */
        fun swapDelta(i: Int, j: Int): Pair<Int, Int> {
            val count = touched(i, j)
            val l = linksAt(count)
            val m = alikeAt(count)
            swap(i, j)
            return (linksAt(count) - l) to (alikeAt(count) - m)
        }
        val before = links()
        var current = before
        var alike = monotony()
        while (true) {
            val swaps = (0 until n).flatMap { i -> (i + 1 until n).map { i to it } }.filter { (i, j) -> allowed(i, j) }
            // Le meilleur échange ; faute d'échange qui aide seul, la meilleure paire d'échanges (l'un prépare l'autre).
            var best: List<Pair<Int, Int>>? = null
            var bestLinks = current
            var bestAlike = alike
            fun better(l: Int, m: Int) = l > bestLinks && m <= alike
            for ((i, j) in swaps) {
                val (dl, dm) = swapDelta(i, j)
                if (better(current + dl, alike + dm)) {
                    best = listOf(i to j)
                    bestLinks = current + dl
                    bestAlike = alike + dm
                }
                swap(i, j)
            }
            if (best == null) {
                for ((k, first) in swaps.withIndex()) {
                    val (dl1, dm1) = swapDelta(first.first, first.second)
                    for (s in k + 1 until swaps.size) {
                        val second = swaps[s]
                        if (!allowed(second.first, second.second)) continue
                        val (dl2, dm2) = swapDelta(second.first, second.second)
                        if (better(current + dl1 + dl2, alike + dm1 + dm2)) {
                            best = listOf(first, second)
                            bestLinks = current + dl1 + dl2
                            bestAlike = alike + dm1 + dm2
                        }
                        swap(second.first, second.second)
                    }
                    swap(first.first, first.second)
                }
            }
            val moves = best ?: break
            moves.forEach { (i, j) -> swap(i, j) }
            current = bestLinks
            alike = bestAlike
        }
        if (current == before) return
        order.forEachIndexed { i, g -> cells[i].group = groups[g] }
        log.debug { "Ordre des plans : ${links()} coupe(s) raccordable(s) côte à côte au lieu de $before" }
    }

    /**
     * Plan « fort » : celui de la drop, un multi-kill, un flick, ou l'accroche qui ouvre le montage. Ce sont les seuls
     * à mériter un ralenti au rythme normal ; les autres reçoivent un zoom, et jamais les deux. Un flick passe trop vite
     * pour être vu à vitesse normale : c'est le plan qui a le plus besoin du ralenti.
     */
    internal fun isStrong(index: Int, slot: CutSlot, visibleKills: Int, flick: Boolean = false): Boolean =
        slot.dropBeat != null || visibleKills > 1 || index == 0 || flick

    /**
     * Montage des morts : les plans qui ont le ralenti, les morts les plus fortes, [FailMontage.slowShare] d'entre
     * elles (arrondi au-dessus), au moins une. Force d'une mort :
     * - +1 si c'est un échange ([KillGroup.trade]) : le joueur venait de tuer, la mort a une histoire ;
     * - +0,75 sur la drop : le moment que la musique met en avant ;
     * - +0,5 × l'intensité du moment ([KillGroup.score], la note de la timeline : fusillade, explosions), plafonnée à 1 :
     *   une mort en plein combat se lit, une mort silencieuse dans le dos beaucoup moins ;
     * - +0,25 pour le plan d'ouverture.
     * À égalité, le premier plan. Ce qu'on ne sait pas mesurer ici (ennemi visible à l'image) n'entre pas en compte.
     */
    internal fun failSlows(cells: List<Pair<CutSlot, KillGroup>>, fails: FailMontage): Set<Int> {
        if (cells.isEmpty() || fails.slowShare <= 0.0) return emptySet()
        val count = kotlin.math.ceil(cells.size * fails.slowShare).toInt().coerceIn(1, cells.size)
        return cells.indices.sortedWith(compareByDescending<Int> { failStrength(it, cells[it].first, cells[it].second) }.thenBy { it }).take(count).toSet()
    }

    /** Force d'une mort pour le ralenti (voir [failSlows]). */
    internal fun failStrength(index: Int, slot: CutSlot, group: KillGroup): Double =
        (if (group.trade) 1.0 else 0.0) + (if (slot.dropBeat != null) 0.75 else 0.0) + 0.5 * group.score.coerceIn(0.0, 1.0) + (if (index == 0) 0.25 else 0.0)

    /** Le plan a-t-il droit au ralenti, vu la quantité d'effets demandée ? */
    internal fun allowsSlow(settings: MontageSettings, index: Int, slot: CutSlot, visibleKills: Int, flick: Boolean = false): Boolean =
        when (settings.effectDensity) {
            EffectDensity.SOBER -> slot.dropBeat != null
            EffectDensity.BALANCED -> isStrong(index, slot, visibleKills, flick) || slot.held
            EffectDensity.HEAVY -> true
        }

    /**
     * Score musical d'un temps d'ancrage dans un slot : attaque, note qui ressort ([MusicAnalysis.salience] : le kill se
     * pose sur la note de piano qu'on entend, pas sur le temps régulier d'à côté), premier temps de mesure, un peu tard
     * dans le plan.
     */
    private fun anchorScore(music: MusicAnalysis, slot: CutSlot, beat: Int, accentBonus: Double = 0.0): Double =
        music.beatAccent[beat.coerceIn(0, music.beatAccent.lastIndex)] +
            SALIENCE_WEIGHT * music.salience.getOrElse(beat) { 0.0 } +
            (if (music.isDownbeat(beat)) 0.4 else 0.0) +
            0.15 * (beat - slot.startBeat).toDouble() / slot.beats +
            // Préférence apprise des kills posés à la main sur la musique : les temps qui frappent ([MusicPins]).
            accentBonus * music.strength(beat)

    /**
     * Position du kill commune à tous les plans de même longueur d'une section : des coupes qui se suivent avec le même
     * timing donnent de l'élan (le kill tombe toujours au même endroit du plan).
     */
    internal fun preferredOffsets(slots: List<CutSlot>, music: MusicAnalysis, minLeadBeats: Int, minTailBeats: Int): Map<Pair<Int, Int>, Int> =
        slots.filter { it.dropBeat == null }.groupBy { it.section to it.beats }.mapNotNull { (key, group) ->
            val offsets = minLeadBeats..(key.second - minTailBeats)
            if (offsets.isEmpty()) return@mapNotNull null
            key to offsets.maxBy { offset -> group.sumOf { anchorScore(music, it, it.startBeat + offset) } }
        }.toMap()

    /**
     * Taille un clip pour remplir exactement son slot : le kill d'ancrage tombe sur le temps le plus accentué du slot
     * (ou sur la drop), le ralenti n'est gardé que s'il tient, les kills précédents sont ramenés sur un temps par une
     * légère rampe de vitesse, la source est étendue ou coupée, gelée si elle manque.
     */
    internal fun clipFor(
        assignment: Pair<CutSlot, KillGroup>,
        music: MusicAnalysis,
        settings: MontageSettings,
        minLeadBeats: Int,
        minTailBeats: Int,
        preferredOffset: Int? = null,
        allowSlow: Boolean = true,
        aim: AimFit = AimFit.NONE,
    ): MontageClip {
        val (slot, group) = assignment
        val media = group.media
        val cuts = settings.cuts
        val slotStart = music.beatTime(slot.startBeat)
        val slotEnd = music.beatTime(slot.endBeat)
        val anchor = group.kills.last()

        // Réaction (phrase, rire) après le dernier kill : le clip doit durer jusqu'à sa fin.
        val reaction = group.protectedSegments.filter { it.end > anchor }.maxOfOrNull { it.end - anchor } ?: Duration.ZERO
        // Coupe posée à la main : tout temps intérieur au plan peut porter le kill (la source choisie fixe le contexte).
        val candidates = if (group.cut != null && !group.cut.isEmpty) (slot.startBeat + 1)..(slot.endBeat - 1)
        else (slot.startBeat + minLeadBeats)..(slot.endBeat - minTailBeats)
        fun fits(b: Int) = music.beatTime(b) - slotStart >= group.span + cuts.minLead && slotEnd - music.beatTime(b) >= reaction + cuts.minTail
        val preferred = preferredOffset?.let { slot.startBeat + it }
        // Raccords visée sur visée que la place du kill rend possibles : assez peu de temps de part et d'autre du kill
        // pour que le ralenti tienne dans la visée. Jamais au prix d'un kill ou d'une réaction coupés.
        fun matches(b: Int): Double {
            if (!fits(b)) return 0.0
            val at = music.beatTime(b)
            return (if (aim.pre != null && at - slotStart in aim.pre) MATCH_BONUS else 0.0) +
                (if (aim.post != null && slotEnd - at in aim.post) MATCH_BONUS else 0.0)
        }
        val bestMatch = candidates.maxOfOrNull(::matches) ?: 0.0
        val single = slot.beats == 1
        // Longueurs avant et après le kill apprises des coupes de l'utilisateur : le temps qui s'en approche le plus.
        fun preferred(at: Duration): Double {
            val period = music.beatPeriod
            val lead = cuts.preferredLead?.let { -PREFERRED_WEIGHT * minOf(1.0, abs(((at - slotStart) - it) / period)) } ?: 0.0
            val tail = cuts.preferredTail?.let { -PREFERRED_WEIGHT * minOf(1.0, abs(((slotEnd - at) - it) / period)) } ?: 0.0
            return lead + tail
        }
        /** Place avant et après le kill tombé à [at] : de quoi montrer les kills d'avant et finir la réaction. */
        // Coupe posée à la main : le temps où la source choisie remplit sa place sans ralentir ni accélérer au-delà de ×2.
        val cutPre = group.cut?.start?.let { anchor - it }
        val cutPost = group.cut?.end?.let { it - anchor }
        fun cutFits(at: Duration): Double {
            val preOk = cutPre == null || (at - slotStart) in (cutPre / ClipMarkers.MAX_FACTOR)..(cutPre / ClipMarkers.MIN_FACTOR)
            val postOk = cutPost == null || (slotEnd - at) in (cutPost / ClipMarkers.MAX_FACTOR)..(cutPost / ClipMarkers.MIN_FACTOR)
            return if (preOk && postOk) CUT_FIT_BONUS else 0.0
        }
        fun room(at: Duration) = (if (at - slotStart >= group.span + cuts.minLead) 0.3 else 0.0) +
            (if (slotEnd - at >= reaction + cuts.minTail) 0.3 else 0.0) + preferred(at) + cutFits(at)
        // Épinglé sur un temps par l'utilisateur : celui-là, même s'il coupe le début du plan.
        // Le temps le plus proche de l'épingle, dans le plan quand elle y tombe : un temps de coupe ajouté juste après
        // le kill (plan court du suivant, KillLayout) appartient au plan suivant, il ne doit pas lui voler son ancrage.
        val pinned = (group.pin as? MontagePin.At)?.let { pin ->
            val global = MontageEdits.nearestBeat(music, pin.music)
            val inside = pin.music >= slotStart && pin.music < slotEnd
            if (!inside || global in slot.startBeat until slot.endBeat) global
            else (slot.startBeat until slot.endBeat).minByOrNull { (music.beatTime(it) - pin.music).absoluteValue } ?: global
        }
        val onBeat = when {
            pinned != null && pinned >= slot.startBeat && pinned < slot.endBeat -> pinned
            single -> slot.startBeat
            slot.dropBeat != null && slot.dropBeat in candidates -> slot.dropBeat
            candidates.isEmpty() -> slot.startBeat + maxOf(1, slot.beats / 2)
            preferred != null && group.cut == null && preferred in candidates && fits(preferred) && matches(preferred) >= bestMatch -> preferred
            else -> candidates.maxBy { b -> anchorScore(music, slot, b, cuts.accentBonus) + matches(b) + room(music.beatTime(b)) }
        }
        // Contretemps syncopé du plan mieux noté que le temps retenu (même notation, sans le bonus du premier temps de
        // mesure) : le kill y tombe, les coupes restent sur les temps. Pas sur la drop (son temps est la promesse du
        // montage), ni sur un plan d'un temps, ni quand la place du kill sert un raccord. Seul le contretemps qui suit
        // le temps retenu était examiné : 1 kill sur 19 sur « Big Dawgs », les temps venant presque toujours du
        // décalage commun de la section ([preferredOffsets]).
        val half = if (!settings.cuts.offbeatKills || single || slot.dropBeat != null || bestMatch > 0.0 || pinned != null) {
            null
        } else {
            val beatValue = anchorScore(music, slot, onBeat) + room(music.beatTime(onBeat))
            (slot.startBeat until slot.endBeat).filter { b ->
                music.isSyncopated(b) && music.halfTime(b) - slotStart >= cuts.minLead && slotEnd - music.halfTime(b) >= cuts.minTail &&
                    b + 1 <= slot.endBeat - minTailBeats
            }.map { b ->
                val position = (b + 0.5 - slot.startBeat) / slot.beats
                b to music.halfAccent[b] + 0.15 * position + room(music.halfTime(b))
            }.filter { it.second > beatValue }.maxByOrNull { it.second }?.first
        }
        val anchorBeat = half ?: onBeat
        val anchorHalf = half != null
        val onTime = if (anchorHalf) music.halfTime(anchorBeat) else music.beatTime(anchorBeat)
        // Calage du temps (à la main ou appris pour la musique) : le kill avant ou après son temps, les coupes restent sur
        // les temps. Jamais hors du plan : un kill qui ouvre le plan ne passe pas avant sa coupe.
        // Épinglé sur un instant du morceau : le kill y tombe exactement, même entre deux temps (le temps le plus proche
        // porte le plan, le décalage fait le reste). Sinon le décalage posé à la main, ou appris pour la musique.
        val pinShift = (group.pin as? MontagePin.At)?.takeIf { pinned != null && anchorBeat == pinned && !anchorHalf }?.let { it.music - onTime }
        // Plan très court (kills posés à quelques images l'un de l'autre) : la marge d'après le kill peut manquer.
        val beatShift = (pinShift ?: group.beatShift ?: music.killShift).coerceIn(slotStart - onTime, maxOf(slotStart - onTime, slotEnd - onTime - MIN_AFTER_SHIFT))
        val anchorTime = onTime + beatShift
        val preOut = anchorTime - slotStart
        val postOut = slotEnd - anchorTime

        // Ralenti autour du kill d'ancrage, seulement s'il tient dans le slot : la vitesse descend par paliers avant le
        // kill, et le plein régime revient sur un temps (la relance tombe avec la musique).
        val slowSettings = settings.slowMotion
        // Montage des morts : le placement a réservé ralenti et gel ([MontageSettings.forFails]) ; ici, seules les marges
        // de part et d'autre comptent encore.
        val leadNeed = if (settings.fails.enabled) settings.fails.minLead else cuts.minLead
        val tailNeed = if (settings.fails.enabled) settings.fails.minTail else cuts.minTail
        val speeds = mutableListOf<SpeedSegment>()
        var sb = Duration.ZERO
        var sa = Duration.ZERO
        var outBefore = Duration.ZERO
        var outAfter = Duration.ZERO
        if (slowSettings.enabled && allowSlow) {
            val f = slowSettings.factor
            val before = minOf(slowSettings.before, anchor - media.bounds.start).coerceAtLeast(Duration.ZERO)
            val maxAfter = minOf(slowSettings.after, media.duration - anchor).coerceAtLeast(Duration.ZERO)
            // Le plus long ralenti dont la sortie finit sur un temps, sans dépasser le budget ni déborder du slot.
            val snapped = if (slowSettings.snapToBeat) {
                (1..(slot.endBeat - anchorBeat)).lastOrNull { k ->
                    val out = music.beatTime(anchorBeat + k) - anchorTime
                    out * f <= maxAfter && postOut - out >= tailNeed
                }?.let { (music.beatTime(anchorBeat + it) - anchorTime) * f }
            } else {
                null
            }
            val after = snapped ?: maxAfter
            val steps = slowCurve(anchor, before, after, f, slowSettings.rampSteps)
            val pre = steps.fold(Duration.ZERO) { acc, s ->
                acc + (minOf(s.range.end, anchor) - s.range.start).coerceAtLeast(Duration.ZERO) / s.factor
            }
            if (steps.isNotEmpty() && preOut >= pre + leadNeed && postOut >= after / f + tailNeed) {
                speeds += steps
                sb = before
                sa = after
                outBefore = pre
                outAfter = after / f
            }
        }

        // Montage des morts : l'image se fige juste après le ralenti (une image de la source étirée, la longueur du plan
        // ne bouge pas), seulement si la place reste pour finir le plan.
        val freeze = if (settings.fails.enabled) settings.fails.freeze else Duration.ZERO
        if (freeze.isPositive()) {
            val at = anchor + sa
            if (postOut - outAfter >= freeze + tailNeed && at + FREEZE_SOURCE <= media.duration) {
                speeds += SpeedSegment(TimeRange(at, at + FREEZE_SOURCE), FREEZE_SOURCE / freeze, SpeedKind.FREEZE)
                sa += FREEZE_SOURCE
                outAfter += freeze
            }
        }

        // Sans rampe : début de la source, kills visibles.
        val plainStart = anchor - sb - (preOut - outBefore)
        val visible = group.kills.filter { it >= plainStart }

        // Rampes de vitesse : chaque kill visible précédent est ramené sur le temps le plus proche (vitesse ±maxChange).
        var firstOut = preOut
        val ramp = settings.speedRamp
        if (ramp.enabled && visible.size > 1) {
            var nextKill = anchor
            var nextOut = preOut
            for (j in visible.size - 2 downTo 0) {
                val k = visible[j]
                val last = j == visible.size - 2
                val segEnd = if (last) anchor - sb else nextKill
                val segEndOut = if (last) nextOut - outBefore else nextOut
                val gap = segEnd - k
                val wanted = segEndOut - gap
                var out = wanted
                if (gap >= MIN_RAMP_GAP) {
                    // Frappes à portée d'une rampe : la plus forte, au moindre changement de vitesse. Sans les
                    // contretemps, simplement le temps le plus proche.
                    val hits = if (ramp.onHits) music.hits(slot.startBeat, anchorBeat)
                    else music.hits(slot.startBeat, anchorBeat).filter { it.onBeat }
                    val best = hits.mapNotNull { hit ->
                        val at = hit.at - slotStart
                        if (at < cuts.minLead / 2 || at >= segEndOut) return@mapNotNull null
                        val factor = gap / (segEndOut - at)
                        if (abs(factor - 1) > ramp.maxChange) return@mapNotNull null
                        val value = if (ramp.onHits) hit.strength * (if (hit.onBeat) 1.0 else OFF_BEAT_DISCOUNT) - RAMP_COST * abs(factor - 1)
                        else -abs(factor - 1)
                        Triple(at, factor, value)
                    }.maxByOrNull { it.third }
                    if (best != null) {
                        val (at, factor) = best
                        if (abs(factor - 1) > 1e-3) speeds += SpeedSegment(TimeRange(k, segEnd), factor)
                        out = at
                    }
                }
                nextKill = k
                nextOut = out
            }
            firstOut = nextOut
        }
        speeds.sortBy { it.range.start }

        var start = (if (ramp.enabled && visible.size > 1) visible.first() - firstOut else plainStart)
        var end = anchor + sa + (postOut - outAfter)
        val padBefore = (media.bounds.start - start).coerceAtLeast(Duration.ZERO)
        val padAfter = (end - media.duration).coerceAtLeast(Duration.ZERO)
        start = start.coerceAtLeast(media.bounds.start)
        end = end.coerceAtMost(media.duration)
        // Repères posés à la main (coupes, sections) : la source s'y plie, le plan garde sa longueur.
        return ClipMarkers.fit(
            MontageClip(
                group, slot, anchorBeat, anchor, start, end, padBefore, padAfter, speeds, slotEnd - slotStart,
                leadIn = if (single) cuts.minLead else Duration.ZERO, anchorHalf = anchorHalf, beatShift = beatShift,
            ),
        )
    }

    /** Poids de la longueur apprise dans le choix du temps du kill (de chaque côté, au plus un écart d'un temps). */
    private const val PREFERRED_WEIGHT = 0.2

    /** Une coupe posée à la main tenue passe devant toute autre raison de placer le kill. */
    private const val CUT_FIT_BONUS = 10.0

    /** Image au moins après un kill décalé de son temps : le plan le montre toujours. */
    private val MIN_AFTER_SHIFT = 20.milliseconds

    /** Source étirée en image figée (montage des morts) : une image à 60 img/s, sans risque d'en montrer deux. */
    internal val FREEZE_SOURCE = 16.milliseconds

    /**
     * Paliers du ralenti : la vitesse descend de 1 vers [factor] sur [before] (durée source, juste avant le kill), puis
     * reste au plus lent sur [after]. Un seul palier redonne l'ancien changement de vitesse net. Les paliers voisins de
     * même vitesse sont fusionnés : le dernier de la descente est déjà au plus lent.
     */
    internal fun slowCurve(anchor: Duration, before: Duration, after: Duration, factor: Double, steps: Int): List<SpeedSegment> {
        val raw = mutableListOf<SpeedSegment>()
        val n = steps.coerceAtLeast(1)
        if (before.isPositive()) {
            val slice = before / n
            for (i in 0 until n) {
                val f = 1.0 - (1.0 - factor) * (i + 1) / n
                raw += SpeedSegment(TimeRange(anchor - before + slice * i, anchor - before + slice * (i + 1)), f, SpeedKind.SLOW)
            }
        }
        if (after.isPositive()) raw += SpeedSegment(TimeRange(anchor, anchor + after), factor, SpeedKind.SLOW)
        val merged = mutableListOf<SpeedSegment>()
        for (seg in raw) {
            val last = merged.lastOrNull()
            if (last != null && abs(last.factor - seg.factor) < 1e-9 && last.range.end == seg.range.start) {
                merged[merged.lastIndex] = last.copy(range = TimeRange(last.range.start, seg.range.end))
            } else {
                merged += seg
            }
        }
        return merged.filter { it.range.length.isPositive() && abs(it.factor - 1.0) > 1e-9 }
    }

    private fun beatsCeil(d: Duration, period: Duration): Int = ceil((d / period) - 1e-9).toInt().coerceAtLeast(0)
}
