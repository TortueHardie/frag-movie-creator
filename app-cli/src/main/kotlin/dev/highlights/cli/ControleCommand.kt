package dev.highlights.cli

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import dev.highlights.core.HighlightsException
import dev.highlights.core.progress.ProgressTracker
import dev.highlights.core.serialization.Durations
import dev.highlights.core.serialization.toTimecode
import dev.highlights.montage.ExpectedKill
import dev.highlights.montage.MontageReport
import dev.highlights.montage.ShownKill
import dev.highlights.pipeline.Pipelines
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * `app controle` : relit la vidéo d'un montage et vérifie que chaque kill de son rapport s'y voit, à l'instant prévu. Quand
 * la capture a ses instants exacts relevés (`exact` d'un fichier de `verite/`), le kill est jugé sur la vraie mort et non
 * sur celle que le montage croyait. Code 1 si un kill est caché ou décalé.
 */
class ControleCommand : PipelineCommand("controle") {
    private val reportFile by argument("RAPPORT", help = "Rapport du montage (.json), à côté de sa vidéo").path(mustExist = true, canBeDir = false)
    private val tolerance by option("--tolerance", help = "Écart toléré entre le kill à l'image et l'instant prévu, en ms (défaut : 70)").int().default(70)
    private val truths by option("--verite", help = "Dossier des instants exacts (défaut : ./verite)").path(mustExist = true, canBeFile = false)
    private val out by option("-o", "--out", help = "Dossier des images des kills en défaut (défaut : <dossier de travail>/controle/<rapport>)").path(canBeFile = false)

    override fun help(context: Context) =
        "Relit la vidéo d'un montage : chaque kill s'y voit-il, à l'instant prévu ? Écrit une image (montage | capture) par kill en défaut."

    override fun run() {
        val report = readReport(reportFile)
        val pipeline = Pipelines.create(env.config)
        val exact = exactKills()
        val planned = expected(report)
        val present = planned.filter { it.source.isRegularFile() }
        if (present.size < planned.size) echo("${planned.size - present.size} kill(s) non vérifié(s) : capture introuvable", err = true)
        if (present.isEmpty()) {
            echo("Aucun kill à vérifier.", err = true)
            throw ProgramResult(2)
        }
        val progress = ConsoleProgress()
        val video = execute { video(report) }
        val shown = try {
            execute { pipeline.checkMontage(video, present, ProgressTracker(listener = progress).root) }
        } finally {
            progress.finish()
        }
        // Presque rien ne ressemble : cadrage que la comparaison ne sait pas lire, ou vidéo d'un autre rapport.
        if (shown.count { it.hidden } > shown.size * UNREADABLE) {
            echo("Vidéo illisible pour ce contrôle : ${shown.count { it.hidden }} kills sur ${shown.size} ne ressemblent à rien de leur capture.", err = true)
            throw ProgramResult(2)
        }
        val limit = tolerance.milliseconds
        val hidden = shown.filter { it.hidden }
        val off = shown.filter { it.off(limit) }
        val real = shown.mapNotNull { s -> realError(s, exact)?.let { s to it } }
        val wrong = real.filter { (s, e) -> e.absoluteValue > limit + ROUNDING && !s.off(limit) }
        echo("${video.name} : ${shown.size} kills relus (tolérance $tolerance ms)")
        echo("  cachés (jamais à l'image à leur instant)     : ${hidden.size}")
        echo("  décalés par rapport au plan                  : ${off.size}")
        echo("  calés sur la mauvaise balle (vraie mort relevée pour ${real.size}) : ${wrong.size}")
        echo("  pour information, plan ouvert sur le kill : ${shown.count { !it.hidden && !it.approach }}, coupé juste après : ${shown.count { !it.hidden && !it.aftermath }}")
        val bad = (hidden.map { it to "caché, ressemblance %.2f".format(Locale.ROOT, it.similarity) } +
            off.map { it to "décalé de ${signed(it.offset!!)}" } +
            wrong.map { (s, e) -> s to "vraie mort à ${signed(e)}" }).sortedBy { it.first.kill.planned }
        if (bad.isEmpty()) {
            echo("Tous les kills sont à l'image, à leur instant.")
            return
        }
        val dir = (out ?: env.config.workDir.resolve("controle").resolve(reportFile.nameWithoutExtension)).toAbsolutePath().normalize().createDirectories()
        execute {
            val slots = Semaphore(PARALLEL_PICTURES)
            bad.distinctBy { it.first.kill }.take(MAX_PICTURES).map { (s, _) ->
                async { slots.withPermit { pipeline.checkPicture(video, s.kill, dir.resolve(pictureName(s.kill))) } }
            }.awaitAll()
        }
        bad.forEach { (s, why) -> echo("  ${s.kill.planned.toTimecode()}  plan ${s.kill.clip + 1}, ${s.kill.source.name} ${s.kill.at.toTimecode()} : $why") }
        echo("Images (montage | capture) : $dir")
        throw ProgramResult(1)
    }

    private fun expected(report: MontageReport): List<ExpectedKill> = report.clips.flatMapIndexed { i, c ->
        c.kills.zip(c.killsInMontage).map { (at, planned) -> ExpectedKill(i, Path.of(c.source), checkNotNull(Durations.parseOrNull(at)) { "instant illisible : $at" }, planned.seconds) }
    }

    /** La vidéo du rapport en paysage (le recadrage vertical déplace l'image) ; à côté du rapport s'il a été déplacé. */
    private suspend fun video(report: MontageReport): Path {
        val found = report.outputs.map(Path::of).mapNotNull { p -> listOf(p, reportFile.toAbsolutePath().resolveSibling(p.name)).firstOrNull { it.isRegularFile() } }
        if (found.isEmpty()) throw HighlightsException("vidéo du montage introuvable : ${report.outputs.joinToString()}")
        val pipeline = Pipelines.create(env.config)
        return found.firstOrNull { p -> pipeline.probe(p).video?.let { it.width >= it.height } == true }
            ?: throw HighlightsException("seulement des vidéos verticales dans ce rapport : contrôle possible en 16:9 ou au format source")
    }

    /** Retard de la vraie mort sur l'instant prévu, à l'image ; null si elle n'est pas relevée ou si le kill ne se voit pas. */
    private fun realError(s: ShownKill, exact: Map<Pair<String, Long>, List<Duration>>): Duration? {
        val offset = s.offset ?: return null
        val kills = exact[s.kill.source.name.lowercase() to s.kill.source.fileSize()] ?: return null
        val real = kills.minBy { (it - s.kill.at).absoluteValue }.takeIf { (it - s.kill.at).absoluteValue <= SAME_KILL } ?: return null
        return offset + (real - s.kill.at)
    }

    private fun exactKills(): Map<Pair<String, Long>, List<Duration>> {
        val dir = truths ?: Path("verite").takeIf { it.isDirectory() } ?: return emptyMap()
        val files = Files.walk(dir).use { w -> w.filter { it.isRegularFile() && it.extension in setOf("yaml", "yml") }.toList() }
        return files.map { execute { GroundTruth.load(it) } }.mapNotNull { t -> t.exact?.let { (t.capture.name.lowercase() to t.capture.sizeBytes) to it.kills.map(ExactKill::at) } }.toMap()
    }

    private fun pictureName(k: ExpectedKill) = "%07.3fs_plan%03d.jpg".format(Locale.ROOT, k.planned / 1.seconds, k.clip + 1)

    private fun signed(d: Duration) = "%+d ms".format(d.inWholeMilliseconds)

    private companion object {
        val SAME_KILL = 2.5.seconds

        /**
         * Deux images à 60 img/s : celle du montage est la première après l'instant prévu, celle de la capture est à une image
         * près. La balle précède déjà l'icône de 0,07 s au plus : sans cette marge, des kills bien calés sortaient à +73 à +87 ms.
         */
        val ROUNDING = 34.milliseconds

        /** Part de kills cachés au-delà de laquelle c'est la comparaison qui échoue, pas le montage. */
        const val UNREADABLE = 0.6
        const val MAX_PICTURES = 40
        const val PARALLEL_PICTURES = 4
    }
}
