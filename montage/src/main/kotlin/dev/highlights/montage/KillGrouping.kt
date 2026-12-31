package dev.highlights.montage

import dev.highlights.core.model.KillStyle
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.TimeRange
import dev.highlights.core.session.Session
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Les kills des sessions rassemblés en groupes, un groupe = un plan du montage : écart entre kills, rounds, as et clutchs,
 * tirs et headshots de chaque kill, valeur de style.
 */
object KillGrouping {
    /** Fenêtre où chercher la balle qui tue sur le compteur de munitions, autour de l'instant annoncé (voir [hudShots]). */
    private val HUD_FATAL_BEFORE = 1.seconds
    private val HUD_FATAL_AFTER = 300.milliseconds

    /** Écart maximal entre un kill et l'événement « tir à la tête » qui l'accompagne. */
    private val HEADSHOT_MATCH = 250.milliseconds

    /** Recherche de la confirmation d'un kill autour de son annonce (Outplayed s'en écarte de 0,55 s au plus mesuré). */
    private val CONFIRM_WINDOW = 800.milliseconds

    /** Coût d'un kill sans confirmation ([confirmations]) : plus que tout écart admis, il ne le reste que faute d'en avoir une. */
    private const val UNCONFIRMED = 1000.0

    /**
     * La balle qui tue est vue au compteur de 0,2 à 0,03 s avant la ligne du killfeed. Mesuré sur les 140 kills d'un
     * montage (31/12, 3440x1440) : l'icône de kill précède presque toujours la ligne de 0,03 à 0,07 s. Plus tard, c'est la
     * rafale qui continue (90 kills posés 0,07 à 0,25 s après la mort) ; plus tôt, le compteur a manqué les dernières
     * balles (12 kills posés jusqu'à 1 s avant elle, le plan finissait sans la montrer).
     */
    private val CONFIRM_FROM = 200.milliseconds
    private val CONFIRM_TO = 30.milliseconds

    /** Retard de la ligne du killfeed (lue à 30 img/s) sur l'icône de kill : 0,065 s en médiane sur 13 kills. */
    private val CONFIRM_LAG = 65.milliseconds

    /** Mort annoncée un peu avant le kill (le même instant, à la précision des annonces près) : un échange aussi. */
    private val DEATH_TIE = 200.milliseconds

    /** Regroupe les kills de chaque session (multi-kills) avec leurs segments de réaction. */
    fun groups(sessions: List<Session>, settings: MontageSettings): List<KillGroup> = sessions.flatMap { session ->
        // Morts de Phoenix pendant son ultime (« Run it Back ») retirées : le joueur revient, ce n'en sont pas.
        val timeline = session.timeline.let { it.copy(events = TeamRounds.withoutRevived(it.events, settings.killStyle)) }
        val bounds = session.media.bounds
        val killEvents = timeline.events.filter { it.kind == settings.killEvent || it.kind in settings.anchorEvents }
        val kills = killEvents.map { (it.at + settings.killOffset).coerceIn(bounds.start, bounds.end) }.sorted()
        // Détecteur de chaque kill : d'où vient son instant, pour apprendre le retard propre à chaque source ([KillTimingLearner]).
        val detectorOf = killEvents.associate { (it.at + settings.killOffset).coerceIn(bounds.start, bounds.end) to it.detectorId }
        // Tirs à la tête : l'événement du jeu tombe au même instant que le kill (même retard de notification).
        val style = settings.killStyle
        val headshots = if (style.headshotEvent.isEmpty()) emptyList()
        else timeline.events.filter { it.kind == style.headshotEvent }.map { it.at + settings.killOffset }
        fun headshot(k: Duration) = headshots.any { (it - k).absoluteValue <= HEADSHOT_MATCH }
        fun instants(kind: String) = if (kind.isEmpty()) emptyList() else timeline.events.filter { it.kind == kind }.map { it.at }
        // Confirmation à l'image de chaque kill (killfeed) : l'instant où le jeu l'enregistre, à 0,1 s près.
        val confirmations = instants(style.confirmEvent).sorted()
        val confirmed = confirmations(kills, confirmations)
        // Les balles du compteur de munitions quand la partie en a : le son en manque dans les rafales et en invente.
        val hud = instants(style.hudShotEvent).takeIf { it.isNotEmpty() }?.let { hudShots(kills, it, settings, confirmed) }
        val shots = hud?.mapValues { it.value.count } ?: shotCounts(kills, instants(style.shotEvent), settings)
        val deaths = if (style.deathEvent.isEmpty()) emptyList()
        else timeline.events.filter { it.kind in style.deathKinds }.map { it.at + settings.killOffset }.sorted()
        val rounds = rounds(kills, deaths, style.roundGap, instants(style.roundStartEvent).map { it + settings.killOffset })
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
        // Null si les morts ne sont pas connues : le passage calme ne l'est pas non plus.
        val calmDeaths = if (style.deathEvent.isEmpty()) null else deaths
        grouped.mapIndexed { i, ks ->
            val window = TimeRange(ks.first() - settings.preRoll, ks.last() + settings.postRoll)
            val calm = calmDeaths?.let { died ->
                val before = (kills.filter { it < ks.first() } + died.filter { it < ks.first() }).maxOrNull() ?: bounds.start
                val after = (kills.filter { it > ks.last() } + died.filter { it > ks.last() }).minOrNull() ?: bounds.end
                TimeRange(before, after)
            }
            val indices = timeline.grid.let { g -> (0 until g.count).filter { g.rangeOf(it).isWithin(window) } }
            // Sans balle au compteur (capacité, couteau, capture sans compteur), la confirmation situe tout de même le kill.
            // Jamais avant le début de la capture : un kill confirmé dès les premières images faisait échouer tout le montage.
            val traits = ks.map {
                val fromHud = hud?.get(it)?.fatal
                val source = detectorOf[it]?.let { d -> d + when { fromHud != null -> "/ammo-counter"; confirmed[it] != null -> "/kill-confirm"; else -> "" } }
                KillTraits(headshot = headshot(it), shots = shots[it], fatal = fromHud ?: confirmed[it]?.minus(CONFIRM_LAG)?.coerceAtLeast(bounds.start), source = source)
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
                diedAt = if (settings.fails.enabled) null else deaths.firstOrNull { it > ks.last() - DEATH_TIE },
                trade = settings.fails.enabled && timeline.events.any { e ->
                    e.kind == settings.fails.killEvent && (ks.last() - (e.at + settings.killOffset)).let { !it.isNegative() && it <= settings.fails.tradeWindow }
                },
            )
        }
    }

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
     * Confirmation à l'image de chaque kill ([kills] et [confirmations] triés) : une chacun, dans l'ordre, à [CONFIRM_WINDOW]
     * au plus ; le plus de kills confirmés, puis le plus petit écart total. La plus proche de chacun donnait la même aux deux
     * kills d'un doublé à la capacité (0,27 s d'écart) : le second était posé sur le premier (partie du 29/12, 59 min 54).
     */
    internal fun confirmations(kills: List<Duration>, confirmations: List<Duration>): Map<Duration, Duration> {
        val n = kills.size
        val m = confirmations.size
        // cost[i][j] : meilleur coût des kills à partir de i avec les confirmations à partir de j.
        val cost = Array(n + 1) { i -> DoubleArray(m + 1) { (n - i) * UNCONFIRMED } }
        fun paired(i: Int, j: Int): Double {
            val gap = (confirmations[j] - kills[i]).absoluteValue
            return if (gap > CONFIRM_WINDOW) Double.POSITIVE_INFINITY else gap.inWholeMicroseconds / 1e6 + cost[i + 1][j + 1]
        }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            cost[i][j] = minOf(paired(i, j), UNCONFIRMED + cost[i + 1][j], cost[i][j + 1])
        }
        val out = LinkedHashMap<Duration, Duration>()
        var i = 0
        var j = 0
        while (i < n && j < m) when (cost[i][j]) {
            // Deux kills datés du même instant : celle du premier.
            paired(i, j) -> out.putIfAbsent(kills[i++], confirmations[j++])
            cost[i][j + 1] -> j++
            else -> i++
        }
        return out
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
     * qui tue est la dernière vue de [CONFIRM_FROM] à [CONFIRM_TO] avant la confirmation. Le joueur tirait mais le compteur
     * n'a rien vu là : la confirmation elle-même, moins [CONFIRM_LAG], et jamais un one tap (des balles manquent).
     */
    fun hudShots(kills: List<Duration>, shots: List<Duration>, settings: MontageSettings, confirmed: Map<Duration, Duration> = emptyMap()): Map<Duration, HudShot> {
        val sorted = shots.sorted()
        val style = settings.killStyle
        val ordered = kills.sorted()
        val fatals = mutableListOf<Duration?>()
        val missed = mutableSetOf<Duration>()
        var previous: Duration? = null
        for (kill in ordered) {
            fun last(window: ClosedRange<Duration>) = sorted.lastOrNull { it in window && (previous == null || it > previous!!) }
            val c = confirmed[kill]
            val fatal = if (c == null) last((kill - HUD_FATAL_BEFORE)..(kill + HUD_FATAL_AFTER))
            else last((c - CONFIRM_FROM)..(c - CONFIRM_TO))
                ?: last((c - HUD_FATAL_BEFORE)..(c + CONFIRM_LAG))?.let { (c - CONFIRM_LAG).coerceAtLeast(Duration.ZERO).also { missed += kill } }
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
            val count = sorted.count { it > from && it <= fatal } + sorted.count { it > fatal && it <= until && it != next }
            counts[kill] = HudShot(if (kill in missed) count.coerceAtLeast(2) else count, fatal)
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
     * d'avant la première mort et d'après la dernière forment leurs propres rounds, survécus. Un début de round lu à
     * l'image ([starts]) coupe aussi : la phase d'achat dure moins que [gap], et cinq kills pris sur trois rounds
     * faisaient d'un premier kill ordinaire un « ace », placé d'office en accroche et sur la drop (29/12).
     */
    fun rounds(kills: List<Duration>, deaths: List<Duration>, gap: Duration, starts: List<Duration> = emptyList()): List<Round> {
        val events = (kills.map { it to false } + deaths.map { it to true }).sortedBy { it.first }
        val rounds = mutableListOf<Round>()
        var current = mutableListOf<Duration>()
        var previous: Duration? = null
        for ((at, death) in events) {
            val last = previous
            if (last != null && current.isNotEmpty() && (at - last > gap || starts.any { it > last && it <= at })) {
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
}
