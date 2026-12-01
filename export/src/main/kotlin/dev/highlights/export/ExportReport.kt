package dev.highlights.export

import dev.highlights.core.model.Highlight
import dev.highlights.core.serialization.roundTo
import dev.highlights.core.serialization.toTimecode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ExportReport(
    val generatedAt: String,
    /** Première capture (la seule, le plus souvent). */
    val source: String,
    /** Toutes les captures, quand le montage en réunit plusieurs. */
    val sources: List<String> = emptyList(),
    val profile: String,
    val encoder: String,
    val outputs: List<ReportOutput>,
    val totalDurationSeconds: Double,
    val highlights: List<ReportHighlight>,
    val skippedHighlights: List<ReportHighlight>,
    /** Répliques candidates au sous-titre et celles gardées (montage story mot à mot) ; null sinon. */
    val captions: ReportCaptions? = null,
)

/** Choix des répliques sous-titrées : qui a choisi (`model:<fichier>`, `rule`), en combien de temps, parmi quoi. */
@Serializable
data class ReportCaptions(
    val source: String,
    val seconds: Double,
    /** Amis distingués à la voix sur la piste du chat (0 : une seule couleur). */
    val friends: Int,
    /** Nombre maximal de répliques demandé. */
    val max: Int,
    val lines: List<ReportCaption>,
)

/** Une phrase candidate : instant dans la vidéo, qui parle (ME, FRIEND n), texte, gardée ou non, et pourquoi. */
@Serializable
data class ReportCaption(
    val atSeconds: Double,
    val who: String,
    val text: String,
    val kept: Boolean,
    val why: String? = null,
    /** Capture et instant (s) dans la capture où la phrase est dite : la miniature de la vidéo des réactions y prend son texte. */
    val source: String? = null,
    val sourceSeconds: Double? = null,
)

@Serializable
data class ReportOutput(val format: String, val path: String)

@Serializable
data class ReportHighlight(
    val id: String,
    /** Position dans le montage (1 = premier), null si non exporté. */
    val order: Int?,
    val start: String,
    val end: String,
    val peak: String,
    val startSeconds: Double,
    val endSeconds: Double,
    val durationSeconds: Double,
    val score: Double,
    val contributions: Map<String, Double>,
    /** Capture d'où vient le moment, quand le montage en réunit plusieurs. */
    val source: String? = null,
    /** Pic du score en secondes (instant de la miniature) ; null dans les rapports écrits avant. */
    val peakSeconds: Double? = null,
    /** Événements du moment par type, ex. {"kill": 2} ; vide dans les rapports écrits avant. */
    val events: Map<String, Int> = emptyMap(),
) {
    companion object {
        fun of(h: Highlight, order: Int?, withSource: Boolean = false) = ReportHighlight(
            id = h.id,
            order = order,
            start = h.range.start.toTimecode(),
            end = h.range.end.toTimecode(),
            peak = h.peak.toTimecode(),
            startSeconds = h.range.start.inWholeMilliseconds / 1000.0,
            endSeconds = h.range.end.inWholeMilliseconds / 1000.0,
            durationSeconds = h.range.length.inWholeMilliseconds / 1000.0,
            score = h.score.roundTo(3),
            contributions = h.contributions.mapValues { it.value.roundTo(3) },
            source = if (withSource) h.source.toString() else null,
            peakSeconds = h.peak.inWholeMilliseconds / 1000.0,
            events = h.events,
        )
    }
}

internal val reportJson = Json {
    prettyPrint = true
    encodeDefaults = true
}
