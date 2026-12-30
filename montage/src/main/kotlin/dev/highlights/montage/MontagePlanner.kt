package dev.highlights.montage

import dev.highlights.core.HighlightsException
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.MontageOrder
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.serialization.Durations
import dev.highlights.montage.ClipBuilder.AimFit
import dev.highlights.montage.ClipBuilder.aimFit
import dev.highlights.montage.ClipBuilder.allowsSlow
import dev.highlights.montage.ClipBuilder.clipFor
import dev.highlights.montage.ClipBuilder.failSlows
import dev.highlights.montage.ClipBuilder.preferredOffsets
import dev.highlights.montage.KillPlacement.ORDER_TOLERANCE
import dev.highlights.montage.KillPlacement.assign
import dev.highlights.montage.KillPlacement.beatsCeil
import dev.highlights.montage.KillPlacement.singleBeat
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.ceil
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/**
 * Planifie le montage : la musique dicte la grille de coupes ([CutGrid]), les clips sont étendus ou coupés pour remplir
 * exactement leur slot, le meilleur groupe atterrit sur la drop, les multi-kills fusionnent des slots voisins.
 */
object MontagePlanner {
    /** Groupes gardés malgré le plancher de qualité, pour ne jamais rendre un montage vide. */
    private const val MIN_KEPT = 3

    /**
     * Plans comptés en plus de ceux que la durée maximale permet ([placeable]) : le premier plan d'un temps qui prend le
     * suivant, le temps entamé au bout de la fenêtre.
     */
    private const val PLACEABLE_MARGIN = 2

    /**
     * Variantes : écarts essayés sur la place de la drop, et part minimale des clips du plan de base qu'une variante
     * doit garder (une grille plus lâche serait sinon mieux notée en se contentant de moins de clips).
     */
    internal val DROP_SHIFTS = listOf(-0.15, 0.0, 0.15)
    internal val SCALES = listOf(1.0, 2.0, 4.0, 8.0)
    internal const val MIN_CLIP_SHARE = 0.85

    /** Variantes essayées en plus du plan de base, dans l'ordre. */
    internal val VARIANTS = SCALES.flatMap { scale -> DROP_SHIFTS.map { PlanVariant(scale, it) } }

    /** Allongement de la durée visée quand elle fait perdre des clips. */
    private const val TARGET_STEP = 1.5

    /** Ordre chronologique : la drop vise un des tant de plus beaux kills avant de se contenter d'un autre. */
    private const val CHRONO_STARS = 3

    /**
     * Valeur d'un raccord visée sur visée, en note de montage ([MontageScorer]) : ce qu'on accepte de perdre ailleurs
     * (un kill qui arrive un peu plus tard, un passage sans kill un peu plus long) pour en gagner un.
     */
    private const val MATCH_VALUE = 0.005

    /** Gain de note en dessous duquel le plan de base est gardé : on ne change pas pour du bruit. */
    internal const val MIN_GAIN = 0.005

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
        val best = KeyShots.sorted(groups).take(2).toSet()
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
     * [onProgress] : part des plans essayés, appelé après chacun ; une exception levée là (annulation) arrête la recherche.
     */
    fun best(all: List<KillGroup>, music: MusicAnalysis, settings: MontageSettings, onProgress: (Double) -> Unit = {}): MontagePlan {
        val base = plan(all, music, settings)
        onProgress(1.0 / (1 + VARIANTS.size))
        if (!settings.variants) return base
        val baseScore = MontageScorer.score(base).total
        val minClips = ceil(base.clips.size * MIN_CLIP_SHARE).toInt()
        val candidates = VARIANTS.mapIndexedNotNull { i, variant ->
            runCatching { plan(all, music, settings, variant) }.getOrNull()
                .also { onProgress((i + 2.0) / (1 + VARIANTS.size)) }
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
            fun lands(w: List<CutSlot>, worthy: (KillGroup) -> Boolean) =
                assigned(w)?.let { cells -> cells.size >= shown && cells.any { (slot, g) -> slot.dropBeat != null && worthy(g) } } == true
            // Les plus beaux kills d'abord ([KeyShots]), puis un tir à la tête qu'on voit bien, puis le rang.
            val stars = if (dropPinned != null) emptyList() else KeyShots.stars(groups)
            val goals = listOfNotNull<(KillGroup) -> Boolean>(
                { g: KillGroup -> stars.take(CHRONO_STARS).any { it === g } }.takeIf { stars.isNotEmpty() },
                { g: KillGroup -> stars.any { it === g } }.takeIf { stars.size > CHRONO_STARS },
            )
            goals.firstNotNullOfOrNull { goal -> select { lands(it, goal) }.takeIf { lands(it.window, goal) } }
                ?: select { w -> lands(w) { if (dropPinned != null) it === dropPinned else it.rank >= best.rank - ORDER_TOLERANCE } }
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
}
