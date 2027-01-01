package dev.highlights.pipeline

import dev.highlights.core.model.OutputFormat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.Path
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/** Sorte de vidéo, d'après le nom que lui donne l'export (`<jeu>_<date>_<sorte>`). */
enum class MadeKind(internal val token: String) {
    KILLS("killmontage"), ONE_TAPS("onetaps"), FAILS("fails"), REACTIONS("reactions"), HIGHLIGHTS("highlights"), RECAP("recap"), CLIP("clip"), OTHER("");

    companion object {
        fun of(stem: String): MadeKind = entries.firstOrNull { it.token.isNotEmpty() && "_${it.token}" in stem } ?: OTHER
    }
}

/** Morceau lu dans le nom de son fichier : « Artiste - Titre (Official Video)(1) » → titre et artiste. */
data class SongName(val title: String, val artist: String?) {
    companion object {
        /** Ce que les téléchargements ajoutent au titre ; « (feat. X) » ou « (Remix) » en font partie et restent. */
        private val NOISE = Regex("""[(\[][^)\]]*\b(official|lyrics?|video|audio|soundtrack|ost|visualizer|hd|4k|clip)\b[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
        private val COPY = Regex("""\s*\(\d{1,2}\)\s*$""")
        private val SPACES = Regex("""\s{2,}""")

        fun of(fileName: String): SongName {
            fun clean(text: String) = text.replace(COPY, "").replace(NOISE, "").replace(SPACES, " ").trim(' ', '-', '_')
            val stem = fileName.replace('_', ' ').replace(COPY, "")
            val cut = stem.indexOf(" - ")
            val artist = if (cut > 0) clean(stem.substring(0, cut)).ifEmpty { null } else null
            val title = clean(if (cut > 0) stem.substring(cut + 3) else stem)
            return SongName(title.ifEmpty { stem.trim() }, artist)
        }
    }
}

/**
 * Vidéo faite par l'application : [files] un fichier par format (le premier est celui qu'on montre), [sources] les
 * captures qui y passent, [pictureAt] les instants de la vidéo où prendre son image. Ce que son rapport ne dit pas
 * (rapport effacé, ancienne version) reste vide.
 */
data class MadeVideo(
    val files: List<Path>,
    val kind: MadeKind,
    val madeAt: Instant,
    val music: Path? = null,
    val duration: Duration? = null,
    val profileId: String? = null,
    val sources: List<Path> = emptyList(),
    val pictureAt: List<Duration> = emptyList(),
) {
    val file: Path get() = files.first()
    val song: SongName? get() = music?.let { SongName.of(it.nameWithoutExtension) }
}

/** Les vidéos du dossier de sortie, la plus récente d'abord. Lecture seule. */
object VideoShelf {
    private val json = Json { ignoreUnknownKeys = true }

    fun list(dir: Path): List<MadeVideo> {
        if (!dir.isDirectory()) return emptyList()
        return dir.listDirectoryEntries("*.mp4")
            // Un rendu en cours s'appelle « .part.mp4 » : pas encore une vidéo.
            .filter { it.isRegularFile() && !it.name.endsWith(".part.mp4") }
            .groupBy(::stem)
            .map { (stem, files) -> read(dir, stem, files.sortedBy { it.name.length }) }
            .sortedByDescending { it.madeAt }
    }

    /** Nom commun aux formats d'une même vidéo : sans « _9x16 » ni « _16x9 ». */
    private fun stem(file: Path): String =
        OutputFormat.entries.map { it.fileSuffix }.filter { it.isNotEmpty() }.fold(file.nameWithoutExtension) { name, suffix -> name.removeSuffix(suffix) }

    private fun read(dir: Path, stem: String, files: List<Path>): MadeVideo {
        val modified = files.first().getLastModifiedTime().toInstant()
        val kind = MadeKind.of(stem)
        val report = dir.resolve("$stem.json").takeIf { it.exists() }
            ?.let { runCatching { json.parseToJsonElement(it.readText()).jsonObject }.getOrNull() }
            ?: return MadeVideo(files, kind, modified)
        val clips = report.list("clips")
        val moments = report.list("highlights").filter { it.number("order") != null }
        val sources = (clips.mapNotNull { it.text("source") } + (report["sources"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } + listOfNotNull(report.text("source")))
            .distinct().mapNotNull { runCatching { Path(it) }.getOrNull() }
        return MadeVideo(
            files = files,
            kind = kind,
            madeAt = report.text("generatedAt")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: modified,
            music = report.text("music")?.let { runCatching { Path(it) }.getOrNull() },
            duration = (report.number("durationSeconds") ?: report.number("totalDurationSeconds"))?.seconds,
            profileId = report.text("profile"),
            sources = sources,
            pictureAt = if (clips.isNotEmpty()) montagePictures(clips) else momentPictures(moments),
        )
    }

    /** Les plans qui comptent : celui de la drop, puis ceux qui ont le plus de kills ; jamais le tout début (fondu). */
    private fun montagePictures(clips: List<JsonObject>): List<Duration> = clips
        .sortedByDescending { c -> (c["kills"] as? JsonArray)?.size ?: 0 }
        .sortedByDescending { c -> (c["onDrop"] as? JsonPrimitive)?.contentOrNull == "true" }
        .mapNotNull { c -> ((c["killsInMontage"] as? JsonArray)?.lastOrNull() as? JsonPrimitive)?.doubleOrNull }
        .filter { it > 1 }.take(Pictures.TRIES).map { (it.seconds - Pictures.BEFORE_KILL).coerceAtLeast(ZERO) }

    /** Le milieu des premiers moments, dans l'ordre de la vidéo. */
    private fun momentPictures(moments: List<JsonObject>): List<Duration> {
        var at = 0.0
        return moments.sortedBy { it.number("order") }.map { m ->
            val length = m.number("durationSeconds") ?: 0.0
            (at + length / 2).seconds.also { at += length }
        }.take(Pictures.TRIES)
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
}
