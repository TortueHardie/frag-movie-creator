package dev.highlights.editing.story

import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.CardBackground
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.Highlight
import dev.highlights.core.model.IntroOutroSettings
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.VideoStream
import dev.highlights.editing.PlannedClip
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class StoryRenderBuilderTest : FunSpec({
    test("musique sous 400 prises de parole : maximum en arbre équilibré, peu profond (FFmpeg refuse une chaîne d'une centaine)") {
        StoryRenderBuilder.maxOfAll(listOf("a")) shouldBe "a"
        StoryRenderBuilder.maxOfAll(listOf("a", "b", "c")) shouldBe "max(max(a\\,b)\\,c)"
        val voice = (0 until 400).map { TimeRange((it * 3).seconds, (it * 3 + 1).seconds) }
        val expr = StoryRenderBuilder.musicVolume(0.25, 0.1, voice, emptyList(), 1.seconds)
        // Profondeur = « max( » d'affilée en tête du maximum : 9 en arbre, 399 en chaîne.
        val deepest = Regex("""\*\(((?:max\()+)""").find(expr)!!.groupValues[1].length / "max(".length
        deepest shouldBe 9
    }

    val media = MediaInfo(
        path = Path("D:/captures/partie.mp4"),
        sizeBytes = 1,
        duration = 10.minutes,
        video = VideoStream(0, "h264", 1920, 1080, 60.0),
        audio = listOf(AudioStream(1, 0, "aac", 2, 48000, "Game")),
    )
    val h1 = Highlight("h1", media.path, TimeRange(10.seconds, 24.seconds), 12.seconds, 0.6)
    val h2 = Highlight("h2", media.path, TimeRange(60.seconds, 70.seconds), 65.seconds, 0.9)
    val settings = EditSettings(style = EditStyle.STORY, fps = 60)
    val encoder = EncoderProfile("libx264", listOf("-c:v", "libx264"), hardware = false)

    fun plan(edit: EditSettings = settings) = StoryPlan(
        shots = listOf(
            StoryShot(media, TimeRange(sec(63.2), sec(66.2)), h2, ShotRole.COLD_OPEN, shakes = listOf(1800.milliseconds)),
            StoryShot(media, TimeRange(10.seconds, sec(14.3)), h1, ShotRole.OPENING, voice = listOf(TimeRange(1.seconds, 2.seconds))),
            StoryShot(media, TimeRange(sec(19.7), 24.seconds), h1, ShotRole.JUMP, zoom = 1.08, punchIns = listOf(TimeRange(1.seconds, 3.seconds))),
            StoryShot(media, TimeRange(60.seconds, 70.seconds), h2, ShotRole.OPENING, shakes = listOf(5.seconds), drops = listOf(5.seconds)),
        ),
        moments = listOf(PlannedClip(h1, media), PlannedClip(h2, media)),
        settings = edit,
    )

    fun build(p: StoryPlan = plan(), format: OutputFormat = OutputFormat.SOURCE) =
        StoryRenderBuilder.build(StoryRenderRequest(p, format, encoder, Path("out/x.part.mp4"), Path("work/filters.txt")))

    test("une entrée par plan, plans concaténés, durée = somme des plans") {
        val cmd = build()
        cmd.command.args.shouldContainInOrder(
            "-ss", "63.200000", "-t", "3.000", "-i", media.path.toString(),
            "-ss", "10.000000", "-t", "4.300", "-i", media.path.toString(),
            "-ss", "19.700000", "-t", "4.300", "-i", media.path.toString(),
            "-ss", "60.000000", "-t", "10.000", "-i", media.path.toString(),
        )
        cmd.filterGraph shouldContain "concat=n=4:v=1:a=1[vcat][acat]"
        cmd.expectedDuration shouldBe sec(21.6)
    }

    test("flash à l'ouverture de chaque moment, sauf en tout début de vidéo") {
        val flashes = build().lines().filter { "color=white" in it }.map { it.substringAfterLast("[") }
        flashes shouldBe listOf("v1]", "v3]")
    }

    test("cadrage alterné et punch-in : scale évalué à chaque image puis recadrage au centre") {
        val line = build().lines().single { it.endsWith("[v2]") }
        line shouldContain "scale=w='trunc(1920*(1.0800*(1+0.1500*"
        line shouldContain ":eval=frame"
        // Centré à partir du zoom lui-même (iw resterait celui de la première image, voir ZoomCrop).
        line shouldContain "crop=1920:1080:x='(trunc(1920*(1.0800*"
        line shouldNotContain "iw-"
    }

    test("secousse : recadrage mobile borné à l'image, pas de bord noir") {
        val line = build().lines().single { it.endsWith("[v3]") }
        line shouldContain "crop=1920:1080:x='clip((trunc(1920*"
        line shouldContain "\\,0\\,(trunc(1920*"
        line shouldNotContain "iw-"
    }

    test("chaque plan remis à des pixels carrés avant concat : le zoom arrondi fausse sinon le SAR") {
        val lines = build().lines().filter { Regex("""\[v\d+]$""").containsMatchIn(it) }
        lines.size shouldBe 4
        lines.forEach { it shouldContain "setsar=1,format=yuv420p,settb=AVTB[v" }
    }

    test("plan en plein cadre sans effet : aucune mise à l'échelle superflue") {
        val line = build().lines().single { it.endsWith("[v1]") }
        line shouldNotContain "eval=frame"
    }

    test("son adouci à chaque coupe, whoosh sur les changements de moment, impact sur les secousses") {
        val graph = build().filterGraph
        graph shouldContain "afade=t=in:d=0.015,afade=t=out:st=4.285:d=0.015"
        // Un whoosh à chaque nouveau moment (après l'accroche à 3 s, puis à 11,6 s), qui culmine 300 ms plus tard sur
        // la coupe ; un impact sous chaque secousse (1,8 s, puis 11,6 + 5 s).
        // Deux whooshes, deux variantes différentes : jamais deux fois de suite le même son.
        graph shouldContain "bandpass=f=1400:t=q:w=0.7,afade=t=in:d=0.3:curve=exp,afade=t=out:st=0.3:d=0.15,$FORMAT,volume=0.350,asplit=1[whs0]"
        graph shouldContain "bandpass=f=2200:t=q:w=0.9,afade=t=in:d=0.28:curve=exp,afade=t=out:st=0.28:d=0.12,$FORMAT,volume=0.350,asplit=1[whs1]"
        graph shouldContain "[whs0]adelay=2700|2700[wh0]"
        graph shouldContain "[whs1]adelay=11300|11300[wh1]"
        graph shouldContain "aevalsrc="
        graph shouldContain "[ims0]adelay=1800|1800[im0]"
        graph shouldContain "[ims1]adelay=16600|16600[im1]"
        graph shouldContain "[acat][wh0][wh1][im0][im1]amix=inputs=5:normalize=0:duration=first"
        graph shouldContain "loudnorm=I=-14.0"
    }

    test("banque de bruitages : une entrée par fichier, chacun à son tour") {
        val bank = SfxBank(whoosh = listOf("D:/sfx/w1.wav", "D:/sfx/w2.wav"), impact = listOf("D:/sfx/boom.wav"))
        val cmd = StoryRenderBuilder.build(StoryRenderRequest(plan(), OutputFormat.SOURCE, encoder, Path("o.mp4"), Path("f.txt"), sfxBank = bank))
        cmd.command.args.shouldContainInOrder("-i", "D:/sfx/w1.wav", "-i", "D:/sfx/w2.wav", "-i", "D:/sfx/boom.wav")
        val graph = cmd.filterGraph
        graph shouldContain "[4:a]asetpts=PTS-STARTPTS,atrim=duration=1.350,$FORMAT,volume=0.350,asplit=1[whs0]"
        graph shouldContain "[5:a]asetpts=PTS-STARTPTS,atrim=duration=1.350,$FORMAT,volume=0.350,asplit=1[whs1]"
        // Un seul impact disponible : il sert aux deux secousses.
        graph shouldContain "[6:a]asetpts=PTS-STARTPTS,atrim=duration=1.800,$FORMAT,volume=0.500,asplit=2[ims0][ims1]"
        graph shouldNotContain "anoisesrc"
    }

    test("dossier de bruitages : fichiers audio seulement, ordre mélangé mais stable") {
        val dir = kotlin.io.path.createTempDirectory("sfx")
        listOf("a.wav", "b.mp3", "c.ogg", "d.flac", "notes.txt").forEach { dir.resolve(it).toFile().writeText("") }
        val first = SfxBank.list(dir)
        first.map { Path(it).fileName.toString() }.sorted() shouldBe listOf("a.wav", "b.mp3", "c.ogg", "d.flac")
        SfxBank.list(dir) shouldBe first
        SfxBank.list(dir.resolve("absent")) shouldBe emptyList()
        dir.toFile().deleteRecursively()
    }

    test("bruitages désactivés : le son du jeu seul") {
        val edit = settings.copy(story = settings.story.copy(sfx = settings.story.sfx.copy(enabled = false)))
        val graph = build(plan(edit)).filterGraph
        graph shouldNotContain "anoisesrc"
        graph shouldContain "[acat]afade=t=out"
    }

    test("musique de fond en boucle, baissée sous la voix et coupée sur le pic") {
        val edit = settings.copy(story = settings.story.copy(music = settings.story.music.copy(file = "D:/musique/fond.mp3")))
        val cmd = build(plan(edit))
        cmd.command.args.shouldContainInOrder("-stream_loop", "-1", "-i", "D:/musique/fond.mp3")
        val music = cmd.lines().single { it.endsWith("[music]") }
        music shouldContain "[4:a]"
        // Voix du 2e plan : 3 s + 1 s = 4 s ; pic du dernier plan : 3 + 4,3 + 4,3 + 5 = 16,6 s.
        music shouldContain "min(max((t-3.920)/0.0800"
        music shouldContain "*(1-(min(max((t-16.580)/0.0200"
    }

    test("carte de fin : la musique la traverse, hors du fondu de fin du son du jeu") {
        val cards = IntroOutroSettings(enabled = true, name = "ZeroX", background = CardBackground.COLOR, intro = false)
        val edit = settings.copy(story = settings.story.copy(music = settings.story.music.copy(file = "D:/musique/fond.mp3")), intro = cards)
        val graph = build(plan(edit)).filterGraph
        // 21,6 s de montage + 1,5 s de fin : musique lue jusqu'au bout, coupée en deux.
        graph shouldContain "atrim=duration=23.100"
        graph shouldContain "asplit=2[musicall][musicrest]"
        graph shouldContain "[musicrest]atrim=start=21.600,asetpts=PTS-STARTPTS[musicoutro]"
        // Le jeu s'éteint seul, la musique rejoint le mélange après lui, puis file sous la carte.
        graph shouldContain "afade=t=out:st=21.000:d=0.600,anull[astorybase]"
        graph shouldContain "[astorybase][music]amix=inputs=2:normalize=0:duration=first[astory]"
        graph shouldContain "[musicoutro]asetpts=PTS-STARTPTS"
    }

    test("fondu au noir final, image et son") {
        val graph = build().filterGraph
        graph shouldContain "[vcat]fade=t=out:st=21.000:d=0.600"
        graph shouldContain "afade=t=out:st=21.000:d=0.600"
    }

    test("sous-titres dessinés après le cadrage : ils ne suivent ni le zoom ni la secousse") {
        val base = plan()
        val captioned = base.copy(shots = base.shots.mapIndexed { i, s -> if (i == 2) s.copy(captions = listOf(Caption(TimeRange(1.seconds, 2.seconds), "vas-y"))) else s })
        val line = build(captioned).lines().single { it.endsWith("[v2]") }
        line.indexOf("drawtext") shouldBeGreaterThan line.indexOf("crop=")
        line shouldContain "text='VAS-Y'"
        // En vertical, le texte remonte (le bas de l'image est souvent couvert par l'interface de la plateforme).
        build(captioned, OutputFormat.VERTICAL).lines().single { it.endsWith("[v2]") } shouldContain "y=h*0.660-lh/2"
    }

    test("ralenti : image étirée par portions, son joué à sa vitesse puis effacé, effets placés à l'écran") {
        val base = plan()
        // Dernier plan (60-70 s) : pic à 5 s, ralenti de 4,75 à 5,6 s ; secousse, libellé et sous-titre sur le pic.
        val slowed = base.copy(shots = base.shots.mapIndexed { i, s ->
            if (i == 3) s.copy(slow = TimeRange(4750.milliseconds, 5600.milliseconds), slowFactor = 0.5,
                labels = listOf(5.seconds to "DOUBLÉ"), captions = listOf(Caption(TimeRange(6.seconds, 7.seconds), "gg"))) else s
        })
        val cmd = build(slowed)
        cmd.expectedDuration shouldBe sec(21.6 + 0.85)
        val lines = cmd.lines()
        lines shouldContainAll listOf(
            "[g3]split=3[r3s0][r3s1][r3s2]",
            "[r3s1]trim=start=4.750:end=5.600,setpts=(PTS-STARTPTS)/0.5000,fps=60[r3p1]",
            "[r3p0][r3p1][r3p2]concat=n=3:v=1:a=0[r3]",
        )
        lines.single { it.startsWith("[x3s1]") } shouldContain "afade=t=out:st=0.650:d=0.200,apad=whole_dur=1.700,atrim=duration=1.700"
        val video = lines.single { it.endsWith("[v3]") }
        video shouldContain "[r3]"
        // 10,85 s à 60 img/s, coupé en images.
        video shouldContain "trim=end_frame=651,setpts=N/(60*TB)"
        // Pic à 5 s de source → 4,75 + 0,25 × 2 = 5,25 s à l'écran ; sous-titre à 6 s → 6,85 s.
        video shouldContain "between(t\\,5.2500\\,5.2500+0.3500)"
        video shouldContain "enable='between(t\\,5.250\\,6.350)'"
        video shouldContain "enable='between(t\\,6.850\\,7.850)'"
        // Impact sous la secousse du pic : 11,6 s de début de plan + 5,25 s.
        cmd.filterGraph shouldContain "[ims1]adelay=16850|16850[im1]"
    }

    test("9:16 : même montage recadré") {
        val cmd = build(format = OutputFormat.VERTICAL)
        cmd.filterGraph shouldContain "scale=1080:1920"
        cmd.filterGraph shouldContain "crop=1080:1920:x='(trunc(1080*"
    }
})

/** Instructions du graphe, sans le « ; » qui les sépare. */
private fun dev.highlights.editing.RenderCommand.lines() = filterGraph.lines().map { it.removeSuffix(";") }

private fun sec(s: Double) = (s * 1000).toLong().milliseconds

private const val FORMAT = "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
