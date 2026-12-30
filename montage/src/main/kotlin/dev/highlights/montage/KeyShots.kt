package dev.highlights.montage

/**
 * Les plans dont on se souvient (la drop, l'ouverture, puis le plan tenu avant la drop) : quel groupe les mérite. L'ordre est celui du joueur
 * (29/12), qui ne regarde que ce que le plan montre :
 * 1. plusieurs one taps à la tête d'affilée ;
 * 2. plusieurs tirs à la tête propres ([CLEAN_SHOTS] balles au plus chacun) ;
 * 3. un one tap à la tête ;
 * 4. un tir à la tête propre ;
 * 5. plusieurs tirs à la tête moins propres ;
 * 6. un autre tir à la tête ;
 * 7. un double kill sans tir à la tête ;
 * 8. le reste : une rafale.
 *
 * [KillGroup.rank] ne convient pas ici : il compte ce que le plan ne montre pas. Le dernier kill d'un ace (neuf balles,
 * pas à la tête, mort juste après) ouvrait devant un tir à la tête de deux balles à bout portant, et un double kill en
 * 13 et 8 balles tenait la drop.
 * Au même niveau : l'ace ou le clutch, puis le moins de balles, puis le rang.
 */
object KeyShots {
    /** Balles au plus d'un tir à la tête propre : les vrais one taps sont rares (2 sur 130 kills en dix parties). */
    private const val CLEAN_SHOTS = 3

    /**
     * Lisibilité ([KillTraits.view]) demandée à chaque kill. Sur 181 kills classés à l'œil, 81 des 98 bien visibles
     * l'atteignent, 11 des 40 petits ou en partie cachés, 1 des 43 cachés ; à 0,5, 31 des 40 petits passaient.
     */
    private const val CLEAR_VIEW = 0.8

    private const val ONE_TAPS = 7
    private const val CLEAN_STREAK = 6
    private const val ONE_TAP = 5
    private const val CLEAN = 4
    private const val HEADSHOT_STREAK = 3
    private const val HEADSHOT = 2
    private const val MULTI = 1
    private const val REST = 0

    /** Niveau d'un groupe, de [REST] à [ONE_TAPS] ; un flick franc en fait gagner un. */
    internal fun level(g: KillGroup): Int {
        fun clean(t: KillTraits) = t.headshot && t.shots in 1..CLEAN_SHOTS
        val multi = g.kills.size > 1
        val base = when {
            multi && g.traits.isNotEmpty() && g.traits.all { it.oneTap } -> ONE_TAPS
            multi && g.traits.isNotEmpty() && g.traits.all(::clean) -> CLEAN_STREAK
            // Double kill mêlé : il vaut au moins son plus beau kill.
            g.traits.any { it.oneTap } -> ONE_TAP
            g.traits.any(::clean) -> CLEAN
            multi && g.traits.isNotEmpty() && g.traits.all { it.headshot } -> HEADSHOT_STREAK
            g.traits.any { it.headshot } -> HEADSHOT
            multi -> MULTI
            else -> REST
        }
        return if (g.traits.any { it.flick >= KillTraits.STRONG_FLICK }) (base + 1).coerceAtMost(ONE_TAPS) else base
    }

    /**
     * Niveau corrigé de la distance : un tir à la tête seul, propre mais pas parfaitement lisible, est presque toujours
     * une cible minuscule. Il passe après les tirs à la tête qu'on voit bien, avant ce qui n'en est pas un. Un one tap ou
     * une série garde son rang.
     */
    private fun worth(g: KillGroup): Double {
        val level = level(g)
        return if (g.kills.size == 1 && level in HEADSHOT..CLEAN && (g.leastView ?: 1.0) < 1.0) MULTI + level / 8.0 else level.toDouble()
    }

    /** Les groupes à la tête bien visibles et sans mort aussitôt après, du plus beau au moins beau ; vide si le jeu ne dit rien des tirs. */
    internal fun stars(groups: List<KillGroup>): List<KillGroup> = sorted(groups.filter { level(it) >= HEADSHOT && clear(it) && !it.outcome.traded })

    /** Balles par kill ; inconnues : derrière les autres. */
    private fun shots(g: KillGroup): Double = g.traits.mapNotNull { it.shots }.takeIf { it.isNotEmpty() }?.average() ?: Double.MAX_VALUE

    /** L'ennemi se voit bien à chaque kill de [g] ; vrai si on ne l'a pas regardé. */
    internal fun clear(g: KillGroup) = (g.leastView ?: 1.0) >= CLEAR_VIEW

    /**
     * [groups] du plus digne au moins digne. L'ennemi mal visible, ou le joueur mort aussitôt après, passe derrière tous
     * les autres. Ni tête ni balles connues dans aucun groupe (autre jeu) : le rang, parmi les kills assez lisibles.
     */
    fun sorted(groups: List<KillGroup>): List<KillGroup> {
        val known = groups.any { g -> g.traits.any { it.headshot || it.shots != null } }
        return groups.sortedWith(
            compareByDescending<KillGroup> { it.lead }
                .thenByDescending { clear(it) && !(known && it.outcome.traded) }
                .thenByDescending { clear(it) }
                .thenByDescending { if (clear(it)) 1.0 else it.leastView ?: 1.0 }
                .thenByDescending { if (known) worth(it) else 0.0 }
                .thenByDescending { known && (it.outcome.ace || it.outcome.clutch) }
                .thenBy { if (known) shots(it) else 0.0 }
                .thenByDescending { it.rank }
                .thenBy { it.kills.first() },
        )
    }
}
