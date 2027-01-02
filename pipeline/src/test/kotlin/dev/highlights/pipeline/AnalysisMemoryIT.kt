package dev.highlights.pipeline

import dev.highlights.core.config.AppConfig
import dev.highlights.core.config.FfmpegSettings
import dev.highlights.core.config.LoadedConfig
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.MomentOrigin
import dev.highlights.core.model.SelectionTarget
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.TimelineEvent
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.testing.TestMedia
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.attribute.FileTime
import kotlin.io.path.Path
import kotlin.io.path.getLastModifiedTime
import kotlin.time.Duration.Companion.seconds

/** Une capture déjà analysée n'est pas réanalysée : la session est reprise, les moments décochés le restent. */
class AnalysisMemoryIT : FunSpec({
    test("reprise d'une analyse déjà faite").config(enabledIf = { TestMedia.available }, timeout = 5.seconds * 60) {
        val root = tempdir().toPath()
        val video = TestMedia.generate(
            Files.createDirectories(root.resolve("League of Legends")).resolve("partie.mp4"),
            durationSeconds = 40,
            audioTracks = listOf(TestMedia.AudioTrackSpec("Game", bursts = listOf(10.0..12.0, 28.0..30.0))),
        )
        val config = LoadedConfig(
            app = AppConfig(
                ffmpeg = FfmpegSettings(hwaccelDecode = null),
                outputDir = root.resolve("out").toString(),
                profilesDir = Path("../config/profiles").toAbsolutePath().toString(),
                workDir = root.resolve("work").toString(),
            ),
            baseDir = root,
            source = null,
        )
        val pipeline = Pipelines.create(config, TestMedia.requireFfmpeg())
        val all = AnalyzeOptions(target = SelectionTarget(all = true))

        val first = pipeline.analyze(video, all, ProgressReporter.NONE)
        first.reused shouldBe false
        first.session.highlights shouldHaveSize 2
        pipeline.library.entries() shouldHaveSize 1

        // L'utilisateur décoche un moment ; la session est enregistrée.
        val edited = first.session.copy(highlights = first.session.highlights.mapIndexed { i, h -> if (i == 0) h.copy(enabled = false) else h })
        SessionStore.save(edited, first.sessionFile)

        // Une nouvelle instance (application relancée) reprend l'analyse, avec la cible demandée cette fois.
        val again = Pipelines.create(config, TestMedia.requireFfmpeg()).analyze(video, AnalyzeOptions(target = SelectionTarget(topN = 1)), ProgressReporter.NONE)
        again.reused shouldBe true
        again.sessionFile shouldBe first.sessionFile.toAbsolutePath().normalize()
        again.session.timeline shouldBe first.session.timeline
        again.session.highlights shouldHaveSize 1
        // La cible « tout » redonne les deux moments, le premier toujours décoché.
        val back = pipeline.analyze(video, all, ProgressReporter.NONE)
        back.reused shouldBe true
        back.session.highlights.map { it.enabled } shouldBe listOf(false, true)

        // Analyse périmée (détection changée depuis) : refaite, les moments décochés, retouchés et ajoutés gardés.
        fun outdate(session: Session) {
            // Un kill, pour que la partie compte dans les statistiques : la mise à jour part de là.
            val kill = TimelineEvent(11.seconds, "kill", 1.0, "essai")
            SessionStore.save(session.copy(timeline = session.timeline.copy(events = listOf(kill))), first.sessionFile)
            pipeline.library.record(pipeline.library.entries().single().copy(fingerprint = "ancienne"))
        }
        val (unticked, second) = back.session.highlights
        val length = second.range.end - second.range.start
        val adjusted = second.copy(id = "m001", range = TimeRange(second.range.start, second.range.start + length * 0.75), origin = MomentOrigin.ADJUSTED)
        val added = second.copy(id = "m002", range = TimeRange(0.5.seconds, 2.5.seconds), peak = 1.seconds, origin = MomentOrigin.ADDED)
        val edits = back.session.copy(highlights = listOf(added, unticked, adjusted))
        fun List<Highlight>.choices() = map { Triple(it.range, it.enabled, it.origin) }

        outdate(edits)
        pipeline.refreshOutdated(ProgressReporter.NONE) shouldBe 1
        val updated = SessionStore.load(first.sessionFile)
        updated.timeline.events shouldBe first.session.timeline.events // vraiment refaite
        updated.highlights.choices() shouldBe edits.highlights.choices()
        pipeline.library.entries().single().fingerprint shouldBe AnalysisLibrary.fingerprint(first.profile)

        // Rechoisir la capture la met à jour aussi, sans rien perdre.
        outdate(edits)
        val reopened = pipeline.analyze(video, all, ProgressReporter.NONE)
        reopened.reused shouldBe false
        reopened.session.highlights.choices() shouldBe edits.highlights.choices()

        // Forcé : tout repart de zéro.
        pipeline.analyze(video, all.copy(reuse = false), ProgressReporter.NONE).session.highlights.choices() shouldBe first.session.highlights.choices()

        // Forcé, autre profil ou capture modifiée : nouvelle analyse.
        pipeline.analyze(video, all.copy(reuse = false), ProgressReporter.NONE).reused shouldBe false
        pipeline.analyze(video, all.copy(profileId = "default"), ProgressReporter.NONE).reused shouldBe false
        pipeline.library.entries() shouldHaveSize 2
        Files.setLastModifiedTime(video, FileTime.fromMillis(video.getLastModifiedTime().toMillis() + 60_000))
        pipeline.analyze(video, all, ProgressReporter.NONE).reused shouldBe false
        pipeline.analyze(video, all, ProgressReporter.NONE).reused shouldBe true
    }
})
