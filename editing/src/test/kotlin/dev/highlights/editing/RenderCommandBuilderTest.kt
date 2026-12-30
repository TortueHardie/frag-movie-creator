package dev.highlights.editing

import dev.highlights.core.HighlightsException
import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.ClipOrder
import dev.highlights.core.model.CropRegion
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.FrameSize
import dev.highlights.core.model.GradeSettings
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.HudOverlay
import dev.highlights.core.model.OverlayTarget
import dev.highlights.core.model.VerticalSettings
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.TransitionSettings
import dev.highlights.core.model.TransitionType
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.session.Session
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RenderCommandBuilderTest : FunSpec({
    val media = MediaInfo(
        path = Path("D:/captures/League of Legends/game 1.mkv"),
        sizeBytes = 1,
        duration = 30.minutes,
        video = VideoStream(0, "hevc", 2560, 1440, 60.0),
        audio = listOf(AudioStream(1, 0, "aac", 2, 48000, "Game"), AudioStream(2, 1, "aac", 1, 48000, "Mic")),
    )

    fun session(vararg ranges: Pair<TimeRange, Double>, enabled: Set<Int> = ranges.indices.toSet()) = Session(
        createdAt = Instant.EPOCH,
        media = media,
        profileId = "lol",
        timeline = ScoredTimeline(WindowGrid(1.seconds, 1.seconds, 1.seconds), listOf(0.0), emptyMap()),
        highlights = ranges.mapIndexed { i, (r, s) -> Highlight("h$i", media.path, r, r.start, s, enabled = i in enabled) },
    )

    val encoder = EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), hardware = true)
    fun request(plan: EditPlan, format: OutputFormat = OutputFormat.LANDSCAPE) =
        RenderRequest(plan, format, encoder, Path("out/x.part.mp4"), Path("work/filters.txt"), hwaccel = "d3d11va")

    /** Découpes commençant 1 s avant l'extrait (image clé précédente), comme le fait `-c copy`. */
    fun fakeCuts(cuts: List<SourceCut>) =
        cuts.withIndex().associate { (i, cut) -> cut to CutInput(Path("work/cuts/cut_$i.mp4"), 1.seconds) }

    val clipA = TimeRange(60.seconds, 70.seconds) to 0.7
    val clipB = TimeRange(300.seconds, 312.seconds) to 0.9

    test("une entrée avec seek rapide par clip, graphe dans un fichier") {
        val plan = DefaultEditPlanner.plan(session(clipA, clipB), EditSettings(transition = TransitionSettings(TransitionType.CUT)))
        val cmd = RenderCommandBuilder.build(request(plan))
        cmd.command.args.shouldContainInOrder(
            "-hwaccel", "d3d11va", "-ss", "60.000000", "-t", "10.000", "-i", media.path.toString(),
            "-hwaccel", "d3d11va", "-ss", "300.000000", "-t", "12.000", "-i", media.path.toString(),
            "-/filter_complex", Path("work/filters.txt").toString(),
            "-c:v", "h264_amf",
        )
        cmd.filterGraph shouldContain "concat=n=2:v=1:a=1[vcat][acat]"
        cmd.filterGraph shouldContain "[0:a:0][0:a:1]amix=inputs=2"
        cmd.filterGraph shouldContain "loudnorm=I=-14.0"
        cmd.filterGraph shouldNotContain "trim=start"
        cmd.expectedDuration shouldBe 22.seconds
    }

    test("pré-découpes lues à la place de la source, départ recalé") {
        val plan = DefaultEditPlanner.plan(session(clipA, clipB), EditSettings(transition = TransitionSettings(TransitionType.CUT)))
        val inputs = fakeCuts(RenderCommandBuilder.sourceCuts(plan))
        val cmd = RenderCommandBuilder.build(request(plan).copy(cuts = SourceCuts.of(inputs)))
        // -ss recalé sur le début de la découpe, longueurs inchangées.
        cmd.command.args.shouldContainInOrder(
            "-ss", "1.000000", "-t", "10.000", "-i", inputs.values.first().path.toString(),
            "-ss", "1.000000", "-t", "12.000", "-i", inputs.values.last().path.toString(),
        )
        cmd.command.args shouldNotContain media.path.toString()
    }

    test("fondus : offsets xfade cumulés") {
        val c = TimeRange(400.seconds, 408.seconds) to 0.5
        val plan = DefaultEditPlanner.plan(session(clipA, clipB, c), EditSettings(transition = TransitionSettings(TransitionType.FADE, 500.milliseconds)))
        val cmd = RenderCommandBuilder.build(request(plan))
        cmd.filterGraph shouldContain "[v0][v1]xfade=transition=fade:duration=0.500:offset=9.500[vx1]"
        cmd.filterGraph shouldContain "[vx1][v2]xfade=transition=fade:duration=0.500:offset=21.000[vx2]"
        cmd.filterGraph shouldContain "[ax1][a2]acrossfade=d=0.500"
        cmd.expectedDuration shouldBe 29.seconds
    }

    test("pistes audio choisies et ordre par score") {
        val plan = DefaultEditPlanner.plan(session(clipA, clipB), EditSettings(audioStreams = listOf(0), order = ClipOrder.SCORE))
        plan.clips.map { it.highlight.id } shouldBe listOf("h1", "h0")
        val cmd = RenderCommandBuilder.build(request(plan))
        cmd.filterGraph shouldContain "[0:a:0]asetpts"
        cmd.filterGraph shouldNotContain "amix"
    }

    test("ordre manuel : rangs choisis d'abord, moments sans rang ensuite dans l'ordre chronologique") {
        val c = TimeRange(400.seconds, 408.seconds) to 0.5
        val s = session(clipA, clipB, c).let { it.copy(highlights = it.highlights.mapIndexed { i, h -> if (i == 2) h.copy(order = 0) else h }) }
        DefaultEditPlanner.plan(s, EditSettings(order = ClipOrder.MANUAL)).clips.map { it.highlight.id } shouldBe listOf("h2", "h0", "h1")
    }

    test("segments décochés exclus, erreur si plus rien") {
        DefaultEditPlanner.plan(session(clipA, clipB, enabled = setOf(1)), EditSettings()).clips.size shouldBe 1
        shouldThrow<HighlightsException> { DefaultEditPlanner.plan(session(clipA, enabled = emptySet()), EditSettings()) }
    }

    test("9:16 recadré au centre sur une source 1440p") {
        RenderCommandBuilder.cropBox(2560, 1440, 9.0 / 16, null) shouldBe RenderCommandBuilder.CropBox(875, 0, 810, 1440)
        val plan = DefaultEditPlanner.plan(session(clipA), EditSettings())
        RenderCommandBuilder.build(request(plan, OutputFormat.VERTICAL)).filterGraph shouldContain "crop=810:1440:875:0,scale=1080:1920"
    }

    test("format source : ratio de la capture conservé (21:9 → 2580x1080)") {
        val ultrawide = media.copy(video = VideoStream(0, "h264", 3440, 1440, 60.0))
        RenderCommandBuilder.videoChain(0, ultrawide, OutputFormat.SOURCE, EditSettings(), "v0").single() shouldContain "scale=2580:1080"
        RenderCommandBuilder.videoChain(0, media, OutputFormat.SOURCE, EditSettings(), "v0").single() shouldContain "scale=1920:1080"
    }

    test("9:16 crop and replace : zones du HUD découpées puis superposées") {
        val ultrawide = media.copy(video = VideoStream(0, "h264", 3440, 1440, 60.0))
        val settings = EditSettings(
            vertical = VerticalSettings(
                hud = listOf(
                    HudOverlay("minimap", CropRegion(0.0, 0.5, 0.1, 0.5), OverlayTarget(0.0, 0.5, 0.5)),
                    HudOverlay("off", CropRegion(0.0, 0.0, 0.1, 0.1), OverlayTarget(0.0, 0.0, 0.1), enabled = false),
                ),
            ),
        )
        val chain = RenderCommandBuilder.videoChain(2, ultrawide, OutputFormat.VERTICAL, settings, "v2")
        chain.first() shouldContain "split=2[c2base][c2hud0]"
        chain.contains("[c2base]crop=810:1440:1315:0,scale=1080:1920:flags=lanczos,setsar=1[c2l0]") shouldBe true
        // Zone 344x720 à (0, 720), mise à l'échelle sur 540 px de large → 540x1130, placée en (0, 790) bornée à l'image.
        chain.contains("[c2hud0]crop=344:720:0:720,scale=540:1130:flags=lanczos,setsar=1[c2o0]") shouldBe true
        chain.contains("[c2l0][c2o0]overlay=x=0:y=790:shortest=1[c2l1]") shouldBe true
        chain.last() shouldBe "[c2l1]format=yuv420p,settb=AVTB[v2]"
        chain.none { it.contains("hud1") } shouldBe true
    }

    test("format source : une capture plus petite n'est jamais agrandie") {
        val hd720 = session(clipA).let { it.copy(media = it.media.copy(video = VideoStream(0, "h264", 1280, 720, 60.0))) }
        val plan = DefaultEditPlanner.plan(hd720, EditSettings(sourceHeight = 1080))
        plan.settings.sourceHeight shouldBe 720
        RenderCommandBuilder.build(request(plan, OutputFormat.SOURCE)).filterGraph shouldContain "scale=1280:720"
    }

    test("cadence du montage plafonnée à celle de la capture") {
        // Capture 60 img/s : la cadence demandée s'applique.
        DefaultEditPlanner.plan(session(clipA), EditSettings(fps = 60)).settings.fps shouldBe 60

        // Capture 30 img/s (ou 29,97) : inutile de doubler les images à l'export.
        val slow = session(clipA).let { it.copy(media = it.media.copy(video = VideoStream(0, "h264", 1920, 1080, 29.97))) }
        DefaultEditPlanner.plan(slow, EditSettings(fps = 60)).settings.fps shouldBe 30
        RenderCommandBuilder.videoChain(0, slow.media, OutputFormat.SOURCE, EditSettings(fps = 30), "v0").single() shouldContain "fps=30"
    }

    test("son du montage : une piste de mix seule, sinon toutes mélangées") {
        val plan = DefaultEditPlanner.plan(session(clipA), EditSettings())

        // Capture Outplayed : a:0 contient déjà le jeu et la voix, inutile de remixer les deux autres.
        val outplayed = media.copy(
            audio = listOf(
                AudioStream(1, 0, "aac", 2, 48000),
                AudioStream(2, 1, "aac", 2, 48000),
                AudioStream(3, 2, "aac", 2, 48000),
            ),
        )
        val outplayedGraph = RenderCommandBuilder.build(request(plan.copy(clips = plan.clips.map { it.copy(media = outplayed) }))).filterGraph
        outplayedGraph shouldContain "[0:a:0]asetpts"
        outplayedGraph shouldNotContain "amix"

        // Capture OBS à piste unique : rien à mélanger non plus.
        val single = media.copy(audio = listOf(AudioStream(1, 0, "aac", 2, 48000)))
        val singleGraph = RenderCommandBuilder.build(request(plan.copy(clips = plan.clips.map { it.copy(media = single) }))).filterGraph
        singleGraph shouldContain "[0:a:0]asetpts"
        singleGraph shouldNotContain "amix"

        // Capture sans son : le montage garde une piste silencieuse plutôt que d'échouer.
        val mute = media.copy(audio = emptyList())
        RenderCommandBuilder.build(request(plan.copy(clips = plan.clips.map { it.copy(media = mute) }))).filterGraph shouldContain "anullsrc"
    }

    test("zones du HUD mesurées en 21:9 et appliquées à une capture 16:9") {
        val settings = EditSettings(
            vertical = VerticalSettings(
                hud = listOf(HudOverlay("status", CropRegion(0.892, 0.830, 0.103, 0.135), OverlayTarget(0.62, 0.74, 0.36))),
                reference = FrameSize(3440, 1440),
            ),
        )
        val hd = media.copy(video = VideoStream(0, "h264", 1920, 1080, 60.0))
        val chain = RenderCommandBuilder.videoChain(0, hd, OutputFormat.VERTICAL, settings, "v0")
        val crop = Regex("""\[c0hud0\]crop=(\d+):(\d+):(\d+):(\d+)""").find(chain.joinToString("\n"))!!.groupValues.map { it.toIntOrNull() ?: 0 }

        // Même taille et même distance au bord droit qu'en 21:9 (à l'échelle de la hauteur), pas la même part de la largeur.
        val referenceWidthPx = 0.103 * 3440 * (1080.0 / 1440)
        val referenceRightPx = (1 - 0.892 - 0.103) * 3440 * (1080.0 / 1440)
        crop[1].toDouble() shouldBe (referenceWidthPx plusOrMinus 3.0)
        (1920 - crop[3] - crop[1]).toDouble() shouldBe (referenceRightPx plusOrMinus 3.0)
        crop[2].toDouble() shouldBe (0.135 * 1080 plusOrMinus 2.0)
    }

    test("sans résolution de référence, les zones restent des proportions de l'image") {
        val settings = EditSettings(vertical = VerticalSettings(hud = listOf(HudOverlay("m", CropRegion(0.0, 0.5, 0.1, 0.5), OverlayTarget(0.0, 0.5, 0.5)))))
        val hd = media.copy(video = VideoStream(0, "h264", 1920, 1080, 60.0))
        RenderCommandBuilder.videoChain(0, hd, OutputFormat.VERTICAL, settings, "v0")
            .any { it.contains("[c0hud0]crop=192:540:0:540") } shouldBe true
    }

    test("étalonnage : rien par défaut, sinon table, retouche et vignettage dans cet ordre") {
        RenderCommandBuilder.grade(GradeSettings()) shouldBe ""

        // Chemin Windows : les deux-points sont protégés comme pour une police.
        RenderCommandBuilder.grade(
            GradeSettings(lut = "C:/config/luts/valorant.cube", saturation = 1.1, contrast = 1.05, vignette = 0.5),
        ) shouldBe """lut3d=file='C\:/config/luts/valorant.cube',eq=saturation=1.100:contrast=1.050,vignette=a=0.393,"""

        // Une seule retouche : les filtres neutres sont omis.
        RenderCommandBuilder.grade(GradeSettings(vignette = 0.2)) shouldBe "vignette=a=0.157,"

        // Vibrance avant eq : elle juge ce qui est terne sur les couleurs d'origine ; noirs francs par la luminosité.
        RenderCommandBuilder.grade(GradeSettings(vibrance = 0.5, saturation = 1.2, contrast = 1.12, brightness = -0.02)) shouldBe
            "vibrance=intensity=0.500,eq=saturation=1.200:contrast=1.120:brightness=-0.020,"
        RenderCommandBuilder.grade(GradeSettings(gamma = 1.25)) shouldBe "eq=saturation=1.000:contrast=1.000:gamma=1.250,"
    }

    test("étalonnage appliqué à l'image finale, après recadrage et HUD") {
        val graded = EditSettings(grade = GradeSettings(saturation = 1.2))
        val chain = RenderCommandBuilder.videoChain(0, media, OutputFormat.SOURCE, graded, "v0")
        chain.single() shouldContain "setsar=1,eq=saturation=1.200:contrast=1.000,format=yuv420p"
    }

    test("plusieurs captures : les parties dans l'ordre où elles ont été jouées, pas dans celui des fichiers") {
        fun capture(name: String, recorded: String, width: Int) = media.copy(
            path = Path("D:/captures/$name.mp4"),
            creationTime = Instant.parse(recorded),
            video = VideoStream(0, "h264", width, 1080, 60.0),
        )
        fun session(m: MediaInfo, vararg starts: Int) = Session(
            createdAt = Instant.EPOCH,
            media = m,
            profileId = "lol",
            timeline = ScoredTimeline(WindowGrid(1.seconds, 1.seconds, 1.seconds), listOf(0.0), emptyMap()),
            highlights = starts.mapIndexed { i, s -> Highlight("h00${i + 1}", m.path, TimeRange(s.seconds, (s + 10).seconds), s.seconds, 0.5) },
        )
        // « z » a été jouée en premier malgré son nom, en ultrawide.
        val late = session(capture("a", "2026-09-20T22:00:00Z", 1920), 300, 30)
        val early = session(capture("z", "2026-09-20T20:00:00Z", 2560), 600)

        val plan = DefaultEditPlanner.plan(listOf(late, early), EditSettings(transition = TransitionSettings(TransitionType.CUT)))
        plan.clips.map { it.media.path.fileName.toString() to it.range.start.inWholeSeconds } shouldBe
            listOf("z.mp4" to 600L, "a.mp4" to 30L, "a.mp4" to 300L)

        // Taille commune, celle du premier clip : la capture 16:9 y est ramenée avec des bandes noires.
        val graph = RenderCommandBuilder.build(request(plan, OutputFormat.SOURCE)).filterGraph
        graph shouldContain "[g1]scale=2560:1080:force_original_aspect_ratio=decrease:flags=lanczos,pad=2560:1080:(ow-iw)/2:(oh-ih)/2,setsar=1[v1]"
        graph shouldNotContain "[g0]"
    }

    test("plusieurs captures : cadence et hauteur plafonnées par la plus grande des sources") {
        val small = media.copy(path = Path("D:/captures/720.mp4"), video = VideoStream(0, "h264", 1280, 720, 30.0))
        val big = media.copy(path = Path("D:/captures/1080.mp4"), video = VideoStream(0, "h264", 1920, 1080, 60.0))
        fun session(m: MediaInfo) = Session(
            createdAt = Instant.EPOCH,
            media = m,
            profileId = "lol",
            timeline = ScoredTimeline(WindowGrid(1.seconds, 1.seconds, 1.seconds), listOf(0.0), emptyMap()),
            highlights = listOf(Highlight("h001", m.path, TimeRange(10.seconds, 20.seconds), 15.seconds, 0.5)),
        )
        val settings = DefaultEditPlanner.plan(listOf(session(small), session(big)), EditSettings(fps = 60, sourceHeight = 1440)).settings
        settings.fps shouldBe 60
        settings.sourceHeight shouldBe 1080
    }

    test("9:16 recadré sur une zone, borné à l'image") {
        // Zone étroite collée au bord droit : la boîte est limitée à la largeur de la zone puis recalée dans l'image.
        val box = RenderCommandBuilder.cropBox(1920, 1080, 9.0 / 16, CropRegion(0.9, 0.0, 0.1, 1.0))
        box.w shouldBe 192
        (box.x + box.w <= 1920) shouldBe true
        box.h % 2 shouldBe 0
    }
})
