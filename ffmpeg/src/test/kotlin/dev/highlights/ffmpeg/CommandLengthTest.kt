package dev.highlights.ffmpeg

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText

class CommandLengthTest : FunSpec({
    test("commande courte : lancée telle quelle") {
        val args = listOf("-i", "a.mp4", "sortie.mp4")
        CommandLength.fit("ffmpeg", args) shouldBe CommandLength.Launch(null, args)
    }

    test("300 extraits : noms courts depuis leur dossier, les autres fichiers gardent leur chemin entier") {
        val root = createTempDirectory("commande")
        val cuts = root.resolve("un-dossier-au-nom-assez-long-pour-peser-dans-la-commande-comme-un-vrai-dossier-temporaire").createDirectories()
        val inputs = List(300) { i -> cuts.resolve("cut_$i.mp4").also { it.writeText("") } }
        val music = root.resolve("musique.mp3").also { it.writeText("") }
        val args = inputs.flatMap { listOf("-ss", "0.5", "-i", it.toString()) } + listOf("-i", music.toString(), "-map", "[vout]", "-progress", "pipe:1", "-y", "sortie/montage.mp4")
        val launch = CommandLength.fit("ffmpeg", args)
        launch.directory shouldBe cuts
        launch.args.take(4) shouldBe listOf("-ss", "0.5", "-i", "cut_0.mp4")
        launch.args.contains(music.toString()) shouldBe true
        launch.args.takeLast(6) shouldBe listOf("-map", "[vout]", "-progress", "pipe:1", "-y", kotlin.io.path.Path("sortie/montage.mp4").toAbsolutePath().toString())
        (launch.args.sumOf { it.length + 3 } < CommandLength.LIMIT) shouldBe true
        root.toFile().deleteRecursively()
    }
})
