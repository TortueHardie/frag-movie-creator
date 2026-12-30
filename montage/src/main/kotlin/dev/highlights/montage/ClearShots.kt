package dev.highlights.montage

import kotlin.time.Duration

/**
 * Plans d'un temps : seulement des kills où l'ennemi se voit bien ([KeyShots.clear]). En 0,4 à 0,5 s, l'œil n'a pas le temps
 * de chercher une cible minuscule, derrière une fumée ou dans un couloir sombre. Sur les douze plans d'un temps de
 * « BACK2BACK » jugés le 29/12 (« quelques kills se perdent »), les six qu'on lit ont une lisibilité de 0,81 à 1, les six
 * autres de 0 à 0,77. Ceux-là vont sur les plans plus longs ; lisibilité inconnue (autre jeu) : rien ne change.
 *
 * Le planificateur l'applique en plaçant les kills ([KillPlacement.assign]) ; sur des repères, [settle] échange après coup.
 */
object ClearShots {
    /**
     * Un plan plus court que cela, en temps, est un plan d'un temps. Les repères d'un morceau écouté suivent ses frappes, pas
     * la grille : sur « BACK2BACK », leurs écarts vont de 0,40 à 0,57 s pour un temps de 0,48 s.
     */
    const val SHORT_BEATS = 1.5

    /**
     * Durée du plan d'un kill posé sur [at], entre les repères ou coupes voisins : la coupe tombe à [KillLayout.LEAD_SHARE] de
     * l'écart avant un kill, ou sur la coupe demandée. Null : pas de voisin d'un côté, le plan a la place.
     */
    fun length(at: Duration, marks: List<Duration>, cuts: List<Duration>): Duration? {
        val previous = marks.filter { it < at }.maxOrNull()
        val next = marks.filter { it > at }.minOrNull()
        val cutBefore = cuts.filter { it <= at && it > (previous ?: -Duration.INFINITE) }.maxOrNull()
        val cutAfter = cuts.filter { it > at && it <= (next ?: Duration.INFINITE) }.minOrNull()
        val start = cutBefore ?: previous?.let { at - (at - it) * KillLayout.LEAD_SHARE } ?: return null
        val end = cutAfter ?: next?.let { at + (it - at) * (1 - KillLayout.LEAD_SHARE) } ?: return null
        return end - start
    }

    /**
     * Kills posés sur des repères ([laid] : groupe et instant), où un kill peu lisible sur un plan court ([tight]) laisse sa
     * place : à un kill lisible d'un plan plus long, qui prend la sienne (le moins bon, et sans rapprocher deux plans
     * semblables si possible ; jamais le plus beau de tous, ni celui qui ouvre le montage), sinon au meilleur kill lisible resté dehors ([spare]). Faute
     * des deux, il reste : un repère sans kill s'entendrait plus. [movable] : faux pour un kill mis là à la main.
     * Rend les groupes dans l'ordre, instants inchangés.
     */
    fun settle(
        laid: List<Pair<KillGroup, Duration>>,
        spare: List<KillGroup>,
        gap: Duration,
        tight: (Duration) -> Boolean,
        movable: (KillGroup) -> Boolean,
    ): List<Pair<KillGroup, Duration>> {
        val order = laid.map { it.first }.toMutableList()
        val outside = spare.filter { it.kills.size == 1 && KeyShots.clear(it) }.sortedByDescending { it.rank }.toMutableList()
        val short = laid.map { tight(it.second) }
        val star = KeyShots.sorted(order).firstOrNull()
        fun free(i: Int) = order[i].kills.size == 1 && movable(order[i])
        fun swap(i: Int, j: Int) {
            order[i] = order[j].also { order[j] = order[i] }
        }
        fun alikeAfter(i: Int, j: Int): Int {
            swap(i, j)
            return order.zipWithNext().count { (a, b) -> Lookalikes.alike(a, b, gap) }.also { swap(i, j) }
        }
        // Le moins lisible d'abord : c'est lui qui a le plus besoin d'un plan long.
        val hard = order.indices.filter { short[it] && free(it) && !KeyShots.clear(order[it]) }.sortedBy { order[it].leastView ?: 0.0 }
        for (i in hard) {
            val j = order.indices.filter { it > 0 && !short[it] && free(it) && KeyShots.clear(order[it]) && order[it] !== star }
                .minWithOrNull(compareBy<Int> { alikeAfter(i, it) }.thenBy { order[it].rank })
            if (j != null) swap(i, j) else if (outside.isNotEmpty()) order[i] = outside.removeAt(0) else break
        }
        return order.mapIndexed { i, g -> g to laid[i].second }
    }
}
