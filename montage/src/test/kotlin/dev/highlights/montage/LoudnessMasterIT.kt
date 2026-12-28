package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.export.LoudnessMaster
import dev.highlights.testing.TestMedia
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes

/** Volume final du montage : mesuré puis corrigé, il tombe sur la cible, crêtes comprises. */
class LoudnessMasterIT : FunSpec({
    fun render(name: String, audio: String, tolerance: Double = 0.5) =
        test("$name : volume sur la cible, crêtes sous -1,5 dBTP").config(enabledIf = { TestMedia.available }, timeout = 2.minutes) {
            val root = tempdir().toPath()
            val ffmpeg = TestMedia.requireFfmpeg()
            val input = root.resolve("rendu.part.mp4")
            ffmpeg.run(
                FfmpegCommand(
                    listOf("-y", "-f", "lavfi", "-i", "testsrc2=s=160x90:r=30:d=20", "-f", "lavfi", "-i", audio, "-shortest", "-c:v", "libx264", "-preset", "ultrafast") +
                        LoudnessMaster.INTERMEDIATE_AUDIO + input.toString(),
                    "rendu de test",
                ),
            )
            val output = root.resolve("fini.mp4")
            LoudnessMaster.apply(ffmpeg, input, output, target = -14.0, bitrate = "192k")
            val result = LoudnessMaster.measure(ffmpeg, output)
            result.lufs shouldBe (-14.0 plusOrMinus tolerance)
            result.peakDb shouldBeLessThan -1.5
            val info = ffmpeg.probe(output)
            info.audio.single().codec shouldBe "aac"
            (info.duration - ffmpeg.probe(input).duration).absoluteValue.inWholeMilliseconds.toDouble() shouldBeLessThan 60.0
        }

    render("musique trop forte", "anoisesrc=d=20:c=pink:a=0.9:r=48000")
    render("musique faible", "anoisesrc=d=20:c=pink:a=0.05:r=48000")
    // Coups brefs et forts sur un fond faible : la cible ne se rejoint pas sans écraser les coups, on s'en approche.
    render("tirs sur un fond calme", "aevalsrc='0.05*sin(2*PI*220*t)+0.95*sin(2*PI*900*t)*lt(mod(t\\,1)\\,0.05)':d=20:s=48000", tolerance = 1.5)
})
