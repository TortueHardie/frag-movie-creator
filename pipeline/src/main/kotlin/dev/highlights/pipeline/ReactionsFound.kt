package dev.highlights.pipeline

import dev.highlights.montage.Reaction
import java.nio.file.Path
import kotlin.time.Duration

/** Réactions d'une partie ; [reactions] null : la capture n'a pas de piste micro séparée (ta voix est mêlée au jeu). */
data class GameReactions(val media: Path, val reactions: List<Reaction>?) {
    val hasMic: Boolean get() = reactions != null
}

/**
 * Réactions des parties ouvertes ([HighlightPipeline.listReactions]) : toutes, avec l'écart minimal du profil
 * ([spacing], appliqué à l'affichage) et la place d'une réaction dans le montage ([perClip], pour cocher d'office les
 * plus fortes qui tiennent dans la durée).
 */
data class ReactionsFound(val games: List<GameReactions>, val spacing: Duration, val perClip: Duration)
