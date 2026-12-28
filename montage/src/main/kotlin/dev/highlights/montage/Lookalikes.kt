package dev.highlights.montage

import kotlin.math.abs
import kotlin.time.Duration

/** Plans qui se ressemblent : même capture, même moment de la partie (voir `MontageSettings.varietyGap`). */
object Lookalikes {
    fun alike(a: KillGroup, b: KillGroup, gap: Duration): Boolean =
        gap.isPositive() && a.media.path == b.media.path && (a.kills.first() - b.kills.first()).absoluteValue < gap

    /**
     * Kills posés sur des repères ([laid] : groupe et instant), où deux voisins semblables sont éloignés en échangeant
     * leur place avec un groupe de valeur voisine ([MontagePlanner.ORDER_TOLERANCE]) et d'autant de kills : la montée en
     * puissance et les multi-kills restent où ils sont. [movable] : faux pour un kill mis là à la main.
     * Rend l'ordre des groupes, instants inchangés.
     */
    fun spread(laid: List<Pair<KillGroup, Duration>>, gap: Duration, movable: (KillGroup) -> Boolean): List<Pair<KillGroup, Duration>> {
        val order = laid.map { it.first }.toMutableList()
        fun count() = order.zipWithNext().count { (a, b) -> alike(a, b, gap) }
        var current = count()
        while (current > 0) {
            var best: Pair<Int, Int>? = null
            var bestCount = current
            for (i in order.indices) for (j in i + 1 until order.size) {
                val a = order[i]
                val b = order[j]
                if (!movable(a) || !movable(b) || a.kills.size != b.kills.size || abs(a.rank - b.rank) > MontagePlanner.ORDER_TOLERANCE) continue
                order[i] = b
                order[j] = a
                val c = count()
                if (c < bestCount) {
                    bestCount = c
                    best = i to j
                }
                order[i] = a
                order[j] = b
            }
            val (i, j) = best ?: break
            order[i] = order[j].also { order[j] = order[i] }
            current = bestCount
        }
        return order.mapIndexed { i, g -> g to laid[i].second }
    }
}
