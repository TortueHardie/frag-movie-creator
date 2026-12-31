package dev.highlights.montage

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Les repères proposés d'un morceau écouté piste par piste ([SongPins]) : le plan automatique dit quel passage du morceau
 * prendre, combien de temps, et garde sa vitrine d'ouverture ; où les kills tombent vient de ce qu'on y entend.
 */
object SongIntents {
    /** Plus long que cela sans kill (« BACK2BACK » avant sa drop) : des plans de partie, pas un plan tenu. */
    val FILL_AFTER = 5.seconds

    /** Ce que vaut une seconde sans kill face à la force d'un repère, quand il y a plus de repères que de kills. */
    private const val GAP_WEIGHT = 0.25

    /**
     * La même, dans le calme d'avant les claps : ses kills vont aux claps, il en garde juste assez pour ne pas rester vide
     * (« Bleed It Out » : quatre kills dans les cinq premières secondes pendant qu'un clap sur deux passait sans kill).
     */
    private const val CALM_GAP_WEIGHT = 0.1

    /**
     * Sous cette part des plans de kills du plan automatique, le passage n'a pas de quoi les porter : le plan automatique reste,
     * au lieu de perdre des kills. Mesuré sur huit morceaux (8, 20 et 40 kills, 30 et 60 s) : au moins 0,6 partout, sauf
     * « BACK2BACK » pris depuis son début avec 8 kills (un seul repère : le passage s'arrête avant la drop).
     */
    private const val ENOUGH = 0.5

    /** Un passage calme reste sans kill s'il ne prend pas plus que cette part du montage : dans un court, on ne verrait que lui. */
    private const val CALM_SHARE = 0.2

    /** En dessous, une rafale n'en est pas une. */
    private const val MIN_BURST = 4

    /** Essais de [plan] pour donner une place à chaque kill. */
    private const val TRIES = 3

    /**
     * Le plan de [auto] refait sur les repères de [map], et ces repères ; null s'ils ne portent pas assez de kills ([ENOUGH]).
     * Un double kill rapide peut prendre deux repères à lui seul : un autre kill resterait alors sans place, on remet donc
     * autant de repères qu'il manque de plans tant que cela en fait gagner.
     *
     * Un refrain entier au rythme d'un repère par temps n'a pas de plan long où mettre les kills peu lisibles
     * ([IntentAssignment.hurried] ; « BACK2BACK » : deux restaient) : ils sortent un par un, le moins lisible d'abord, et le
     * repère le plus faible avec eux, ce qui donne plus de temps à un voisin. Les repères sont proposés, pas posés à la main.
     */
    fun plan(auto: MontagePlan, map: SongPinMap, groups: List<KillGroup>): Pair<MontagePlan, MusicIntents>? {
        var kept = groups
        var result = fit(auto, map, kept) ?: return null
        while (true) {
            val hardest = IntentLayout.assign(kept, auto.music, result.second, auto.settings).hurried.firstOrNull() ?: return result
            kept = kept.filter { it != hardest }
            result = fit(auto, map, kept) ?: return result
        }
    }

    private fun fit(auto: MontagePlan, map: SongPinMap, groups: List<KillGroup>): Pair<MontagePlan, MusicIntents>? {
        val opened = JumpCuts.showcase(auto)
        var best: Pair<MontagePlan, MusicIntents>? = null
        var count = groups.size
        repeat(TRIES) {
            val intents = propose(opened, map, count) ?: return@repeat
            val plan = IntentLayout.plan(groups, auto.music, auto.settings, intents)
            if (shots(plan) > (best?.let { shots(it.first) } ?: 0)) best = plan to intents
            val missing = groups.size - shots(plan)
            if (missing <= 0 || intents.killMarks.size < count) return best?.takeIf { enough(it.first, auto) }
            count += missing
        }
        return best?.takeIf { enough(it.first, auto) }
    }

    private fun shots(plan: MontagePlan) = plan.clips.count { !it.showcase }

    /** Assez de kills placés, et pas un montage de quelques secondes : sous la durée minimale, jamais plus court que [auto]. */
    private fun enough(plan: MontagePlan, auto: MontagePlan) =
        shots(plan) > shots(auto) * ENOUGH && plan.duration >= minOf(auto.settings.length.min, auto.duration)

    /** [auto] : le plan automatique, vitrine comprise ; [groups] : groupes de kills disponibles. Null : trop peu de repères dans le passage ([ENOUGH]). */
    fun propose(auto: MontagePlan, map: SongPinMap, groups: Int): MusicIntents? {
        val music = auto.music
        val base = IntentLayout.propose(auto)
        val from = music.beatTime(auto.clips.first { !it.showcase }.slot.startBeat)
        // Le dernier kill garde sa fin dans le passage.
        val to = music.beatTime(auto.endBeat) - music.beatPeriod * KillLayout.TAIL_BEATS
        val pins = waves(map, from, to, groups)
        if (pins.size <= auto.clips.count { !it.showcase } * ENOUGH) return null
        var id = 1
        val kills = pins.map { IntentMark(id++, IntentKind.KILL, it.at, strength = it.strength) }
        // Autant de ralentis que le plan automatique, aux repères qui ont la place d'en montrer un.
        val roomy = kills.filterIndexed { i, m -> kills.getOrNull(i + 1)?.let { it.at - m.at >= music.beatPeriod * 2 } ?: true }
        val slows = base.of(IntentKind.SLOW).mapNotNull { s -> roomy.minByOrNull { (it.at - s.at).absoluteValue } }.distinct()
            .map { IntentMark(id++, IntentKind.SLOW, it.at) }
        val transitions = base.of(IntentKind.TRANSITION).filter { it.at > pins.first().at }.map { it.copy(id = id++) }
        val edges = listOf(from) + pins.map { it.at }
        val gaps = edges.zipWithNext().filter { (a, b) -> b - a > FILL_AFTER }.map { (a, b) -> IntentRange(a, b) }
        return MusicIntents((kills + slows + transitions).sortedBy { it.at }, joined(base.showcases + gaps), ExtraMarks.EMPTY)
    }

    /**
     * Les repères de [from] à [to], pour [groups] groupes de kills. Des vagues plutôt qu'un débit égal (« DRIP », 31/12) : les
     * calmes se vident, et les kills qui restent une fois tous les autres repères servis vont aux rafales. Sans kills en
     * trop, pas de rafale : les morceaux déjà jugés avec peu de kills gardent leurs repères.
     */
    internal fun waves(map: SongPinMap, from: Duration, to: Duration, groups: Int): List<SongPin> {
        val calms = map.calms.filter { it.end > from && it.start < to && minOf(it.end, to) - maxOf(it.start, from) <= (to - from) * CALM_SHARE }
        fun open(p: SongPin) = p.at in from..to && calms.none { p.at >= it.start - EDGE && p.at < it.end - EDGE }
        val pins = thin(map.pins.filter(::open), groups, from).toMutableList()
        for (burst in map.bursts) {
            val free = burst.pins.filter { p -> open(p) && pins.none { (it.at - p.at).absoluteValue < EDGE } }
            val spare = minOf(groups - pins.size, free.size)
            if (spare >= MIN_BURST) pins += if (burst.toEnd) free.takeLast(spare) else free.take(spare)
        }
        return pins.sortedBy { it.at }
    }

    /** Marge d'un instant à l'autre : un repère posé sur la frappe qui ouvre ou ferme un passage. */
    private val EDGE = 100.milliseconds

    /**
     * Au plus [count] repères : on retire d'abord les plus faibles, et parmi eux ceux qui laissent le moins de vide, pour
     * que les kills restent répartis au lieu de s'arrêter en route. [start] : début du passage, le vide d'avant le premier compte.
     */
    internal fun thin(pins: List<SongPin>, count: Int, start: Duration? = null): List<SongPin> {
        val kept = pins.sortedBy { it.at }.toMutableList()
        while (kept.size > count.coerceAtLeast(1)) {
            kept.removeAt(
                kept.indices.minBy { i ->
                    val gap = kept.getOrElse(i + 1) { kept[i] }.at - (kept.getOrNull(i - 1)?.at ?: start ?: kept[i].at)
                    IntentLayout.PIN_SCALE * kept[i].strength + (if (kept[i].strength <= SongPins.OPTIONAL) CALM_GAP_WEIGHT else GAP_WEIGHT) * (gap / 1.seconds)
                },
            )
        }
        return kept
    }

    /** Plages qui se touchent réunies : la vitrine d'ouverture et l'attente du premier kill n'en font qu'une. */
    private fun joined(ranges: List<IntentRange>): List<IntentRange> = ranges.sortedBy { it.start }.fold(emptyList()) { out, r ->
        val last = out.lastOrNull()
        if (last != null && r.start <= last.end) out.dropLast(1) + last.copy(end = maxOf(last.end, r.end)) else out + r
    }
}
