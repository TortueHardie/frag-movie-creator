package dev.highlights.pipeline

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.awt.Color
import java.awt.image.BufferedImage
import java.time.Instant
import kotlin.io.path.Path
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.random.Random
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class VideoShelfTest : FunSpec({
    test("nom du morceau : artiste et titre, sans ce que les téléchargements ajoutent") {
        SongName.of("KEYGEN CHURCH - Tenebre Rosso Sangue (ULTRAKILL Soundtrack)(1)") shouldBe SongName("Tenebre Rosso Sangue", "KEYGEN CHURCH")
        SongName.of("Linkin Park - Bleed It Out [Official Music Video]") shouldBe SongName("Bleed It Out", "Linkin Park")
        SongName.of("life kinda sucks") shouldBe SongName("life kinda sucks", null)
        SongName.of("A - B (feat. C)") shouldBe SongName("B (feat. C)", "A")
        SongName.of("(Official Video)") shouldBe SongName("(Official Video)", null)
    }

    test("vidéos du dossier : formats réunis, rapport lu, la plus récente d'abord, rendu en cours ignoré") {
        val dir = tempdir().toPath()
        listOf("valorant_2026-12-01_killmontage.mp4", "valorant_2026-12-01_killmontage_9x16.mp4", "default_2026-11-30_reactions.mp4", "x_2026-11-01_highlights.part.mp4", "lol_2026-10-01_highlights.mp4")
            .forEach { dir.resolve(it).writeText("") }
        dir.resolve("valorant_2026-12-01_killmontage.json").writeText(
            """{"generatedAt":"2099-12-31T15:12:39Z","music":"D:/Musique/A - B.mp3","durationSeconds":67.4,"profile":"valorant","clips":[
              {"source":"D:/a.mp4","kills":["1","2"],"killsInMontage":[0.5,4.0]},{"source":"D:/b.mp4","kills":["1"],"killsInMontage":[9.0],"onDrop":true},{"source":"D:/a.mp4","kills":["1"],"killsInMontage":[0.2]}]}""",
        )
        dir.resolve("default_2026-11-30_reactions.json").writeText("""{"generatedAt":"2099-12-01T09:49:05Z","music":"D:/Musique/C.mp3","clips":[]}""")
        dir.resolve("lol_2026-10-01_highlights.json").writeText("pas du json")
        val videos = VideoShelf.list(dir)
        videos.map { it.kind } shouldBe listOf(MadeKind.KILLS, MadeKind.REACTIONS, MadeKind.HIGHLIGHTS)
        val first = videos.first()
        first.files.map { it.name } shouldBe listOf("valorant_2026-12-01_killmontage.mp4", "valorant_2026-12-01_killmontage_9x16.mp4")
        first.madeAt shouldBe Instant.parse("2099-12-31T15:12:39Z")
        first.song shouldBe SongName("B", "A")
        first.sources shouldBe listOf(Path("D:/a.mp4"), Path("D:/b.mp4"))
        // La drop d'abord, puis le plan aux deux kills ; celui du tout début (fondu d'ouverture) est écarté.
        first.pictureAt shouldBe listOf(8850.milliseconds, 3850.milliseconds)
        videos.last().sources shouldBe emptyList()
        VideoShelf.list(dir.resolve("absent")) shouldBe emptyList()
    }

    test("image d'un moment : juste avant les kills, une scène détaillée plutôt qu'un mur ou un flash") {
        Pictures.instants(listOf(1.seconds, 2.seconds, 3.seconds, 4.seconds)) shouldBe listOf(3850.milliseconds, 2850.milliseconds, 1850.milliseconds)
        Pictures.instants(listOf(ZERO)) shouldBe listOf(ZERO)
        fun image(pixel: (Int, Int) -> Color) = BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB).apply { for (y in 0 until 90) for (x in 0 until 160) setRGB(x, y, pixel(x, y).rgb) }
        val random = Random(1)
        val scene = Pictures.readability(image { _, _ -> Color(random.nextInt(60, 180), random.nextInt(60, 180), random.nextInt(60, 180)) })
        val wall = Pictures.readability(image { _, _ -> Color(120, 118, 110) })
        scene shouldBeGreaterThan wall
        wall shouldBeGreaterThan Pictures.readability(image { _, _ -> Color(252, 252, 250) })
        // Un HUD net autour d'un mur ne sauve pas l'image : seul le centre compte.
        Pictures.readability(image { x, y -> if (y < 12) Color(random.nextInt(0xFFFFFF)) else Color(120, 118, 110) }) shouldBe wall
    }
})
