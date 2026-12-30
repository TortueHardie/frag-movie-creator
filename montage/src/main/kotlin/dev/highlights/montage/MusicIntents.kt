package dev.highlights.montage

import dev.highlights.core.HighlightsException
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.SpeedRampEffect
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Sortes de repères d'intention de l'étape 1 de « Montage sur la musique » (demande du 20/11 : l'étape 1 dit seulement
 * « je veux un kill ici, une coupe ici, la vitrine ici… », sans dire quel kill) :
 * - [KILL] : un kill tombe ici ;
 * - [MULTI] : un multi-kill tombe ici (son dernier kill), un repère qui vaut plusieurs kills ;
 * - [CUT] : un plan commence ici ;
 * - [SLOW] : le kill du plan qui contient cet instant passe au ralenti ;
 * - [TRANSITION] : la coupe la plus proche de cet instant se fait par une transition (whip pan).
 */
enum class IntentKind {
    KILL, MULTI, CUT, SLOW, TRANSITION;

    /** Repère qui reçoit un kill à l'étape 2. */
    val takesKill: Boolean get() = this == KILL || this == MULTI
}

/**
 * Un repère posé sur le morceau : [at] instant du morceau ; [byHand] : posé ou touché par l'utilisateur ; [strength]
 * (0..1) : ce qu'il vaut d'après les pistes du morceau ([SongPin]), null : d'après la force de son temps.
 */
data class IntentMark(val id: Int, val kind: IntentKind, val at: Duration, val byHand: Boolean = false, val strength: Double? = null)

/** Plage de la vitrine (instants du morceau) : plans de partie sans kill. */
data class IntentRange(val start: Duration, val end: Duration, val byHand: Boolean = false)

/** Repères « kill » en trop (plus que de kills) : en plans de vitrine ([SHOWCASE], choix du 20/11) ou laissés vides. */
enum class ExtraMarks { SHOWCASE, EMPTY }

/**
 * Les intentions de l'étape 1 ([marks], [showcases] : plages sans kill, autant qu'on veut, [extras]) et les choix faits à l'étape 2 ([fixed] : repère → kill
 * mis là à la main, échangé ou déplacé). L'étape 2 ([IntentLayout.plan]) choisit les kills des autres repères.
 */
data class MusicIntents(
    val marks: List<IntentMark>,
    val showcases: List<IntentRange> = emptyList(),
    val extras: ExtraMarks = ExtraMarks.SHOWCASE,
    val fixed: Map<Int, KillRef> = emptyMap(),
) {
    val killMarks: List<IntentMark> get() = marks.filter { it.kind.takesKill }.sortedBy { it.at }

    fun of(kind: IntentKind): List<IntentMark> = marks.filter { it.kind == kind }.sortedBy { it.at }

    val nextId: Int get() = (marks.maxOfOrNull { it.id } ?: 0) + 1
}

/**
 * Qui va sur quel repère : [byMark] (un multi-kill sur un petit groupe de repères rapprochés les prend tous), [laid] les groupes et
 * l'instant de leur dernier kill, [extras] les repères « kill » restés sans kill, [hurried] les kills peu lisibles restés sur un
 * plan d'un temps faute d'échange possible ([ClearShots]), le moins lisible d'abord.
 */
data class IntentAssignment(
    val byMark: Map<Int, KillGroup>,
    val laid: List<Pair<KillGroup, Duration>>,
    val extras: List<IntentMark>,
    val hurried: List<KillGroup> = emptyList(),
)

/**
 * Étape 2 de « Montage sur la musique » : quel kill va sur quel repère, puis les plans construits autour
 * ([KillLayout.plan]) avec coupes, vitrine, ralentis et transitions là où les repères les demandent.
 */
object IntentLayout {
    /** Repères « kill » à ce nombre de temps ou moins : un groupe de repères rapprochés, un multi-kill de préférence. */
    const val CLUSTER_BEATS = 1.0

    /** Marge pour des repères aimantés à un temps d'écart exactement. */
    val CLUSTER_SLACK = 5.milliseconds

    /** Un kill à cet écart de son repère y tombe à l'oreille : pas besoin de rampe pour dire que l'écart est le même. */
    val PERFECT = 40.milliseconds

    /** Valeur d'un repère sur la drop (ou à un temps d'elle) en plus de la force de son temps. */
    const val DROP_BONUS = 1.0

    /** Un repère de force 1 vaut un temps le plus fort posé sur la drop (1 + [DROP_BONUS]). */
    const val PIN_SCALE = 1 + DROP_BONUS

    /**
     * Les kills de [groups] répartis sur les repères de [intents] :
     * - d'abord les repères où l'utilisateur a mis un kill à l'étape 2 ([MusicIntents.fixed]) ;
     * - puis les multi-kills, les meilleurs d'abord : sur les repères « multi-kill », puis là où des repères qui se
     *   suivent ont le même écart que leurs kills ([fits], à [maxChange] près) : chaque kill tombe alors sur son repère,
     *   sans en laisser un muet (demande du 30/12) ;
     * - puis les autres multi-kills sur les repères « multi-kill » et les groupes de repères
     *   rapprochés ([CLUSTER_BEATS]) les plus forts ; sans multi-kill, ces repères prennent chacun un kill. Une longue
     *   rafale s'ouvre sur le multi-kill, un repère par kill, et continue en kills seuls ;
     * - enfin les meilleurs groupes restants sur les repères les plus forts (force du temps, la drop en prime).
     */
    fun assign(groups: List<KillGroup>, music: MusicAnalysis, intents: MusicIntents, varietyGap: Duration = Duration.ZERO, maxChange: Double = SpeedRampEffect().maxChange): IntentAssignment {
        val period = music.beatPeriod
        val free = groups.sortedByDescending { it.rank }.toMutableList()
        val byMark = mutableMapOf<Int, KillGroup>()
        val laid = mutableListOf<Pair<KillGroup, Duration>>()
        val marks = intents.killMarks
        fun value(m: IntentMark): Double {
            m.strength?.let { return PIN_SCALE * it }
            val b = music.beats.indices.minByOrNull { (music.beats[it] - m.at).absoluteValue } ?: return 0.0
            return music.strength(b) + (if (kotlin.math.abs(b - music.dropBeat) <= 1) DROP_BONUS else 0.0)
        }
        fun take(g: KillGroup, target: List<IntentMark>) {
            free.remove(g)
            target.forEach { byMark[it.id] = g }
            laid += g to target.last().at
        }
        // Les choix de l'étape 2 d'abord.
        for (m in marks) {
            val ref = intents.fixed[m.id] ?: continue
            val g = free.firstOrNull { g -> g.kills.any { ref.matches(g.media, g.detectedOf(it)) } } ?: continue
            take(g, listOf(m))
        }
        val open = marks.filter { it.id !in byMark }
        for (m in open.filter { it.kind == IntentKind.MULTI }.sortedByDescending(::value)) {
            take(free.firstOrNull { it.kills.size >= 2 } ?: break, listOf(m))
        }
        // Une coupe demandée entre deux repères : deux plans, donc pas un seul multi-kill pour les deux.
        val cuts = intents.of(IntentKind.CUT).map { it.at }
        fun parted(a: IntentMark, b: IntentMark) = cuts.any { it > a.at && it <= b.at }
        // Repères voisins (aucun autre entre eux : il resterait sans kill) au même écart que les kills d'un multi-kill.
        val matched = mutableSetOf<Int>()
        for (g in free.filter { it.kills.size >= 2 }) {
            val place = marks.windowed(g.kills.size).filter { w -> w.all { it.id !in byMark && it.kind == IntentKind.KILL } && !parted(w.first(), w.last()) && fits(g, w.map { it.at }, maxChange) }
                .maxWithOrNull(compareBy<List<IntentMark>> { w -> w.maxOf(::value) }.thenBy { w -> -misfit(g, w.map { it.at }) }) ?: continue
            free.remove(g)
            val own = g.copy(earlierPins = place.dropLast(1).map { it.at })
            place.forEach { byMark[it.id] = own }
            matched += place.map { it.id }
            laid += own to place.last().at
        }
        // Groupes de repères : un repère « multi-kill », ou des repères « kill » rapprochés.
        val targets = mutableListOf<List<IntentMark>>()
        var run = mutableListOf<IntentMark>()
        // Suites de repères rapprochés dont un multi-kill a déjà pris une partie : le reste est trop court pour un autre,
        // sauf en tête s'il y a la place.
        fun close(a: IntentMark, b: IntentMark) = b.at - a.at <= period * CLUSTER_BEATS + CLUSTER_SLACK && !parted(a, b)
        val cutUp = mutableSetOf<Int>()
        var chain = mutableListOf<IntentMark>()
        for ((i, m) in marks.withIndex()) {
            chain += m
            if (i == marks.lastIndex || !close(m, marks[i + 1])) {
                if (chain.any { it.id in matched }) cutUp += chain.map { it.id }
                chain = mutableListOf()
            }
        }
        for (m in open) {
            if (m.id in byMark) continue
            val last = run.lastOrNull()
            val split = last != null && marks.any { it.id in matched && it.at > last.at && it.at < m.at }
            if (m.kind == IntentKind.KILL && last != null && last.kind == IntentKind.KILL && close(last, m) && !split) {
                run += m
            } else {
                if (run.isNotEmpty()) targets += run
                run = mutableListOf(m)
            }
        }
        if (run.isNotEmpty()) targets += run
        val wantsMulti = targets.filter { it.size >= 2 || it.single().kind == IntentKind.MULTI }.sortedByDescending { t -> t.maxOf(::value) }
        val singles = targets.filter { it.size == 1 && it.single().kind == IntentKind.KILL }.toMutableList()
        // Un petit groupe de repères (un de plus que ses kills au maximum) est pris en entier. D'une longue rafale, le
        // multi-kill ne prend qu'un repère par kill, et le reste reçoit un kill par repère : un doublé prenait les
        // vingt repères d'une rafale, et 57 kills sur 187 sautaient du montage (30/12).
        fun small(t: List<IntentMark>, g: KillGroup) = t.size <= g.kills.size + 1 && t.none { it.id in cutUp }
        // Il prend les premiers repères de la rafale, s'il y a avant elle (depuis le kill ou la coupe d'avant) la place de montrer tous ses kills (et un temps
        // d'approche) : au milieu ou à la fin, son plan dure le demi-temps d'un repère, on n'en voyait que le dernier.
        fun opens(t: List<IntentMark>, g: KillGroup): Boolean {
            if (t.size < g.kills.size) return false
            val before = (marks.map { it.at }.filter { it < t.first().at } + cuts.filter { it <= t.first().at }).maxOrNull() ?: Duration.ZERO
            return t[g.kills.size - 1].at - before >= g.span + period
        }
        val burst = cutUp.toMutableSet()
        for (t in wantsMulti) {
            val g = free.firstOrNull { it.kills.size >= 2 && (small(t, it) || opens(t, it)) }
            val taken = if (g == null) emptyList() else if (small(t, g)) t else t.take(g.kills.size)
            if (g != null) take(g, taken)
            val rest = t - taken.toSet()
            singles += rest.map { listOf(it) }
            burst += rest.map { it.id }
        }
        for (t in singles.sortedByDescending { t -> t.maxOf(::value) }) {
            // Dans une rafale, un kill seul tant qu'il en reste : un plan si court n'en montre qu'un.
            val alone = if (t.first().id in burst) free.firstOrNull { it.kills.size == 1 } else null
            val g = alone ?: free.firstOrNull() ?: break
            take(g, t)
        }
        val extras = marks.filter { it.id !in byMark }
        log.info { "Repères : ${marks.size} « kill », ${laid.size} groupe(s) placés, ${extras.size} repère(s) sans kill" }
        // Voisins semblables éloignés ([Lookalikes]) ; un kill mis à la main ne bouge pas.
        val hand = intents.fixed.keys.mapNotNull { byMark[it] }
        val before = laid.sortedBy { it.second }
        val spread = Lookalikes.spread(before, varietyGap) { it !in hand && it.earlierPins.isEmpty() }
        // Un plan d'un temps ne montre qu'un kill lisible ([ClearShots]) ; un kill peu lisible prend un plan plus long.
        val instants = marks.map { it.at }
        fun tight(at: Duration) = ClearShots.length(at, instants, cuts).let { it != null && it < period * ClearShots.SHORT_BEATS }
        fun movable(g: KillGroup) = g !in hand && !g.kept
        val settled = ClearShots.settle(spread, free, varietyGap, ::tight, ::movable)
        val hurried = settled.filter { (g, at) -> g.kills.size == 1 && movable(g) && !KeyShots.clear(g) && tight(at) }.map { it.first }.sortedBy { it.leastView ?: 0.0 }
        val moved = before.zip(settled).associate { (old, new) -> old.first to new.first }
        return IntentAssignment(byMark.mapValues { (_, g) -> moved[g] ?: g }, settled, extras, hurried)
    }

    /** La même répartition, avec les réglages du montage : celle de [plan]. */
    internal fun assign(groups: List<KillGroup>, music: MusicAnalysis, intents: MusicIntents, settings: MontageSettings): IntentAssignment =
        assign(groups, music, intents, settings.varietyGap, if (settings.speedRamp.enabled) settings.speedRamp.maxChange else 0.0)

    /**
     * Les kills de [g] tombent chacun sur son instant de [at] : l'écart de la partie est celui de la musique à [maxChange]
     * de vitesse près (la rampe fait le reste, voir [ClipBuilder]), ou à moins de [PERFECT].
     */
    internal fun fits(g: KillGroup, at: List<Duration>, maxChange: Double): Boolean =
        g.kills.zipWithNext { a, b -> b - a }.zip(at.zipWithNext { a, b -> b - a }).all { (game, song) ->
            song.isPositive() && (kotlin.math.abs(game / song - 1) <= maxChange || (game - song).absoluteValue <= PERFECT)
        }

    /** Plus grand écart, en secondes, entre la partie et la musique. */
    private fun misfit(g: KillGroup, at: List<Duration>): Double =
        g.kills.zipWithNext { a, b -> b - a }.zip(at.zipWithNext { a, b -> b - a }).maxOf { (game, song) -> (game - song).absoluteValue / 1.seconds }

    /**
     * Le plan de l'étape 2 : chaque groupe placé épinglé à son repère, coupes aux repères « coupe », vitrine sur sa
     * plage et sur les repères en trop ([ExtraMarks.SHOWCASE]), ralentis et transitions à leurs repères seulement.
     */
    fun plan(groups: List<KillGroup>, music: MusicAnalysis, settings: MontageSettings, intents: MusicIntents): MontagePlan {
        val a = assign(groups, music, intents, settings)
        if (a.laid.isEmpty()) throw HighlightsException(Message("error.montage.noKills"))
        val pinned = a.laid.map { (g, at) -> g.copy(pin = MontagePin.At(at), forced = true) }
        val period = music.beatPeriod
        val fillers = buildList {
            intents.showcases.forEach { add(it.start to it.end) }
            if (intents.extras == ExtraMarks.SHOWCASE) a.extras.forEach { add(it.at - period to it.at + period) }
        }
        return KillLayout.plan(
            pinned, music, settings,
            KillLayout.Intents(
                cuts = intents.of(IntentKind.CUT).map { it.at }, fillers = fillers,
                slows = intents.of(IntentKind.SLOW).map { it.at }, transitions = intents.of(IntentKind.TRANSITION).map { it.at },
                pool = groups,
            ),
        )
    }

    /**
     * La proposition de départ de l'étape 1, tirée du plan automatique : un repère « kill » (« multi-kill » pour un
     * multi-kill) à l'instant de chaque kill d'ancrage, un ralenti où il y en a un, une transition à chaque whip pan, la
     * plage de la vitrine.
     */
    fun propose(plan: MontagePlan): MusicIntents {
        val music = plan.music
        val marks = mutableListOf<IntentMark>()
        var id = 1
        val whips = MontageRenderBuilder.whips(plan)
        plan.clips.forEachIndexed { i, c ->
            if (c.showcase) return@forEachIndexed
            val at = music.beatTime(c.slot.startBeat) + c.anchorOutput(music)
            marks += IntentMark(id++, if (c.kills.size >= 2) IntentKind.MULTI else IntentKind.KILL, at)
            if (c.slow != null) marks += IntentMark(id++, IntentKind.SLOW, at)
            if (i > 0 && whips[i] != null) marks += IntentMark(id++, IntentKind.TRANSITION, music.beatTime(c.slot.startBeat))
        }
        val shots = plan.clips.filter { it.showcase }
        val showcase = shots.takeIf { it.isNotEmpty() }?.let { IntentRange(music.beatTime(it.first().slot.startBeat), music.beatTime(it.last().slot.endBeat)) }
        return MusicIntents(marks.sortedBy { it.at }, listOfNotNull(showcase))
    }
}
