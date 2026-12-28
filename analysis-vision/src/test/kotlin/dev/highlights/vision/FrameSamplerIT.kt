package dev.highlights.vision

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.video.FrameSampler
import dev.highlights.core.video.FrameSpec
import dev.highlights.core.video.FrameZone
import dev.highlights.testing.TestMedia
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Passe lue par la carte graphique, en plusieurs parties : les mêmes images, aux mêmes instants, que le décodage
 * logiciel d'un trait. Sans carte graphique, le repli donne la même chose : le test tient partout.
 */
class FrameSamplerIT : FunSpec({
    val dir = tempdir().toPath()
    // Une zone en couleur sans mise à l'échelle : là où la conversion de la carte ternissait les traits d'un pixel.
    val zones = listOf(
        FrameZone(100, 40, 160, 60, 160, 60, color = "if(gt(r(X,Y)-b(X,Y),20),r(X,Y),g(X,Y))"),
        FrameZone(300, 100, 200, 100, 100, 50),
    )

    suspend fun video(name: String, filter: String): MediaInfo {
        val file = dir.resolve(name)
        TestMedia.requireFfmpeg().run(
            FfmpegCommand(
                listOf(
                    "-y", "-f", "lavfi", "-i", "testsrc2=s=854x480:r=60:d=150", "-vf", filter, "-fps_mode", "vfr",
                    "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", file.toString(),
                ),
                "vidéo de test",
            ),
        )
        return TestMedia.requireFfmpeg().probe(file)
    }

    suspend fun read(media: MediaInfo, fps: Double, hwaccel: String?): List<Pair<Duration, Int>> {
        val sampler = FrameSampler(TestMedia.requireFfmpeg(), media)
        val hashes = mutableListOf<Int>()
        val sub = sampler.subscribe(FrameSpec.fps(fps, hwaccel), zones, "test", ProgressReporter.NONE, { hashes.clear() }) { i, frames ->
            i shouldBe hashes.size
            hashes += frames.fold(1) { h, f -> 31 * h + f.pixels.contentHashCode() }
        }
        return sub.await().zip(hashes).also { it shouldHaveSize hashes.size }
    }

    test("mêmes images que le décodage logiciel, à 5 et à 2 images par seconde").config(enabledIf = { TestMedia.available }, timeout = 4.minutes) {
        val media = video("pleine.mp4", "null")
        read(media, 5.0, null).let { it shouldHaveSize 750; it shouldBe read(media, 5.0, "none") }
        read(media, 2.0, null) shouldBe read(media, 2.0, "none")
    }

    test("capture figée au passage d'une partie à l'autre : relue d'un trait, rien ne manque").config(enabledIf = { TestMedia.available }, timeout = 4.minutes) {
        val media = video("figee.mp4", "select='not(between(t,55,66))'")
        read(media, 5.0, null) shouldBe read(media, 5.0, "none")
    }
})
