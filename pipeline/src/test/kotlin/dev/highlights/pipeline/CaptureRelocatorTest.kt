package dev.highlights.pipeline

import dev.highlights.core.InputException
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.session.Session
import dev.highlights.core.session.SessionStore
import dev.highlights.montage.InspectionCache
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.moveTo
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CaptureRelocatorTest : FunSpec({
    /** Un dossier de captures analysées ; ce que ffprobe dirait d'un fichier est rangé par contenu. */
    class Bench(val root: Path) {
        val old = root.resolve("Videos").createDirectories()
        val new = root.resolve("Archive").createDirectories()
        val library = AnalysisLibrary(root.resolve("sessions/library.json"))
        val probed = mutableListOf<Path>()
        private val facts = mutableMapOf<String, Pair<Duration, Int>>()

        fun describe(content: String, duration: Duration = 20.minutes, height: Int = 1080) = content.also { facts[it] = duration to height }

        fun media(file: Path): MediaInfo {
            val (duration, height) = facts.getValue(file.readText())
            return MediaInfo(path = file, sizeBytes = file.fileSize(), duration = duration, video = VideoStream(0, "h264", height * 16 / 9, height, 60.0))
        }

        val relocator = CaptureRelocator(library, InspectionCache(root.resolve("cache"))) { probed.add(it); media(it) }

        fun analyzed(name: String, content: String = describe("capture $name"), profile: String = "valorant", session: String = Path.of(name).nameWithoutExtension): Path {
            val file = old.resolve(name).also { it.writeText(content) }
            val media = media(file)
            val saved = root.resolve("sessions/$session.session.json")
            val range = TimeRange(10.seconds, 20.seconds)
            SessionStore.save(
                Session(
                    createdAt = Instant.EPOCH, media = media, profileId = profile,
                    timeline = ScoredTimeline(WindowGrid(1.seconds, 1.seconds, media.duration), List(WindowGrid(1.seconds, 1.seconds, media.duration).count) { 0.0 }, emptyMap()),
                    highlights = listOf(Highlight("h001", file, range, 15.seconds, 0.9, enabled = false)),
                ),
                saved,
            )
            val (size, modified) = AnalysisLibrary.stamp(file)!!
            library.record(LibraryEntry(file, size, modified, profile, "empreinte", saved, Instant.now(), media.duration))
            return saved
        }

        fun move(name: String, to: Path = new.resolve(name)): Path = old.resolve(name).moveTo(to)
    }

    fun bench() = Bench(tempdir().toPath())

    test("capture déplacée : la session et la mémoire suivent, l'analyse et les retouches restent") {
        val b = bench()
        val session = b.analyzed("partie.mp4")
        val before = SessionStore.load(session)
        val moved = b.move("partie.mp4")
        // Une copie vers un autre disque change souvent la date du fichier.
        Files.setLastModifiedTime(moved, FileTime.from(Instant.parse("2026-01-01T00:00:00Z")))

        val result = b.relocator.relocate(listOf(session), moved)

        result.videos shouldBe 1
        val after = SessionStore.load(session)
        after.media shouldBe before.media.copy(path = moved)
        after.highlights.single().source shouldBe moved
        after.highlights.single().enabled shouldBe false
        after.timeline shouldBe before.timeline
        // Rechoisir la vidéo à sa nouvelle place reprend l'analyse.
        b.library.find(moved, "valorant", "empreinte").shouldNotBeNull().sessionFile shouldBe session
        b.library.contains(moved) shouldBe true
        moved.readText() shouldBe "capture partie.mp4"
    }

    test("capture renommée : reconnue à son contenu, pour tous ses profils") {
        val b = bench()
        val valorant = b.analyzed("partie.mp4")
        val default = b.analyzed("partie.mp4", profile = "default", session = "partie-default")
        val renamed = b.move("partie.mp4", b.new.resolve("Ace sur Ascent.mp4"))

        val result = b.relocator.relocate(listOf(valorant), renamed)

        result.moved.map { it.sessionFile } shouldContainExactlyInAnyOrder listOf(valorant, default)
        // Deux analyses, une seule vidéo.
        result.videos shouldBe 1
        SessionStore.load(default).media.path shouldBe renamed
    }

    test("autre vidéo : refusée, rien ne change") {
        val b = bench()
        val session = b.analyzed("partie.mp4")
        b.move("partie.mp4", b.root.resolve("ailleurs.mp4"))
        val index = b.library.file.readText()
        val stored = session.readText()
        // Même nom, mais pas le même poids, pas la même durée ou pas la même image.
        val sameSize = "capture partie.mp4".reversed()
        listOf(
            b.describe("une tout autre partie"),
            b.describe(sameSize, duration = 21.minutes),
            b.describe("$sameSize ".trim().uppercase(), height = 720),
        ).forEach { content ->
            val wrong = b.new.resolve("partie.mp4").also { it.writeText(content) }
            val refused = shouldThrow<InputException> { b.relocator.relocate(listOf(session), wrong) }
            refused.message!! shouldContain "partie.mp4"
            session.readText() shouldBe stored
            b.library.file.readText() shouldBe index
        }
    }

    test("les autres captures perdues du même dossier sont rattachées, pas les autres vidéos") {
        val b = bench()
        val first = b.analyzed("a.mp4")
        val second = b.analyzed("b.mp4")
        val replaced = b.analyzed("c.mp4")
        val longer = b.analyzed("d.mp4")
        val gone = b.analyzed("e.mp4")
        val present = b.analyzed("f.mp4")
        listOf("a.mp4", "b.mp4").forEach { b.move(it) }
        listOf("c.mp4", "d.mp4", "e.mp4").forEach { b.move(it, b.root.resolve("$it.ailleurs")) }
        // Même nom, autre taille ; même nom et même taille, autre durée.
        b.new.resolve("c.mp4").writeText(b.describe("une autre partie enregistrée sous ce nom"))
        b.new.resolve("d.mp4").writeText(b.describe("CAPTURE d.mp4", duration = 5.minutes))
        // Une copie de f est là aussi, mais f n'a pas bougé.
        b.new.resolve("f.mp4").writeText("capture f.mp4")

        val result = b.relocator.relocate(listOf(first), b.new.resolve("a.mp4"))

        result.moved.map { it.sessionFile } shouldContainExactlyInAnyOrder listOf(first, second)
        result.videos shouldBe 2
        SessionStore.load(second).media.path shouldBe b.new.resolve("b.mp4")
        listOf(replaced, longer, gone, present).forEach { SessionStore.load(it).media.path.parent shouldBe b.old }
        // La taille suffit à écarter c : ffprobe n'est lancé que sur a, b et d.
        b.probed.map { it.name } shouldContainExactlyInAnyOrder listOf("a.mp4", "b.mp4", "d.mp4")
    }

    test("plusieurs captures perdues : le fichier choisi peut être n'importe laquelle") {
        val b = bench()
        val first = b.analyzed("a.mp4")
        val second = b.analyzed("b.mp4")
        b.move("a.mp4", b.root.resolve("a-ailleurs.mp4"))
        val found = b.move("b.mp4")
        val result = b.relocator.relocate(listOf(first, second), found)
        result.moved.single().sessionFile shouldBe second
        SessionStore.load(first).media.path.exists() shouldBe false
    }

    test("deux captures perdues semblables et un fichier renommé : refusé plutôt que deviné") {
        val b = bench()
        val sessions = listOf(b.analyzed("a.mp4"), b.analyzed("b.mp4"))
        b.move("a.mp4", b.root.resolve("a-ailleurs.mp4"))
        val renamed = b.move("b.mp4", b.new.resolve("sans nom.mp4"))
        shouldThrow<InputException> { b.relocator.relocate(sessions, renamed) }
        sessions.forEach { SessionStore.load(it).media.path.parent shouldBe b.old }
    }

    test("session écrasée par une capture du même nom : elle garde la sienne") {
        val b = bench()
        val lost = b.analyzed("a.mp4")
        b.analyzed("b.mp4", session = "commune")
        // Une autre capture a réécrit la session de b : l'entrée de b ne la décrit plus.
        val shared = b.root.resolve("sessions/commune.session.json")
        val other = b.root.resolve("tournoi/b.mp4")
        SessionStore.save(SessionStore.load(shared).movedTo(other), shared)
        listOf("a.mp4", "b.mp4").forEach { b.move(it) }
        b.relocator.relocate(listOf(lost), b.new.resolve("a.mp4")).videos shouldBe 1
        SessionStore.load(shared).media.path shouldBe other
    }

    test("capture revenue à sa place : rien à rattacher") {
        val b = bench()
        val session = b.analyzed("a.mp4")
        b.relocator.relocate(listOf(session), b.old.resolve("a.mp4")).moved.shouldBeEmpty()
    }

    test("dates d'enregistrement différentes : pas la même capture, même taille et même durée") {
        val media = MediaInfo(Path.of("a.mp4"), 1000, 30.seconds, creationTime = Instant.EPOCH)
        CaptureRelocator.same(media, media.copy(path = Path.of("b.mp4"))) shouldBe true
        CaptureRelocator.same(media, media.copy(creationTime = null)) shouldBe true
        CaptureRelocator.same(media, media.copy(creationTime = Instant.EPOCH.plusSeconds(90))) shouldBe false
    }
})
