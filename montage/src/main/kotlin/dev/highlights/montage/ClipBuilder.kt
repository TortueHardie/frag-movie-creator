package dev.highlights.montage

import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.FailMontage
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.TimeRange
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Un groupe de kills posé dans son créneau : quel kill sur quel temps, début et fin dans la capture, ralentis et rampes.
 */
object ClipBuilder {
    /** Écart minimal entre deux kills pour tenter une rampe de vitesse. */
    private val MIN_RAMP_GAP = 200.milliseconds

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
     * Prix d'un raccord visée sur visée rendu possible par la place du kill dans son plan, en force de frappe : un peu
     * plus qu'un premier temps de mesure, moins qu'une attaque franchement plus forte.
     */
    private const val MATCH_BONUS = 0.8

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
        val clip = cutClip(assignment, music, settings, minLeadBeats, minTailBeats, preferredOffset, allowSlow, aim)
        return endAlive(clip) ?: (if (clip.slow != null) endAlive(cutClip(assignment, music, settings, minLeadBeats, minTailBeats, preferredOffset, false, aim)) else null) ?: clip
    }

    /**
     * Le plan [c] fini avant la mort du joueur ([KillGroup.alive]) : la source d'entre le kill (ou la fin de son ralenti)
     * et la mort, ralentie pour remplir la place. Sans cela, le plan courait jusqu'à la coupe suivante et montrait le
     * corps au sol près de 2 s (29/12). Null si elle est trop courte même au plus lent.
     */
    private fun endAlive(c: MontageClip): MontageClip? {
        val alive = c.anchor + (c.group.alive ?: return c)
        if (c.end <= alive) return c
        val from = c.speeds.filter { it.range.end > c.anchor }.maxOfOrNull { it.range.end } ?: c.anchor
        val room = c.outputLength - c.toOutput(from)
        if (!room.isPositive()) return null
        // Trop court d'un rien : la marge d'avant la mort sert, jamais la mort elle-même.
        val end = maxOf(alive, from + room * KillGroup.MIN_ALIVE_FACTOR)
        if (end > alive && end >= (c.group.diedAt ?: return null)) return null
        val factor = (end - from) / room
        // Franchement ralenti : le son suit la règle des ralentis (fondu), pas celle des rampes (étiré).
        val kind = if (factor < ALIVE_SLOW_UNDER) SpeedKind.SLOW else SpeedKind.RAMP
        return c.copy(end = end, padAfter = Duration.ZERO, speeds = c.speeds + SpeedSegment(TimeRange(from, end), factor, kind))
    }

    private fun cutClip(
        assignment: Pair<CutSlot, KillGroup>,
        music: MusicAnalysis,
        settings: MontageSettings,
        minLeadBeats: Int,
        minTailBeats: Int,
        preferredOffset: Int?,
        allowSlow: Boolean,
        aim: AimFit,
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
        // Le joueur meurt juste après : le kill tombe plus tard dans son plan, pour que la coupe arrive avant sa mort.
        fun dying(at: Duration) = group.alive?.let { DYING_COST * ((slotEnd - at - it) / music.beatPeriod).coerceAtLeast(0.0) } ?: 0.0
        fun room(at: Duration) = (if (at - slotStart >= group.span + cuts.minLead) 0.3 else 0.0) +
            (if (slotEnd - at >= reaction + cuts.minTail) 0.3 else 0.0) + preferred(at) + cutFits(at) - dying(at)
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
            preferred != null && group.cut == null && preferred in candidates && fits(preferred) && dying(music.beatTime(preferred)) == 0.0 && matches(preferred) >= bestMatch -> preferred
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
        // Kills d'avant posés chacun sur son repère : tous à l'écran, même si la rampe doit accélérer pour les y amener.
        val earlier = group.earlierPins.takeIf { pinShift != null && it.size == group.kills.size - 1 && outBefore == Duration.ZERO }.orEmpty()
        val visible = if (earlier.isNotEmpty()) group.kills else group.kills.filter { it >= plainStart }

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
                val own = earlier.getOrNull(j)?.let { it - slotStart }
                if (own != null && !own.isNegative() && own < segEndOut) {
                    val factor = gap / (segEndOut - own)
                    if (abs(factor - 1) > 1e-3) speeds += SpeedSegment(TimeRange(k, segEnd), factor)
                    out = own
                } else if (gap >= MIN_RAMP_GAP) {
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

    /** Prix d'un temps de plan passé après la mort du joueur : plus que tout accent de la musique. */
    private const val DYING_COST = 5.0

    /** Vitesse sous laquelle la fin d'un plan écourté par la mort compte comme un ralenti. */
    private const val ALIVE_SLOW_UNDER = 0.85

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
}
