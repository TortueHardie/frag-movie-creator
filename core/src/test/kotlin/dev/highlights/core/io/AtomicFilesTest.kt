package dev.highlights.core.io

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

class AtomicFilesTest : FunSpec({
    test("un fichier réécrit sans cesse ne disparaît jamais pour celui qui le lit") {
        val dir = Files.createTempDirectory("atomic")
        val file = dir.resolve("library.json").apply { writeText("0") }
        val done = AtomicBoolean(false)
        val missing = AtomicInteger(0)
        val reads = AtomicInteger(0)
        val refused = AtomicInteger(0)
        val reader = thread {
            while (!done.get()) {
                reads.incrementAndGet()
                if (!file.isRegularFile()) refused.incrementAndGet()
                if (!AtomicFiles.exists(file)) missing.incrementAndGet()
            }
        }
        repeat(2000) { i ->
            val tmp = dir.resolve("library.json.tmp")
            tmp.writeText("$i")
            AtomicFiles.replace(tmp, file)
        }
        done.set(true)
        reader.join()
        missing.get() shouldBe 0
        // Lecture simple : un refus isolé de Windows est possible. Effacer puis renommer, l'ancienne façon, en fait
        // échouer trois sur dix (mesuré) : c'est ce retour en arrière que la borne arrête.
        withClue("${refused.get()} refus sur ${reads.get()} lectures") { (refused.get() * 100 <= reads.get()) shouldBe true }
        file.readText() shouldBe "1999"
    }

    test("un fichier absent ou un dossier n'existe pas comme fichier") {
        val dir = Files.createTempDirectory("atomic")
        AtomicFiles.exists(dir.resolve("absent.json")) shouldBe false
        AtomicFiles.exists(dir) shouldBe false
        AtomicFiles.exists(dir.resolve("la.json").apply { writeText("0") }) shouldBe true
    }
})
