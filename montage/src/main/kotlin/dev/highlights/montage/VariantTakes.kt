package dev.highlights.montage

import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.MusicFeel
import kotlin.time.Duration

/**
 * Parti pris d'une version proposée. Les variantes de grille (échelle, place de la drop) montraient les mêmes kills dans
 * le même ordre : de 0,71 à 0,94 de ressemblance entre cinq musiques (12/12). Un parti pris change ce qui se voit.
 */
enum class Take {
    /** Le montage tel que le moteur le préfère. */
    BASE,

    /** Un autre kill sur la drop, le meilleur en ouverture, un autre ordre, et le rythme et les effets opposés. */
    CONTRAST,

    /** L'autre moment fort du morceau comme drop, un troisième ordre des kills. */
    OTHER_DROP,
}

/** Autres drops possibles d'un morceau : les débuts de section où la musique monte presque autant qu'à la drop retenue. */
object DropCandidates {
    /** Montée d'intensité minimale à l'entrée de la section. */
    private const val MIN_RISE = 0.15

    /** Écart d'intensité toléré avec la section la plus forte. */
    private const val MAX_BELOW = 0.2

    /** Une autre drop est un autre moment : à au moins huit mesures de celle retenue. */
    private const val MIN_BEATS_APART = 32

    /** Musique qu'il faut encore après elle. */
    private const val MIN_BEATS_AFTER = 32

    /** Du plus marqué au moins marqué, au plus [max] ; vide si le joueur a posé sa drop : il a déjà choisi. */
    fun of(music: MusicAnalysis, max: Int = 2): List<Int> {
        if (music.dropByHand != null || music.sections.isEmpty()) return emptyList()
        val top = music.sections.maxOf { it.intensity }
        return music.sections.zipWithNext()
            .filter { (before, s) ->
                s.intensity - before.intensity >= MIN_RISE && s.intensity >= top - MAX_BELOW &&
                    kotlin.math.abs(s.startBeat - music.dropBeat) >= MIN_BEATS_APART && music.beats.size - s.startBeat >= MIN_BEATS_AFTER
            }
            .sortedByDescending { (before, s) -> s.intensity - before.intensity + s.intensity }
            .map { it.second.startBeat }.take(max)
    }

    /** [music] avec la drop au temps [beat], début d'une section. */
    fun apply(music: MusicAnalysis, beat: Int): MusicAnalysis = music.copy(dropBeat = beat, sections = MusicAnalyzer.classify(music.sections, beat))
}

/** Ce qu'un parti pris change avant la planification. */
internal object VariantTakes {
    /** Écart de rang au plus entre deux groupes échangés par un nouvel ordre : un kill faible ne passe pas devant un ace. */
    private const val SHUFFLE = 0.5

    data class Prepared(val groups: List<KillGroup>, val music: MusicAnalysis, val settings: MontageSettings)

    /** Partis pris qui donnent quelque chose sur ce morceau, dans l'ordre où ils sont proposés. */
    fun available(music: MusicAnalysis): List<Take> =
        listOfNotNull(Take.CONTRAST, Take.OTHER_DROP.takeIf { DropCandidates.of(music).isNotEmpty() })

    /** [fastBase] : le montage préféré a des parties rapides ; le contraste prend l'autre rythme. */
    fun prepare(take: Take, groups: List<KillGroup>, music: MusicAnalysis, settings: MontageSettings, fastBase: Boolean): Prepared = when (take) {
        Take.BASE -> Prepared(groups, music, settings)
        Take.CONTRAST -> {
            // Un ressenti dit ou appris du joueur l'emporte : seuls les effets changent alors.
            val feel = if (settings.fastParts.feel != MusicFeel.AUTO) settings.fastParts.feel else if (fastBase) MusicFeel.CALM else MusicFeel.FAST
            val calm = feel == MusicFeel.CALM
            val density = when (settings.effectDensity) {
                EffectDensity.BALANCED -> if (calm) EffectDensity.HEAVY else EffectDensity.SOBER
                EffectDensity.HEAVY, EffectDensity.SOBER -> EffectDensity.BALANCED
            }
            Prepared(reorder(groups, 1), music, settings.copy(effectDensity = density, fastParts = settings.fastParts.copy(feel = feel)))
        }
        Take.OTHER_DROP -> Prepared(reorder(groups, 2), DropCandidates.of(music).firstOrNull()?.let { DropCandidates.apply(music, it) } ?: music, settings)
    }

    /**
     * Mêmes kills, autres places : le [first]-ième suivant du classement de la drop ([KeyShots]) la prend, les autres se mélangent entre
     * voisins de rang. Le tirage ne dépend que des kills : la version choisie après l'aperçu est refaite à l'identique.
     */
    private fun reorder(groups: List<KillGroup>, first: Int): List<KillGroup> {
        if (groups.size < 4) return groups
        val sorted = KeyShots.sorted(groups)
        val lead = sorted[first.coerceAtMost(sorted.lastIndex)]
        val top = groups.maxOf { it.rank }
        return groups.map { g ->
            if (g === lead) g.copy(lead = true, taste = g.taste + (top - g.rank) + SHUFFLE + 0.1)
            else g.copy(taste = g.taste + SHUFFLE * (draw(g.kills.first(), first) - 0.5))
        }
    }

    /** Tirage fixe de 0 à 1 tiré de l'instant du kill. */
    private fun draw(kill: Duration, salt: Int): Double {
        var h = kill.inWholeMilliseconds * 1_000_003 + salt * 7_919
        h = h xor (h ushr 13)
        h *= 0x5bd1e995
        h = h xor (h ushr 15)
        return h.mod(1000L) / 999.0
    }
}
