package dev.highlights.montage

import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.testing.TestMedia
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MontageCheckIT : FunSpec({
    test("comparaison : luminosité, contraste, zoom et décalage ne comptent pas ; une autre image, si") {
        val side = PictureMatch.SIDE
        fun scene(seed: Int): (Double, Double) -> Double {
            val r = Random(seed)
            val spots = List(40) { Triple(r.nextDouble(side.toDouble()), r.nextDouble(side.toDouble()), r.nextDouble(-60.0, 60.0)) }
            return { x, y -> 120 + spots.sumOf { (a, b, v) -> v * kotlin.math.exp(-((x - a) * (x - a) + (y - b) * (y - b)) / 120) } }
        }
        fun image(f: (Double, Double) -> Double) = ByteArray(side * side) { f((it % side).toDouble(), (it / side).toDouble()).coerceIn(0.0, 255.0).toInt().toByte() }
        val c = side / 2.0
        val right = scene(1)
        val sources = listOf(2, 1, 3).map { PictureMatch.prepare(image(scene(it))) }
        val graded = image { x, y -> 30 + 0.7 * right(c + (x - c) / 1.12 + 2, c + (y - c) / 1.12) }
        val match = PictureMatch.best(graded, sources, 0.0)!!
        match.index shouldBe 1
        match.similarity shouldBeGreaterThan MontageCheck.SAME
        PictureMatch.best(graded, listOf(sources[0], sources[2]), 0.0)!!.similarity shouldBeLessThan 0.7
    }

    test("plan immobile : l'image la plus proche de l'instant attendu, pas la première venue") {
        val r = Random(4)
        val image = ByteArray(PictureMatch.SIDE * PictureMatch.SIDE) { r.nextInt(256).toByte() }
        PictureMatch.best(image, List(9) { PictureMatch.prepare(image) }, 6.2)!!.index shouldBe 6
    }

    test("première image du montage à l'instant prévu ou après lui") {
        MontageCheck.frameAt(Duration.ZERO, 60) shouldBe 0
        MontageCheck.frameAt(500.milliseconds, 60) shouldBe 30
        MontageCheck.frameAt(501.milliseconds, 60) shouldBe 31
    }

    test("vidéo relue : kill à l'heure, kill en retard, kill caché par un autre plan").config(enabledIf = { TestMedia.available }, timeout = 90.seconds) {
        val ffmpeg = TestMedia.requireFfmpeg()
        val dir = Files.createTempDirectory("controle-montage")
        suspend fun render(name: String, graph: String, vararg inputs: Path): Path = dir.resolve(name).also { out ->
            ffmpeg.run(
                FfmpegCommand(
                    inputs.flatMap { listOf("-i", it.toString()) } +
                        listOf("-filter_complex", graph, "-map", "[v]", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "12", "-pix_fmt", "yuv420p", "-y", out.toString()),
                    "vidéo de test",
                ),
            )
        }
        // Deux captures dont chaque image diffère nettement des autres : fractale qui avance, et sa version retournée.
        val a = render("a.mp4", "mandelbrot=s=640x360:r=60:start_scale=1.2:end_scale=0.05:end_pts=240,trim=duration=4,format=yuv420p[v]")
        val b = render("b.mp4", "life=s=320x180:r=60:mold=10:ratio=0.3:seed=7,scale=640:360,gblur=4,trim=duration=4,format=yuv420p[v]")
        // Montage : une seconde de a (1 s à 2 s), une de b (0 s à 1 s), une de a (2 s à 3 s), éclaircies.
        val video = render(
            "montage.mp4",
            "[0:v]split[x][y];[x]trim=1:2,setpts=PTS-STARTPTS[p];[1:v]trim=0:1,setpts=PTS-STARTPTS[q];[y]trim=2:3,setpts=PTS-STARTPTS[r];[p][q][r]concat=n=3,eq=gamma=1.2[v]", a, b,
        )
        val kills = listOf(
            ExpectedKill(0, a, 1.5.seconds, 0.5.seconds),
            // Le plan dit 2,5 s ; la capture le montre à 2,7 : le kill arrive 0,2 s trop tard.
            ExpectedKill(2, a, 2.7.seconds, 2.5.seconds),
            ExpectedKill(1, a, 1.5.seconds, 1.5.seconds),
        )
        val (onTime, late, hidden) = MontageCheck(ffmpeg).check(video, 60, kills)
        withClue(onTime) {
            onTime.hidden shouldBe false
            onTime.off(35.milliseconds) shouldBe false
            (onTime.approach && onTime.aftermath) shouldBe true
        }
        withClue(late) {
            late.hidden shouldBe false
            ((late.offset!! - 200.milliseconds).absoluteValue <= 35.milliseconds) shouldBe true
        }
        withClue(hidden) { hidden.hidden shouldBe true }
        val picture = dir.resolve("kill.jpg")
        MontageCheck(ffmpeg).picture(video, 60, kills[1], picture)
        (Files.size(picture) > 0) shouldBe true
    }
})
