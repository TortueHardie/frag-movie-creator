package dev.highlights.montage

import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.session.Session
import dev.highlights.core.model.TimelineEvent
import dev.highlights.core.model.WindowGrid
import dev.highlights.testing.TestMedia
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Long montage rendu par lots de plans ([MontageRenderBuilder.batchFor]) : les mêmes images aux mêmes instants qu'en une
 * seule commande, coupes entre deux lots et fondu final compris, et la même durée de son.
 */
class BatchRenderIT : FunSpec({
    test("lots : ni trop de plans à la fois, ni plan seul à la fin") {
        MontageRenderBuilder.batchFor(40, webcams = false) shouldBe 0
        (MontageRenderBuilder.batchFor(41, webcams = false) > 0) shouldBe true
        MontageRenderBuilder.batchFor(177, webcams = true) shouldBe 0
        for (n in 41..300) MontageRenderBuilder.batches(n, 24).let { b ->
            b.flatten() shouldBe (0 until n).toList()
            b.all { it.count() in 12..24 } shouldBe true
        }
    }

    test("par lots ou d'un coup : le même montage, image pour image").config(enabledIf = { TestMedia.available }, timeout = 5.seconds * 60) {
        val ffmpeg = TestMedia.requireFfmpeg()
        // 30 i/s : les machines de GitHub mettaient plus de 2 min à 60 i/s, contre 50 s ici.
        val edit = EditSettings(fps = 30)
        val dir = Files.createTempDirectory("lots")
        val source = TestMedia.generate(dir.resolve("partie.mp4"), durationSeconds = 60)
        val media = ffmpeg.probe(source)
        val grid = WindowGrid(1.seconds, 1.seconds, media.duration)
        val session = Session(
            createdAt = Instant.EPOCH, media = media, profileId = "test",
            timeline = ScoredTimeline(grid, List(grid.count) { 0.5 }, emptyMap(), events = List(9) { TimelineEvent((5 + it * 6).seconds, "kill", 1.0, "game-events") }),
            highlights = emptyList(),
        )
        val n = 60
        val music = MusicAnalysis(
            source, 30.seconds, 120.0, List(n) { (it * 0.5).seconds }, downbeatPhase = 0,
            beatEnergy = DoubleArray(n) { 1.0 }, beatAccent = DoubleArray(n) { if (it % 4 == 0) 1.0 else 0.5 },
            sections = listOf(MusicSection(0, 16, -20.0, 0.1), MusicSection(16, n, -8.0, 1.0)), dropBeat = 16,
        )
        val settings = MontageSettings(killOffset = Duration.ZERO, maxDuration = 12.seconds).let { it.copy(motionBlur = it.motionBlur.copy(vectors = false)) }
        val plan = MontagePlanner.plan(KillGrouping.groups(listOf(session), settings), music, settings)
        (plan.clips.size >= 5) shouldBe true
        val encoder = EncoderProfile("libx264", listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "12"), false)
        val option = ffmpeg.filterScriptOption()

        suspend fun render(batch: Int): Path {
            val out = dir.resolve("montage_$batch.mp4")
            val script = dir.resolve("graphe_$batch.txt")
            val r = MontageRenderBuilder.build(MontageRenderRequest(plan, OutputFormat.SOURCE, edit, encoder, out, script, filterScriptOption = option, master = true, batch = batch))
            script.writeText(r.filterGraph)
            r.files.forEach { (f, t) -> f.writeText(t) }
            r.parts.size shouldBe if (batch == 0) 0 else MontageRenderBuilder.batches(plan.clips.size, batch).size
            r.parts.forEach { it.filterScript.writeText(it.filterGraph); ffmpeg.run(it.command) }
            ffmpeg.run(r.command)
            return out
        }

        /** Images réduites, posées sur la grille du montage : un morceau décalé d'une image se verrait. */
        suspend fun frames(file: Path): List<ByteArray> {
            val out = java.io.ByteArrayOutputStream()
            ffmpeg.run(
                FfmpegCommand(listOf("-i", file.toString(), "-map", "0:v", "-vf", "fps=${edit.fps},scale=64:36,format=gray", "-f", "rawvideo", "-"), "images de test"),
                stdout = StdoutHandler.Binary { it.copyTo(out) },
            )
            return out.toByteArray().let { b -> (0 until b.size / (64 * 36)).map { b.copyOfRange(it * 64 * 36, (it + 1) * 64 * 36) } }
        }

        val whole = render(0)
        val batched = render(3)
        val a = frames(whole)
        val b = frames(batched)
        // Toutes les images du plan, à 30 i/s aussi : le flou de coupe en perdait une par plan.
        a.size shouldBe (plan.duration.inWholeMicroseconds * edit.fps / 1_000_000.0).roundToInt()
        b.size shouldBe a.size
        a.zip(b).forEachIndexed { i, (x, y) ->
            withClue("image $i") { (x.indices.sumOf { abs((x[it].toInt() and 0xFF) - (y[it].toInt() and 0xFF)) }.toDouble() / x.size < 3.0) shouldBe true }
        }
        val (p, q) = ffmpeg.probe(whole) to ffmpeg.probe(batched)
        q.audio.size shouldBe 1
        ((p.duration - q.duration).absoluteValue < 0.05.seconds) shouldBe true
        dir.toFile().deleteRecursively()
    }
})
