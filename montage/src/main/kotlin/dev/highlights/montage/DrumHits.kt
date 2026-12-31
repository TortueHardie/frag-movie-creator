package dev.highlights.montage

import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Une frappe de batterie du morceau ; [strong] : une grosse caisse ou une caisse claire bien audible. */
data class DrumHit(val at: Duration, val strong: Boolean)

/**
 * Les frappes de batterie d'un morceau séparé, et celle que vise un kill posé à la main. Une grille de temps ne suffit
 * pas : sur « DRIP » (31/12) la batterie frappe à 6,39 / 6,76 / 7,14 / 7,39 / 7,76 / 8,14 s, un rythme en 3-3-2 où une
 * frappe sur trois seulement tombe sur un temps ou sa moitié.
 */
object DrumHits {
    /** Retard habituel d'une touche sur le son : 16 et 28 ms de médiane sur les deux montages de « DRIP », 80 ms au plus. */
    private val LATE = 40.milliseconds
    private val REACH_BACK = 130.milliseconds
    private val REACH_AHEAD = 60.milliseconds

    /** Portée autour d'un repère posé à la souris. */
    private val REACH = 80.milliseconds

    /** Une frappe faible doit être plus près de tant pour passer devant une forte. */
    private val WEAK_COST = 40.milliseconds

    internal fun of(parts: SongParts, heard: SongMoments): List<DrumHit> {
        val drums = parts.tracks.getValue(SongPart.DRUMS)
        return heard.moments.filter { it.drumHit || it.kind.drum || it.kind == MomentKind.DRUMS_IN }
            .map { DrumHit(attack(drums, it.at).seconds, it.hard || it.kind == MomentKind.DRUM_HARD) }
            .sortedBy { it.at }.distinctBy { it.at }
    }

    /** L'attaque vraie près de [at] : la première montée à la moitié du pic. L'écoute par trames la place ~11 ms trop tôt. */
    private fun attack(drums: FloatArray, at: Double): Double {
        val from = ((at - 0.045) * SongParts.RATE).toInt().coerceAtLeast(1)
        val to = ((at + 0.06) * SongParts.RATE).toInt().coerceAtMost(drums.size)
        val width = (0.003 * SongParts.RATE).toInt()
        if (to - from < 2 * width) return at
        // Différence d'un échantillon au suivant : le claquement de l'attaque, pas la traîne grave de la frappe d'avant.
        val sums = DoubleArray(to - from + 1)
        for (i in from until to) sums[i - from + 1] = sums[i - from] + (drums[i] - drums[i - 1]).toDouble().let { it * it }
        val level = DoubleArray(to - from - width) { sqrt((sums[it + width] - sums[it]) / width) }
        val peak = level.max()
        if (peak <= 1e-6) return at
        return (from + level.indexOfFirst { it >= peak / 2 } + width / 2).toDouble() / SongParts.RATE
    }

    /**
     * La frappe de [hits] visée par un kill posé à [at], null si aucune n'est à portée. [tapped] : au clavier pendant
     * l'écoute, à [speed] fois la vitesse ; le doigt tombe après le son, la frappe se cherche surtout avant.
     */
    fun nearest(hits: List<DrumHit>, at: Duration, tapped: Boolean = false, speed: Double = 1.0): DrumHit? {
        val aim = if (tapped) at - LATE * speed else at
        val range = if (tapped) (at - REACH_BACK * speed)..(at + REACH_AHEAD * speed) else (at - REACH)..(at + REACH)
        return hits.filter { it.at in range }.minByOrNull { (it.at - aim).absoluteValue + if (it.strong) Duration.ZERO else WEAK_COST * speed }
    }
}
