package dev.highlights.ui

import dev.highlights.core.config.AppConfig
import dev.highlights.core.config.FfmpegSettings
import dev.highlights.core.config.LoadedConfig
import dev.highlights.core.session.SessionStore
import dev.highlights.pipeline.Pipelines
import dev.highlights.testing.TestMedia
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** « Retrouver le fichier » de bout en bout : analyser, déplacer les vidéos, rouvrir, montrer où elles sont. */
class RelocationIT : FunSpec({
    test("captures déplacées : mauvaise vidéo refusée, la bonne rattachée, l'autre partie du dossier aussi").config(
        enabledIf = { TestMedia.available }, timeout = 3.minutes,
    ) {
        val root = tempdir().toPath()
        val before = root.resolve("avant").createDirectories()
        val after = root.resolve("apres").createDirectories()
        val names = listOf("un.mp4", "deux.mp4")
        names.forEachIndexed { i, name ->
            val burst = 5.0 + 4 * i
            TestMedia.generate(before.resolve(name), durationSeconds = 20 + i, audioTracks = listOf(TestMedia.AudioTrackSpec("Game", listOf(burst..burst + 2))))
        }
        val config = LoadedConfig(
            app = AppConfig(
                ffmpeg = FfmpegSettings(hwaccelDecode = null), outputDir = root.resolve("out").toString(),
                profilesDir = Path("../config/profiles").toAbsolutePath().toString(), workDir = root.resolve("work").toString(),
            ),
            baseDir = Path("../config").toAbsolutePath().normalize(), source = null,
        )
        val platform = RecordingPlatform()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val controller = AppController(scope, platform, WatchPrefsStore(root.resolve("watch.json")), firstRunPrefs = FirstRunPrefsStore(root.resolve("first-run.json")), modelsPrefs = ModelsPrefsStore(root.resolve("models.json")), recorders = { RecorderDetector(RecorderEnvironment.fake(root)) }) {
            Backend(Pipelines.create(config, TestMedia.requireFfmpeg()), Path("app.yaml"))
        }
        suspend fun await(predicate: (UiState) -> Boolean): UiState = withTimeout(90.seconds) { controller.state.first(predicate) }
        try {
            await { it.config is ConfigStatus.Ready }
            controller.dropFiles(names.map(before::resolve))
            await { it.sources.size == 2 && it.job == null }
            controller.analyze()
            await { it.session != null && it.job == null && it.library.size == 2 }
            controller.dismissError()
            val files = controller.state.value.session!!.entries.associate { it.session.media.path.fileName.toString() to it.file }

            names.forEach { before.resolve(it).moveTo(after.resolve(it)) }
            controller.openLibraryItem(files.getValue("un.mp4"))
            val opened = await { it.error != null && it.job == null && it.session?.entries?.size == 1 }
            opened.error!!.lost shouldBe listOf(files.getValue("un.mp4"))
            opened.lostCaptures shouldBe setOf(before.resolve("un.mp4"))

            // L'autre partie, à la place de celle-ci : refusée, et la boîte propose toujours de chercher.
            platform.video = after.resolve("deux.mp4")
            controller.findCapture(opened.error!!.lost)
            val refused = await { it.error?.message?.contains("deux.mp4") == true && it.job == null }
            refused.error!!.lost shouldHaveSize 1
            refused.session!!.sessions.single().media.path shouldBe before.resolve("un.mp4")
            SessionStore.load(files.getValue("un.mp4")).media.path shouldBe before.resolve("un.mp4")

            platform.video = after.resolve("un.mp4")
            controller.findCapture(refused.error!!.lost)
            val done = await { it.relocation != null && it.job == null }
            platform.asked.last() shouldContain "un.mp4"
            done.relocation shouldBe RelocationDone(videos = 2)
            done.error.shouldBeNull()
            done.lostCaptures.shouldBeEmpty()
            done.session!!.sessions.single().media.path shouldBe after.resolve("un.mp4")
            done.sources.single().path shouldBe after.resolve("un.mp4")
            names.forEach {
                SessionStore.load(files.getValue(it)).media.path shouldBe after.resolve(it)
                after.resolve(it).exists() shouldBe true
            }
            await { s -> s.library.size == 2 && s.library.all { it.sourceExists } }

            // Une retouche après coup s'enregistre sous le nouveau chemin.
            controller.setThreshold(0.3)
            Thread.sleep(1500)
            SessionStore.load(files.getValue("un.mp4")).media.path shouldBe after.resolve("un.mp4")
        } finally {
            controller.shutdown()
            scope.cancel()
        }
    }
})
