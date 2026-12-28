package dev.highlights.pipeline

import dev.highlights.core.InputException
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.Message
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.serialization.toTimecode
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.montage.InspectionCache
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.time.Duration.Companion.milliseconds

private val log = KotlinLogging.logger {}

/** Une session rattachée à sa capture retrouvée : [from], le chemin perdu, devient [to]. */
data class RelocatedCapture(val sessionFile: Path, val from: Path, val to: Path)

/** Ce que [CaptureRelocator.relocate] a rattaché. */
data class Relocation(val moved: List<RelocatedCapture>) {
    /** Vidéos retrouvées : une capture analysée avec deux profils a deux sessions, mais c'est une seule vidéo. */
    val videos: Int get() = moved.distinctBy { it.to }.size
}

/**
 * Rattache les analyses à une capture déplacée ou renommée hors de l'application : la session, la mémoire des analyses
 * et les inspections de kills suivent le nouveau chemin, rien n'est réanalysé. Les vidéos ne sont que lues.
 *
 * Une capture n'est reconnue que si c'est le même fichier ([same]) : rattacher une autre partie donnerait des kills aux
 * mauvais instants sans que rien ne le dise.
 */
class CaptureRelocator(
    private val library: AnalysisLibrary,
    private val inspections: InspectionCache,
    private val probe: suspend (Path) -> MediaInfo,
) {
    private class Lost(val sessionFile: Path, val session: Session) {
        val media: MediaInfo get() = session.media
    }

    /**
     * [picked] est le fichier choisi pour l'une des captures perdues de [sessionFiles]. Refusé ([InputException]) s'il
     * n'est aucune d'elles. Les autres captures perdues, de ces sessions comme de la mémoire des analyses, sont ensuite
     * cherchées sous leur nom dans le même dossier : on déplace rarement une seule partie.
     */
    suspend fun relocate(sessionFiles: List<Path>, picked: Path): Relocation = withContext(Dispatchers.IO) {
        val target = key(picked)
        val found = probe(target)
        val wanted = sessionFiles.map(::key).distinct().map { Lost(it, SessionStore.load(it)) }.filterNot { it.media.path.isRegularFile() }
        // Le disque rebranché entre-temps : plus rien à retrouver.
        if (wanted.isEmpty()) return@withContext Relocation(emptyList())
        // Deux captures perdues aussi semblables l'une que l'autre : le nom tranche, sinon on refuse plutôt que de deviner.
        val alike = wanted.filter { same(it.media, found) }
        val matches = if (alike.distinctBy { key(it.media.path) }.size <= 1) alike else alike.filter { it.media.path.name.equals(target.name, ignoreCase = true) }
        if (matches.isEmpty()) {
            val expected = (wanted.firstOrNull { it.media.path.name.equals(target.name, ignoreCase = true) } ?: wanted.first()).media
            throw InputException(
                Message("error.relocate.mismatch", "file" to target.name, "expected" to expected.path.name, "found" to facts(found), "wanted" to facts(expected)),
            )
        }
        val moved = matches.map { move(it, target) }.toMutableList()
        val renamed = moved.map { key(it.from) }.toSet()
        val probed = mutableMapOf(target to found)
        for (lost in wanted - matches.toSet() + othersLost(sessionFiles)) {
            // La même capture analysée avec un autre profil suit le fichier choisi, même renommé.
            val candidate = if (key(lost.media.path) in renamed) target else target.resolveSibling(lost.media.path.name)
            try {
                // La taille d'abord : elle écarte presque tout sans lancer ffprobe.
                if (!candidate.isRegularFile() || candidate.fileSize() != lost.media.sizeBytes) continue
                val media = probed[candidate] ?: probe(candidate).also { probed[candidate] = it }
                if (same(lost.media, media)) moved += move(lost, candidate)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.warn { "${lost.media.path} non rattachée à $candidate : ${e.message}" }
            }
        }
        log.info { "${moved.size} session(s) rattachée(s) dans ${target.parent}" }
        Relocation(moved)
    }

    /** Sessions de la mémoire des analyses dont la capture a disparu, hors celles déjà demandées. */
    private fun othersLost(asked: List<Path>): List<Lost> {
        val known = asked.map(::key).toSet()
        return library.entries().filter { key(it.sessionFile) !in known && !it.source.isRegularFile() }.mapNotNull { e ->
            val session = runCatching { SessionStore.load(e.sessionFile) }.onFailure { log.warn { "Session ${e.sessionFile} ignorée : ${it.message}" } }.getOrNull()
            // Deux captures du même nom écrivent la même session : celle-ci peut décrire une autre vidéo que l'entrée.
            session?.takeIf { key(it.media.path) == key(e.source) }?.let { Lost(key(e.sessionFile), it) }
        }.distinctBy { it.sessionFile }
    }

    /** La session d'abord : c'est elle qui fait foi. La mémoire et les inspections ne servent qu'à ne rien recalculer. */
    private fun move(lost: Lost, to: Path): RelocatedCapture {
        val from = lost.media.path
        SessionStore.save(lost.session.movedTo(to), lost.sessionFile)
        library.relocate(lost.sessionFile, from, to)
        inspections.relocate(from, to)
        log.info { "Capture retrouvée : $from → $to (${lost.sessionFile.name})" }
        return RelocatedCapture(lost.sessionFile, from, to)
    }

    companion object {
        /** Écart de durée toléré : deux versions de ffprobe n'arrondissent pas toujours pareil. */
        private val DURATION_SLACK = 500.milliseconds

        /**
         * [found] est-il le fichier analysé sous le nom de [known] ? Même taille à l'octet près, même durée, même image et
         * même date d'enregistrement quand les deux la portent. Le nom ne compte pas : une capture renommée reste la même,
         * et deux parties peuvent porter le même nom. Une copie recoupée ou réencodée est refusée : ses instants ont bougé.
         */
        fun same(known: MediaInfo, found: MediaInfo): Boolean =
            known.sizeBytes == found.sizeBytes &&
                (known.duration - found.duration).absoluteValue <= DURATION_SLACK &&
                known.video?.let { it.width to it.height } == found.video?.let { it.width to it.height } &&
                (known.creationTime == null || found.creationTime == null || known.creationTime == found.creationTime)

        private fun facts(media: MediaInfo): String = listOfNotNull(
            media.duration.toTimecode().substringBefore('.'),
            media.video?.let { "${it.width}x${it.height}" },
            I18n.text("unit.mb", mapOf("value" to I18n.decimal(media.sizeBytes / 1e6, 1))),
        ).joinToString(" · ")

        private fun key(path: Path): Path = path.toAbsolutePath().normalize()
    }
}

/** La même analyse, pour la capture déplacée en [path] : ses moments portent aussi le chemin de leur source. */
fun Session.movedTo(path: Path): Session =
    copy(media = media.copy(path = path), highlights = highlights.map { it.copy(source = path) })
