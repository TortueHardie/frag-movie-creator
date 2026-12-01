package dev.highlights.pipeline

import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.ReactionMontage
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.TimelineEvent
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.session.Session
import dev.highlights.montage.MicLevels
import dev.highlights.montage.Reaction
import dev.highlights.montage.ReactionKind
import dev.highlights.montage.SessionReactions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ReactionVideoTest : FunSpec({
    val media = MediaInfo(Path("partie.mp4"), 1, 20.minutes, video = VideoStream(0, "h264", 1920, 1080, 60.0))

    fun session(events: List<TimelineEvent> = emptyList(), excluded: List<TimeRange> = emptyList()): Session {
        val grid = WindowGrid(1.seconds, 1.seconds, media.duration)
        return Session(
            createdAt = Instant.EPOCH, media = media, profileId = "valorant",
            timeline = ScoredTimeline(grid, List(grid.count) { 0.1 }, emptyMap(), events = events, excluded = excluded),
            highlights = emptyList(),
        )
    }

    fun reaction(at: Int, strength: Double, cause: String? = null) =
        Reaction(TimeRange(at.seconds, (at + 1).seconds), at.seconds + 300.milliseconds, 12.0, ReactionKind.VOICE, cause, strength)

    test("réglages : style story, aucun effet à l'écran, toutes les répliques sous-titrées, musique seulement si choisie") {
        val s = ReactionVideo.settings(EditSettings(), ReactionCut.BEST_OF, null)
        s.style shouldBe EditStyle.STORY
        val story = s.story
        story.coldOpen.enabled shouldBe false
        story.punchIn.enabled shouldBe false
        story.shake.enabled shouldBe false
        story.transition.flash shouldBe false
        story.sfx.enabled shouldBe false
        story.labels.enabled shouldBe false
        story.slowMo.enabled shouldBe false
        story.jumpCuts.enabled shouldBe true
        story.jumpCuts.alternateZoom shouldBe 1.0
        story.captions.enabled shouldBe true
        story.captions.pick.all shouldBe true
        story.music.file shouldBe null
        ReactionVideo.settings(EditSettings(), ReactionCut.FULL, Path("fond.mp3")).story.music.file shouldBe Path("fond.mp3").toAbsolutePath().toString()
    }

    test("best-of : un moment par réaction gardée, de la mise en place à la fin de la réaction") {
        val r = ReactionMontage()
        val found = listOf(SessionReactions(session(), listOf(reaction(100, 2.0, "kill"), reaction(400, 1.0), reaction(700, 0.5))))
        val all = ReactionVideo.bestOf(found, null, r).single().highlights
        all.size shouldBe 3
        all[0].range shouldBe TimeRange(100.seconds - r.preRoll, 101.seconds + r.postRoll)
        all[0].score shouldBe 1.0
        all[0].events shouldBe mapOf("kill" to 1)
        val picked = ReactionVideo.bestOf(found, MomentPick(mapOf(media.path.toAbsolutePath().normalize() to listOf(400.4.seconds))), r).single().highlights
        picked.map { it.peak } shouldBe listOf(400.3.seconds)
    }

    test("best-of trop long : les réactions les moins fortes sortent jusqu'à ce qu'il tienne") {
        val found = listOf(SessionReactions(session(), (1..10).map { reaction(it * 60, it.toDouble()) }))
        val settings = ReactionVideo.settings(EditSettings(), ReactionCut.BEST_OF, null)
        val fitted = ReactionVideo.fit(ReactionVideo.bestOf(found, null, ReactionMontage()), settings, 30.seconds)
        val kept = fitted.flatMap { it.highlights }
        (kept.size in 1..9) shouldBe true
        // Les plus fortes restent : les scores gardés sont les k plus hauts.
        kept.map { it.score }.sorted() shouldBe (1..10).map { it / 10.0 }.takeLast(kept.size)
    }

    test("partie entière : du premier au dernier événement, sans les passages hors jeu, tirs ignorés par les coupes") {
        val events = listOf(
            TimelineEvent(150.seconds, "round-start", 1.0, "score"), TimelineEvent(200.seconds, "kill", 1.0, "feed"),
            TimelineEvent(300.seconds, "shot", 1.0, "sons"), TimelineEvent(900.seconds, "death", 1.0, "feed"),
        )
        val full = ReactionVideo.full(session(events, excluded = listOf(TimeRange(500.seconds, 600.seconds))), setOf("kill", "death"))
        full.highlights.map { it.range } shouldBe listOf(TimeRange(140.seconds, 500.seconds), TimeRange(600.seconds, 910.seconds))
        full.timeline.events.map { it.kind } shouldBe listOf("kill", "death")
    }

    test("éclat de voix annoté en parole, pas en cri : ses sous-titres ne sortent pas tous en rouge") {
        val shout = Reaction(TimeRange(50.seconds, 52.seconds), 51.seconds, 15.0, ReactionKind.SHOUT, null, 1.0)
        val marked = ReactionVideo.annotate(session(), listOf(reaction(10, 1.0), shout), ReactionMontage())
        marked.timeline.segments.map { it.kind } shouldBe listOf("speech", "shout")
        marked.timeline.events.map { it.kind } shouldBe listOf("reaction", "reaction")
    }

    test("musique 12 LU sous la voix, 8 dB plus bas quand le joueur parle, quel que soit le morceau") {
        val (base, under) = ReactionVideo.musicVolumes(-3.9, -22.3)
        (20 * kotlin.math.log10(base) + -3.9) shouldBe (-34.3 plusOrMinus 0.01)
        (20 * kotlin.math.log10(under / base)) shouldBe (-8.0 plusOrMinus 0.01)
        ReactionVideo.musicVolumes(-14.0, -22.3).first shouldBe (Math.pow(10.0, -20.3 / 20) plusOrMinus 1e-9)
    }

    test("phrase de la miniature : capitales, cinq mots au plus") {
        ReactionVideo.shortLine("j'arrive.") shouldBe "J'ARRIVE"
        ReactionVideo.shortLine("on peut faire un A ou B à prix") shouldBe "ON PEUT FAIRE UN A…"
    }

    test("voix du joueur au micro : passages près de sa voix habituelle, petits creux comblés") {
        val db = DoubleArray(100) { -70.0 }
        for (i in 10 until 20) db[i] = -30.0
        for (i in 23 until 30) db[i] = -32.0
        for (i in 60 until 62) db[i] = -30.0
        val voice = MicLevels(100.milliseconds, db).voice(-50.0)
        voice shouldBe listOf(TimeRange(1.seconds, 3.seconds))
    }
})
