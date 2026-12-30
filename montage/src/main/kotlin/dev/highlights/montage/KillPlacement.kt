package dev.highlights.montage

import dev.highlights.core.HighlightsException
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageOrder
import dev.highlights.core.model.MontageSettings
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.time.Duration

private val log = KotlinLogging.logger {}

/**
 * Quel groupe va dans quel créneau de la musique : longueur nécessaire, moments forts, ordre, variété.
 */
object KillPlacement {
    /** Longueur d'un plan, rapportée au plan médian de la montée, à partir de laquelle il est tenu. */
    private const val LONG_SHOT = 1.5

    /** Recul d'importance d'un slot dont un voisin porte déjà un clip qui se ressemble. */
    private const val MONOTONY_PENALTY = 0.5

    /** Avance d'un plan tenu ([CutSlot.held]) sur les plans rapides de sa partie, dans le choix de la place d'un kill. */
    private const val HELD_IMPORTANCE = 0.3

    /**
     * Écart d'importance ([KillGroup.rank], en kills) en deçà duquel deux groupes peuvent échanger leurs places pour se
     * raccorder : un kill de plus, c'est une autre place dans la montée en puissance.
     */
    internal const val ORDER_TOLERANCE = 0.5

    /**
     * Échanges possibles au-delà desquels [pairUp] ne cherche plus de paires d'échanges : leur nombre croît avec la
     * puissance quatre des plans. 195 kills (tous ceux de quatorze parties) faisaient 7 min de calcul pour 5 raccords.
     */
    private const val MAX_PAIRED_SWAPS = 2000

    /**
     * Plans d'un seul temps possibles : demandés, et un temps couvre le contexte voulu avant et après le kill (au-delà
     * de 142 BPM avec les réglages onetaps, deux temps).
     */
    internal fun singleBeat(settings: MontageSettings, period: Duration): Boolean =
        settings.cuts.singleBeat && period >= settings.cuts.minLead + settings.cuts.minTail

    /**
     * Temps nécessaires pour montrer tous les kills du groupe (et finir une réaction) sans couper ; [onDrop] : le plan de la
     * drop, dont le ralenti a sa place réservée ; [clearOnly] : un temps ne suffit qu'à un kill lisible ([ClearShots]).
     */
    private fun need(g: KillGroup, settings: MontageSettings, period: Duration, minLeadBeats: Int, minTailBeats: Int, onDrop: Boolean = false, clearOnly: Boolean = false): Int {
        val cuts = settings.cuts
        // Pas de place réservée au ralenti (sauf sur la drop et en effets appuyés) : c'est la musique qui donne la longueur des plans, un
        // plan ne s'allonge que pour montrer ses kills, et le ralenti n'est gardé que s'il tient (voir [clipFor]), sur le
        // plan de la drop ou dans une section calme. Réservé aux meilleurs groupes, placés en premier dans la drop, il en
        // faisait des plans de 8 temps quand la musique en voulait 4 : un kill toutes les 2,4 à 3,8 s.
        val slowTail = if (settings.slowMotion.enabled && (onDrop || settings.effectDensity == EffectDensity.HEAVY)) settings.slowMotion.after / settings.slowMotion.factor else Duration.ZERO
        val reaction = g.protectedSegments.filter { it.end > g.kills.last() }.maxOfOrNull { it.end - g.kills.last() } ?: Duration.ZERO
        // Un kill seul tient dans un temps : le contexte d'avant est pris sur le plan précédent.
        if (singleBeat(settings, period) && g.span == Duration.ZERO && slowTail == Duration.ZERO && reaction + cuts.minTail <= period && g.cut == null && (!clearOnly || KeyShots.clear(g))) return 1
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

        /** Place choisie pour ce que le plan montre ([KeyShots]) : elle ne s'échange pas. */
        var key = false
        val beats: Int get() = endBeat - startBeat
        fun toSlot() = CutSlot(startBeat, endBeat, section, dropBeat, held)
    }

    /**
     * Plan libre le plus long avant la drop, le dernier à longueur égale ; null si aucun ne dépasse nettement les autres
     * plans libres de la montée ([LONG_SHOT]) : rien ne le distingue alors.
     */
    private fun longestBefore(cells: List<Cell>): Cell? {
        val free = cells.takeWhile { it.dropBeat == null }.filter { it.group == null }
        if (free.size < 2 || free.size == cells.size) return null
        val longest = free.asReversed().maxBy { it.beats }
        val usual = free.map { it.beats }.sorted()[(free.size - 1) / 2]
        return longest.takeIf { it.beats >= usual * LONG_SHOT }
    }

    /** Attribue un groupe à chaque slot ; les multi-kills et réactions fusionnent des slots libres voisins. */
    internal fun assign(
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

        // Dans l'ordre des parties, un kill ne choisit pas son plan : lui demander plus de place ferait sauter les derniers.
        val clearOnly = settings.order == MontageOrder.BUILD_UP

        /** Temps que [g] demande dans une cellule de la section [section] : au rythme rapide dans une partie rapide. */
        fun need(g: KillGroup, onDrop: Boolean = false, section: Int = -1): Int =
            if (inFast(section)) {
                val s = fast!!.settings
                need(g, s, period, beatsCeil(s.cuts.minLead, period).coerceAtLeast(1), beatsCeil(s.cuts.minTail, period).coerceAtLeast(1), onDrop, clearOnly)
            } else {
                need(g, settings, period, minLeadBeats, minTailBeats, onDrop, clearOnly)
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
        fun bestFree(g: KillGroup, fits: (Int) -> Boolean = { true }): Int? =
            cells.indices.filter { cells[it].group == null && fits(it) }.maxByOrNull { importance(cells[it]) - monotony(it, g) }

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
                // La drop : le groupe que l'utilisateur y a épinglé, sinon le plus beau ([KeyShots]) qui n'a pas d'autre place
                // imposée. Le joueur meurt juste après son kill : le plan de la drop est long, il montrerait surtout sa mort.
                val dropTail = cells.getOrNull(dropIndex)?.let { period * (it.endBeat - it.dropBeat!!) } ?: Duration.ZERO
                val free = KeyShots.sorted(remaining).filter { it.pin == null }
                val onDrop = remaining.firstOrNull { it.pin == MontagePin.Drop } ?: free.firstOrNull { it.fillsAlive(dropTail) } ?: free.firstOrNull()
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
                // Accroche : le plus beau de ceux qui restent ouvre le montage, là où le spectateur décide de rester.
                if (settings.hook && cells.size >= 3 && remaining.size >= 2 && cells[0].group == null) {
                    val opener = KeyShots.sorted(remaining).first()
                    remaining -= opener
                    place(0, opener)
                }
                // Le plan le plus long de la montée, tenu juste avant que tout accélère : on le regarde autant que la drop.
                // Au rang, il allait à une rafale de dix balles sur un ennemi lointain (jugé le 29/12 : bonne longueur,
                // mauvais kill).
                longestBefore(cells)?.let { cell ->
                    KeyShots.sorted(remaining).firstOrNull { need(it, section = cell.section) <= cell.beats }?.let { g ->
                        cell.group = g
                        cell.key = true
                        remaining -= g
                    }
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
                // Un kill peu lisible n'a pas de plan d'un temps ([ClearShots]) : le meilleur plan plus long. Ceux qui n'en
                // trouvent pas passent après tous les autres, sur deux plans d'un temps réunis s'il en reste ; sinon ils
                // sortent du montage, sauf si l'utilisateur les garde.
                val late = mutableListOf<KillGroup>()
                for (g in remaining) {
                    val index = if (KeyShots.clear(g)) bestFree(g) else bestFree(g) { cells[it].beats > 1 }
                    if (index != null) place(index, g) else if (!KeyShots.clear(g)) late += g
                }
                for (g in late) {
                    val index = bestFree(g) { canGrow(it, need(g, cells[it].dropBeat != null, cells[it].section)) } ?: if (g.kept) bestFree(g) else null
                    if (index != null) place(index, g)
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
                val star = KeyShots.sorted(groups).firstOrNull()
                val kept = groups.sortedWith(compareByDescending<KillGroup> { it.kept }.thenByDescending { it === star }.thenByDescending { it.rank }).take(cells.size)
                val ordered = chronological(kept)
                val dropIndex = cells.indexOfFirst { it.dropBeat != null }
                val pinned = kept.firstOrNull { it.pin == MontagePin.Drop }
                // Joué trop tôt ou trop tard pour y tomber, le plus beau laisse la drop au suivant, tant que c'est un tir à la
                // tête : la drop allait sinon à n'importe quel kill.
                val stars = if (pinned != null) listOf(pinned) else KeyShots.stars(kept).ifEmpty { KeyShots.sorted(kept).take(1) }
                var best = stars.firstOrNull()
                // Le plus beau groupe ([KeyShots]) sur la drop, les autres dans l'ordre de part et d'autre : possible si chaque côté a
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
                    val star = best
                    if (star == null || before !in 0..dropIndex) return false
                    restore()
                    place(dropIndex, star)
                    return sequential(0, ::bestAt, list.take(before)) && sequential(bestAt() + 1, { cells.size }, list.drop(before + 1))
                }
                var shown = ordered
                var aligned = stars.any { best = it; align(shown) }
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

        // Slots restés vides (plus de clips) : absorbés par le voisin. S'il dépassait la durée d'un plan
        // ([CutSettings.maxShot]), le montage finit plus tôt, ou le suivant prend le vide s'il est plus court.
        val longest = CutGrid.shotLimit(cuts, period)
        while (cells.size > 1 && cells.last().group == null && cells.last().dropBeat == null) {
            val before = cells.dropLast(1).lastOrNull { it.group != null } ?: break
            if (cells.last().endBeat - before.startBeat <= longest) break
            cells.removeAt(cells.lastIndex)
        }
        var i = 0
        while (i < cells.size) {
            if (cells[i].group == null) {
                val next = cells.getOrNull(i + 1)?.takeIf { it.group != null && it.dropBeat == null }
                if (i > 0 && next != null && cells[i - 1].beats + cells[i].beats > longest && next.beats < cells[i - 1].beats) {
                    next.startBeat = cells[i].startBeat
                    cells.removeAt(i)
                    continue
                } else if (i > 0) {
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
        val fixed = BooleanArray(n) { it == 0 || cells[it].key || cells[it].dropBeat != null || groups[it].pin != null || groups[it].marked }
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
            if (best == null && swaps.size <= MAX_PAIRED_SWAPS) {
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

    internal fun beatsCeil(d: Duration, period: Duration): Int = ceil((d / period) - 1e-9).toInt().coerceAtLeast(0)
}
