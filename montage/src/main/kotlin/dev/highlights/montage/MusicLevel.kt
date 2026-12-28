package dev.highlights.montage

import kotlin.math.log10
import kotlin.math.pow

/**
 * Niveau du morceau dans le montage. Le son du jeu a un volume fixe : sur un morceau masterisé fort (BACK2BACK,
 * -2,6 dB) il disparaissait derrière la musique, sur un morceau faible (Undercover Martyn, -18,6 dB) il la couvrait.
 * Le gain ramène le passage utilisé au niveau médian de 20 morceaux du joueur, dont l'équilibre de départ ne change pas.
 */
object MusicLevel {
    /** Niveau médian mesuré sur 20 morceaux (28/12/2026), même calcul que [level]. */
    const val REFERENCE_DB = -7.0

    /** Correction au plus : au-delà, un morceau très faible monterait son souffle. */
    const val MAX_DB = 9.0

    /** Un passage plus faible que les temps forts de tant de dB (intro, silence) ne compte pas dans le niveau. */
    private const val GATE_DB = 10.0

    fun gain(plan: MontagePlan): Double {
        val level = level(plan.music, plan.startBeat, plan.endBeat) ?: return 1.0
        return 10.0.pow((REFERENCE_DB - level).coerceIn(-MAX_DB, MAX_DB) / 20)
    }

    /** Volume moyen (dB) des temps forts de [from] à [to] ; null si le volume des temps n'est pas connu. */
    fun level(music: MusicAnalysis, from: Int, to: Int): Double? {
        val powers = (from.coerceAtLeast(0) until minOf(to, music.beatEnergy.size)).map { music.beatEnergy[it] * music.beatEnergy[it] }.filter { it > 1e-9 }
        if (powers.isEmpty()) return null
        val top = powers.sorted()[((powers.size - 1) * 0.95).toInt()]
        val loud = powers.filter { it >= top * 10.0.pow(-GATE_DB / 10) }
        return 10 * log10(loud.average())
    }
}
