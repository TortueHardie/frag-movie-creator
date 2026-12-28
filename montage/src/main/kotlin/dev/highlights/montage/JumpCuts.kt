package dev.highlights.montage

import dev.highlights.core.model.CutSettings
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import dev.highlights.montage.MontagePlanner.plan
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.ceil
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/**
 * Retouches d'un montage déjà calé : temps morts coupés sur un temps du morceau, plans de présentation.
 */
object JumpCuts {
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
}
