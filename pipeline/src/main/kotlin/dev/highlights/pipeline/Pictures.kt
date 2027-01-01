package dev.highlights.pipeline

import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Choix de l'image qui représente un moment ou une vidéo sur les murs d'images de l'application. Une image prise juste
 * après le kill montrait souvent un mur, le menu d'achat ou l'écran de fin : on la prend juste avant ([BEFORE_KILL],
 * l'adversaire est encore dans le viseur), à plusieurs kills, et on garde la plus lisible ([readability]).
 */
internal object Pictures {
    val BEFORE_KILL: Duration = 150.milliseconds

    /** Kills essayés par moment : chaque essai coûte une lecture FFmpeg (~0,3 s sur une capture 1440p). */
    const val TRIES = 3

    /** Instants à essayer pour une série de [kills] : le dernier (le plus fort) d'abord. */
    fun instants(kills: List<Duration>): List<Duration> = kills.sortedDescending().take(TRIES).map { (it - BEFORE_KILL).coerceAtLeast(Duration.ZERO) }

    /**
     * Détail et couleur du centre de [image] (le HUD des bords, toujours net, ne dit rien de la scène) ; une image
     * presque noire ou brûlée par un flash perd presque tout.
     */
    fun readability(image: BufferedImage): Double {
        val x0 = image.width * 3 / 20
        val x1 = image.width - x0
        val y0 = image.height * 3 / 20
        val y1 = image.height - y0
        var detail = 0.0
        var color = 0.0
        var light = 0.0
        var count = 0
        fun luma(rgb: Int) = 0.299 * (rgb shr 16 and 255) + 0.587 * (rgb shr 8 and 255) + 0.114 * (rgb and 255)
        for (y in y0 until y1 - 2 step 2) for (x in x0 until x1 - 2 step 2) {
            val rgb = image.getRGB(x, y)
            val here = luma(rgb)
            detail += abs(here - luma(image.getRGB(x + 2, y))) + abs(here - luma(image.getRGB(x, y + 2)))
            val r = rgb shr 16 and 255
            val g = rgb shr 8 and 255
            val b = rgb and 255
            color += max(r, max(g, b)) - min(r, min(g, b))
            light += here
            count++
        }
        if (count == 0) return 0.0
        val mean = light / count
        val exposure = when {
            mean < 40 -> mean / 40
            mean > 200 -> ((255 - mean) / 55).coerceAtLeast(0.0)
            else -> 1.0
        }
        return (detail / count + 0.25 * color / count) * exposure
    }
}
