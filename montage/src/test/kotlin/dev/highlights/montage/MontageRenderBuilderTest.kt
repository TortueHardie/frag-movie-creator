package dev.highlights.montage

import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.model.AudioStream
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.GameAudio
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.MotionBlur
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.SlowAudio
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WhipPanEffect
import dev.highlights.editing.CutInput
import dev.highlights.editing.SourceCuts
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.io.path.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MontageRenderBuilderTest : FunSpec({
    val media = MediaInfo(
        Path("partie.mp4"), 1, 30.minutes,
        video = VideoStream(0, "h264", 3440, 1440, 60.0),
        audio = listOf(AudioStream(1, 0, "aac", 2, 48000), AudioStream(2, 1, "aac", 2, 48000)),
    )
    val settings = MontageSettings(killOffset = Duration.ZERO).earlierDefaults()
    val music = MusicAnalysis(
        Path("musique.wav"), 120.seconds, 120.0, List(240) { (it * 0.5).seconds }, 0, DoubleArray(240) { 1.0 }, DoubleArray(240) { 0.8 },
        listOf(MusicSection(0, 96, -14.0, 0.4), MusicSection(96, 240, -8.0, 1.0)), 96,
    )

    fun plan(s: MontageSettings = settings): MontagePlan {
        val groups = listOf(
            KillGroup(media, listOf(100.seconds, 102.seconds), 1.0, emptyList(), listOf(TimeRange(101.seconds, 102.8.seconds))),
            KillGroup(media, listOf(500.seconds), 0.5, emptyList(), emptyList()),
        )
        return MontagePlanner.plan(groups, music, s)
    }

    val edit = EditSettings(audioStreams = listOf(0))

    fun build(p: MontagePlan, format: OutputFormat = OutputFormat.VERTICAL, cuts: SourceCuts = SourceCuts.NONE) = MontageRenderBuilder.build(
        MontageRenderRequest(p, format, edit, EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt"), cuts = cuts),
    )

    test("zone sûre de la plateforme : DOUBLÉ centré dans la largeur utile, gardé entre ses marges") {
        val safe = dev.highlights.core.model.SafeArea(top = 0.10, bottom = 0.22, left = 0.05, right = 0.14)
        val graph = MontageRenderBuilder.build(
            MontageRenderRequest(plan(), OutputFormat.VERTICAL, edit.copy(safeArea = safe), EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt")),
        ).filterGraph
        val label = graph.substring(graph.indexOf("text='DOUBL")).take(400)
        label.contains("x=w*0.0500+(w*0.8100-text_w)/2") shouldBe true
        label.contains("h*0.1000") shouldBe true
        label.contains("h*0.7800-text_h") shouldBe true
        // Sans plateforme : centré sur toute la largeur, comme avant.
        build(plan()).filterGraph.let { it.substring(it.indexOf("text='DOUBL")).take(300) }.contains(":x=(w-text_w)/2:y=h*0.25") shouldBe true
    }

    test("captures de tailles différentes : tout est ramené au format du premier clip") {
        val small = media.copy(path = Path("autre.mp4"), video = VideoStream(0, "h264", 1920, 1080, 60.0))
        val groups = listOf(
            KillGroup(media, listOf(100.seconds, 102.seconds), 1.0, emptyList(), emptyList()),
            KillGroup(small, listOf(500.seconds), 0.5, emptyList(), emptyList()),
        )
        val graph = MontageRenderBuilder.build(
            MontageRenderRequest(
                MontagePlanner.plan(groups, music, settings), OutputFormat.SOURCE, edit,
                EncoderProfile("libx264", listOf("-c:v", "libx264"), false), Path("out.mp4"), Path("f.txt"),
            ),
        ).filterGraph

        // Première capture 3440x1440 → 2580x1080 ; la seconde (16:9) est mise à cette taille avec des bandes noires.
        graph shouldContain "scale=2580:1080:force_original_aspect_ratio=decrease"
        graph shouldContain "pad=2580:1080:(ow-iw)/2:(oh-ih)/2"
    }

    test("pré-découpes lues à la place des sources : les intervalles annoncés sont ceux du graphe") {
        val p = plan()
        val cuts = MontageRenderBuilder.sourceCuts(p, edit.fps)
        val inputs = cuts.withIndex().associate { (i, cut) -> cut to CutInput(Path("cuts/cut_$i.mp4"), 1.seconds) }
        val args = build(p, cuts = SourceCuts.of(inputs)).command.args

        // Un fichier de découpe par clip, départ recalé sur son début, et plus aucune lecture de la capture d'origine.
        cuts.size shouldBe p.clips.size
        inputs.values.forEach { args shouldContainInOrder listOf("-ss", "1.000000", "-i", it.path.toString()) }
        args shouldNotContain media.path.toString()
    }

    /** Plan de deux clips dont le premier groupe (le multi-kill) est fait de flicks francs dans le sens donné. */
    fun flickPlan(direction: FlickDirection, s: MontageSettings = settings): MontagePlan {
        val flick = KillTraits(flick = 1.0, direction = direction)
        val groups = listOf(
            KillGroup(media, listOf(100.seconds, 102.seconds), 1.0, emptyList(), emptyList(), traits = listOf(flick, flick)),
            KillGroup(media, listOf(500.seconds), 0.5, emptyList(), emptyList()),
        )
        return MontagePlanner.plan(groups, music, s)
    }

    test("whip pan : la coupe voisine d'un flick le prolonge, sans flash") {
        val p = flickPlan(FlickDirection.RIGHT)
        // Que le flick soit dans le plan qui sort ou dans celui qui entre, la coupe entre les deux reçoit le whip.
        MontageRenderBuilder.whips(p) shouldBe listOf(null, FlickDirection.RIGHT)
        MontageRenderBuilder.flashes(p)[1] shouldBe false
        val g = build(p).filterGraph
        // Caméra vers la droite : le décor file vers la gauche (décalage négatif), deux copies, flou horizontal.
        g shouldContain "overlay=x='-1*"
        g shouldContain "-1*0.5*pow("
        g shouldContain "gblur=sigma=16.2000:sigmaV=0.5000"
        g shouldContain "split=3"
    }

    test("whip pan : un flick vertical balaie en hauteur") {
        val g = build(flickPlan(FlickDirection.UP)).filterGraph
        g shouldContain "overlay=x=0:y='1*"
        g shouldContain "sigma=0.5000:sigmaV=28.8000"
    }

    test("whip pan : désactivé ou sans flick, la coupe reste franche") {
        val off = flickPlan(FlickDirection.LEFT, settings.copy(whip = WhipPanEffect(enabled = false)))
        MontageRenderBuilder.whips(off) shouldBe listOf(null, null)
        build(off).filterGraph shouldNotContain "overlay="
        build(plan()).filterGraph shouldNotContain "overlay="
    }

    test("whip pan : un souffle culmine sur la coupe, mêlé au jeu et à la musique") {
        val p = flickPlan(FlickDirection.RIGHT)
        val lines = build(p).filterGraph.lines()
        // Un seul whip : un seul souffle, qui démarre 300 ms avant la coupe (son sommet).
        val delay = lines.single { it.startsWith("[whs0]adelay=") }.substringAfter("adelay=").substringBefore("|").toLong()
        val cut = p.clipOffsets()[1].inWholeMilliseconds - 300
        (kotlin.math.abs(delay - cut) <= 20) shouldBe true
        lines.none { it.startsWith("[whs1]") } shouldBe true
        lines.single { it.trimEnd(';').endsWith("[amontage]") } shouldContain "[game][music][wh0]amix=inputs=3"

        // Souffle coupé, ou pas de whip : le mélange d'avant.
        for (s in listOf(settings.copy(whip = WhipPanEffect(whoosh = 0.0)), settings.copy(whip = WhipPanEffect(enabled = false)))) {
            val g = build(flickPlan(FlickDirection.RIGHT, s)).filterGraph
            g shouldNotContain "[wh0]"
            g shouldContain "[game][music]amix=inputs=2"
        }
    }

    /** Trois groupes de flicks : deux coupes en whip pan, à l'entrée des plans 1 et 2. */
    fun twoWhips(s: MontageSettings = settings): MontagePlan {
        val flick = KillTraits(flick = 1.0, direction = FlickDirection.RIGHT)
        val groups = listOf(
            KillGroup(media, listOf(100.seconds), 1.0, emptyList(), emptyList(), traits = listOf(flick)),
            KillGroup(media, listOf(300.seconds), 0.8, emptyList(), emptyList(), traits = listOf(flick)),
            KillGroup(media, listOf(500.seconds), 0.5, emptyList(), emptyList(), traits = listOf(flick)),
        )
        return MontagePlanner.plan(groups, music, s)
    }

    test("whip pan : souffles d'un dossier, une entrée par souffle servi, chacun à son tour") {
        val p = twoWhips()
        MontageRenderBuilder.whips(p).map { it != null } shouldBe listOf(false, true, true)
        val files = listOf("sons/a.wav", "sons/b.wav", "sons/c.wav")
        val render = MontageRenderBuilder.build(
            MontageRenderRequest(p, OutputFormat.VERTICAL, edit, EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt"), whooshFiles = files),
        )
        // Deux whips : les deux premiers fichiers, entrées juste après la musique ; le troisième n'est pas lu.
        val musicInput = p.clips.size
        render.command.args shouldContainInOrder listOf("-i", "musique.wav", "-i", "sons/a.wav", "-i", "sons/b.wav")
        render.command.args shouldNotContain "sons/c.wav"
        val lines = render.filterGraph.lines()
        lines.single { it.startsWith("[${musicInput + 1}:a]") } shouldContain "[whs0]"
        lines.single { it.startsWith("[${musicInput + 2}:a]") } shouldContain "[whs1]"
        render.filterGraph shouldNotContain "anoisesrc"
        MontageRenderBuilder.whooshes(p, files) shouldBe listOf(null, "a.wav", "b.wav")

        // Sans dossier : les variantes générées, à tour de rôle aussi.
        val generated = build(p).filterGraph
        generated shouldContain "anoisesrc=d=0.45"
        generated shouldContain "anoisesrc=d=0.40"
        MontageRenderBuilder.whooshes(p, emptyList()) shouldBe listOf(null, "généré 1", "généré 2")
        // Souffle coupé : rien au rapport, aucune entrée de son.
        val muted = twoWhips(settings.copy(whip = WhipPanEffect(whoosh = 0.0)))
        MontageRenderBuilder.whooshes(muted, files) shouldBe listOf(null, null, null)
        MontageRenderBuilder.build(
            MontageRenderRequest(muted, OutputFormat.VERTICAL, edit, EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt"), whooshFiles = files),
        ).command.args shouldNotContain "sons/a.wav"
    }

    test("whip pan : le souffle suit la musique dans l'équilibre jeu / musique") {
        fun volume(balance: Double): String {
            val s = settings.copy(audio = settings.audio.copy(balance = balance))
            return build(flickPlan(FlickDirection.RIGHT, s)).filterGraph.lines().single { "asplit" in it && "[whs0]" in it }.substringAfter("volume=").substringBefore(",")
        }
        // 0,5 par défaut, ±6 dB par cran comme la musique : -1 (musique devant) le double, 1 (jeu devant) le divise par deux.
        volume(0.0) shouldBe "0.500"
        volume(-1.0) shouldBe "1.000"
        volume(1.0) shouldBe "0.250"
    }

    test("whip pan : la sortie accélère jusqu'à une demi-image, l'entrée finit sur une image entière") {
        val stages = MontageRenderBuilder.whipStages(WhipPanEffect(), FlickDirection.LEFT, FlickDirection.RIGHT, 2.seconds, 1080, 1920)
        stages.size shouldBe 2
        // Entrée : 100 ms, décor vers la droite ; sortie : les 100 dernières ms, décor vers la gauche.
        stages[0].first shouldBe "overlay=x='1*(1-0.5*pow(1-t/0.1000\\,2))*W':y=0:enable='lt(t\\,0.1000)'"
        stages[1].first shouldBe "overlay=x='-1*0.5*pow((t-1.9000)/0.1000\\,2)*W':y=0:enable='gte(t\\,1.9000)'"
        stages[1].second shouldContain "overlay=x='-1*0.5*pow((t-1.9000)/0.1000\\,2)*W+W'"
    }

    test("effets, ralenti, textes et mixage présents") {
        val cmd = build(plan())
        val g = cmd.filterGraph
        g shouldContain "setpts=(PTS-STARTPTS)/0.5000"
        // Le son du jeu n'est pas étiré avec l'image ; la rampe du multi-kill, elle, l'est.
        g shouldNotContain "atempo=0.5000"
        g shouldContain "atempo=1.1111"
        g shouldContain "eval=frame:flags=bicubic"
        // Décélération par paliers avant le kill, puis ralenti plein.
        g shouldContain "setpts=(PTS-STARTPTS)/0.8333"
        g shouldContain "setpts=(PTS-STARTPTS)/0.6667"
        g shouldContain "text='DOUBLÉ'"
        g shouldContain """fontfile='C\:/Windows/Fonts/impact.ttf'"""
        g shouldContain "concat=n=2:v=1:a=0[vcat]"
        g shouldContain "amix=inputs=2:normalize=0:duration=longest"
        g shouldContain "amix=inputs=2:normalize=0:duration=first"
        g shouldContain "[vcat]fade=t=out"
        // La musique baisse progressivement pendant la réaction du premier clip.
        g shouldContain "volume='1.0000-0.5500*(min(max((t-"
        cmd.command.args.count { it == "-i" } shouldBe 3
    }

    test("longueurs alignées à l'image, sans dérive") {
        val p = plan()
        val cmd = build(p)
        val frames = Math.round(p.duration.inWholeMicroseconds * 60 / 1_000_000.0)
        (cmd.expectedDuration.inWholeMicroseconds * 60 / 1_000_000.0) shouldBe frames.toDouble()
    }

    test("équilibre : le jeu monte et la musique baisse d'autant") {
        val g = build(plan(settings.copy(audio = settings.audio.copy(balance = 1.0)))).filterGraph
        // Jeu ×2 (base 0,5 → 1, kill 1 → 2), musique ×0,5, ducking sous la voix toujours proportionnel.
        g shouldContain "volume='max(1.0000\\,(1.0000+1.0000*"
        g shouldContain "volume='0.5000-0.2750*(min(max((t-"
    }

    test("son du kill seul : le reste du jeu se tait et la musique baisse sous chaque kill") {
        val kills = settings.copy(audio = settings.audio.copy(game = GameAudio.KILLS))
        val g = build(plan(kills)).filterGraph
        g shouldContain "volume='max(0.0000\\,(0.0000+1.0000*"
        // Musique à 0,3 sous le kill, plus sous la voix (qu'on n'entend plus).
        g shouldContain "volume='1.0000-0.7000*(max(max(min(max((t-"
        g shouldNotContain "-0.5500*("
    }

    test("sans les voix : la piste du jeu de chaque plan, silence quand il n'y en a pas") {
        val p = plan()
        val tracks = List(p.clips.size) { if (it == 0) listOf(2) else emptyList() }
        val g = MontageRenderBuilder.build(
            MontageRenderRequest(p, OutputFormat.SOURCE, edit, EncoderProfile("libx264", listOf("-c:v", "libx264"), false), Path("out.mp4"), Path("f.txt"), gameTracks = GameTracks(tracks, tracks.map { 2.0 })),
        ).filterGraph
        g shouldContain "[0:a:2]"
        g shouldNotContain "[1:a:"
        // Jeu trop faible remonté : base 0,5 → 1, kill 1 → 2.
        g shouldContain "(1.0000+1.0000*"
    }

    test("enveloppes de volume évaluées sur des trames courtes : pas d'escalier audible") {
        val g = build(plan()).filterGraph
        // Chaque volume variable (jeu de chaque clip, musique) est précédé du découpage en trames de 64 échantillons.
        val envelopes = Regex("volume='[^']*':eval=frame").findAll(g).count()
        Regex("asetnsamples=n=64:p=0,volume='[^']*':eval=frame").findAll(g).count() shouldBe envelopes
        envelopes shouldBe 3
    }

    test("effets désactivables") {
        val off = settings.copy(
            zoom = settings.zoom.copy(enabled = false), flash = settings.flash.copy(enabled = false),
            slowMotion = settings.slowMotion.copy(enabled = false), text = settings.text.copy(enabled = false),
        )
        val g = build(plan(off), OutputFormat.SOURCE).filterGraph
        g shouldNotContain "eval=frame:flags=bicubic"
        g shouldNotContain "fade=t=in"
        g shouldNotContain "atempo"
        g shouldNotContain "drawtext"
    }

    test("volume du jeu : fort aux kills et pendant la voix, sans marche") {
        val expr = MontageRenderBuilder.volumeExpression(
            0.3, 1.0, 1.0, listOf(2.seconds), listOf(TimeRange(3.seconds, 4.seconds)), 80.milliseconds, 220.milliseconds,
        )
        // Base 0,3 relevée à 1 autour du kill (1,850 → 2,600) puis pendant la voix, par rampes de 80 ms et 220 ms.
        expr shouldBe """max(max(0.3000\,(0.3000+0.7000*min(max((t-1.770)/0.0800\,0)\,1)*min(max((2.820-t)/0.2200\,0)\,1)))""" +
            """\,(0.3000+0.7000*min(max((t-2.920)/0.0800\,0)\,1)*min(max((4.220-t)/0.2200\,0)\,1)))"""
    }

    test("enveloppe tronquée au début du clip : montée raccourcie, pas de division par zéro") {
        MontageRenderBuilder.envelope(TimeRange(Duration.ZERO, 1.seconds), 80.milliseconds, 200.milliseconds) shouldBe
            """min(max((t-0.000)/0.0010\,0)\,1)*min(max((1.200-t)/0.2000\,0)\,1)"""
    }

    test("flash : coupes fortes seulement, jamais à l'ouverture") {
        // Deux clips d'une même section, le multi-kill en tête : plus aucun flash.
        val p = plan()
        MontageRenderBuilder.flashes(p) shouldBe listOf(false, false)
        build(p).filterGraph shouldNotContain "fade=t=in"

        val every = plan(settings.copy(flash = settings.flash.copy(onEveryCut = true)))
        MontageRenderBuilder.flashes(every) shouldBe listOf(false, true)
        build(every).filterGraph shouldContain "fade=t=in:st=0:d=0.060:color=white"
    }

    test("flash : une coupe forte le déclenche, les autres non") {
        // Le meilleur multi-kill part sur la drop (en tête ici) ; le second ouvre une coupe forte, plus loin.
        val groups = listOf(
            KillGroup(media, listOf(500.seconds, 502.seconds), 1.0, emptyList(), emptyList()),
            KillGroup(media, listOf(100.seconds, 102.seconds), 0.5, emptyList(), emptyList()),
            KillGroup(media, listOf(300.seconds), 0.5, emptyList(), emptyList()),
        )
        val p = MontagePlanner.plan(groups, music, settings)
        val flashes = MontageRenderBuilder.flashes(p)
        flashes.first() shouldBe false
        flashes.count { it } shouldBe 1
        flashes.indexOf(true) shouldBe p.clips.indexOfLast { it.kills.size > 1 }
    }

    test("flash : un multi-kill dont le début est coupé ne compte pas comme une coupe forte") {
        // Slot court : seul le dernier kill du groupe reste visible, le plan n'a donc rien d'un multi-kill à l'écran.
        // Durée maximale occupée : pas de plan de réserve où le multi-kill s'étendrait.
        // Passage d'avant la montée minimale (dropLead) : le multi-kill coupé n'y ouvre pas le montage, qui compte toujours comme une coupe forte.
        val tight = settings.copy(cuts = settings.cuts.copy(maxBeats = 4, minLead = 250.milliseconds, dropLead = Duration.ZERO), length = settings.length.copy(fitKills = false))
        val groups = listOf(
            KillGroup(media, listOf(500.seconds), 1.0, emptyList(), emptyList()),
            KillGroup(media, listOf(100.seconds, 104.seconds), 0.5, emptyList(), emptyList()),
            KillGroup(media, listOf(300.seconds), 0.5, emptyList(), emptyList()),
        )
        val p = MontagePlanner.plan(groups, music, tight)
        val trimmed = p.clips.single { it.group.kills.size > 1 }
        trimmed.kills.size shouldBe 1
        MontageRenderBuilder.flashes(p)[p.clips.indexOf(trimmed)] shouldBe false
    }

    test("fondu final : jamais sur le dernier kill, même dans un plan court") {
        // Onetaps à 120 BPM : plans de deux temps, le dernier kill un temps (0,5 s) avant la fin.
        val short = settings.forOneTaps()
        val groups = (0 until 6).map { KillGroup(media, listOf((100 + it * 60).seconds), 0.5, emptyList(), emptyList()) }
        val p = MontagePlanner.plan(groups, music, short)
        val (start, length) = MontageRenderBuilder.finalFade(p, edit.fps)
        val lastKill = p.clipOffsets().last() + p.clips.last().outputKills().max()
        (start >= lastKill + short.cuts.minTail - 20.milliseconds) shouldBe true
        ((start + length - p.duration).absoluteValue < 20.milliseconds) shouldBe true
        // Montage ordinaire : même règle (son dernier kill tombait lui aussi dans le fondu de deux temps).
        val full = plan()
        val (fullStart, _) = MontageRenderBuilder.finalFade(full, edit.fps)
        (fullStart >= full.clipOffsets().last() + full.clips.last().outputKills().max() + settings.cuts.minTail - 20.milliseconds) shouldBe true
    }

    test("coupe en avance sur son temps : la coupe avance, le kill ne bouge pas") {
        val frame = (1_000_000L / edit.fps).microseconds
        MontageRenderBuilder.leads(plan(), edit.fps) shouldBe listOf(Duration.ZERO, frame)

        // Départ de lecture de chaque entrée, et instant où chaque clip est posé dans le montage.
        fun starts(s: MontageSettings) = build(plan(s)).command.args.let { a ->
            a.indices.filter { a[it] == "-ss" }.map { a[it + 1].toDouble() }
        }
        fun delays(s: MontageSettings) = Regex("""adelay=(\d+)\|""").findAll(build(plan(s)).filterGraph).map { it.groupValues[1].toInt() }.toList()

        val sharp = settings.copy(cuts = settings.cuts.copy(preBeatFrames = 0))
        val shift = frame.inWholeMicroseconds / 1e6
        // Le second plan lit sa source une image plus tôt et se place une image plus tôt : les deux décalages
        // s'annulent, donc son kill tombe toujours exactement sur le temps.
        (starts(sharp)[1] - starts(settings)[1]) shouldBe (shift plusOrMinus 1e-6)
        // adelay ne s'exprime qu'en millisecondes entières : une image de 16,67 ms y devient 16 ou 17.
        (delays(sharp)[1] - delays(settings)[1]).toDouble() shouldBe (shift * 1000 plusOrMinus 1.0)
        // Le premier plan n'a pas de coupe à anticiper.
        starts(sharp)[0] shouldBe starts(settings)[0]
    }

    test("coupe en avance : un plan collé au début de sa capture n'invente pas d'images") {
        val groups = listOf(
            KillGroup(media, listOf(500.seconds), 1.0, emptyList(), emptyList()),
            // Kill au tout début de la capture : rien à montrer avant, le plan démarre déjà à zéro.
            KillGroup(media, listOf(1.seconds), 0.5, emptyList(), emptyList()),
        )
        val p = MontagePlanner.plan(groups, music, settings)
        val tight = p.clips.indexOfFirst { it.group.kills.first() == 1.seconds }
        tight shouldBe 1
        p.clips[tight].start shouldBe Duration.ZERO
        MontageRenderBuilder.leads(p, edit.fps)[tight] shouldBe Duration.ZERO
    }

    test("zoom : un par kill, ou seulement sur celui calé sur le temps") {
        // L'expression du zoom est reprise pour la largeur, la hauteur et le recadrage centré (x, y) : quatre par kill.
        fun punches(s: MontageSettings) = Regex("""if\(gte\(t\\,""").findAll(build(plan(s)).filterGraph).count() / 4
        val all = settings.copy(effectDensity = EffectDensity.HEAVY)
        // Trois kills visibles en tout (un doublé et un simple) ; sinon un seul par plan.
        punches(all) shouldBe 3
        punches(all.copy(zoom = all.zoom.copy(onEveryKill = false))) shouldBe 2
    }

    test("zoom : approche vers le réticule avant le kill au rythme rapide, absente sinon") {
        build(plan()).filterGraph shouldNotContain "pow((t-"
        val fast = settings.forFast()
        fast.zoom.approach shouldBe 0.25
        val g = build(plan(fast)).filterGraph
        // Montée sur les 0,2 s qui précèdent chaque kill, en douceur, puis retombée avec le punch.
        g shouldContain "pow((t-"
        g shouldContain "/0.2000\\,2)"
    }

    test("densité d'effets : un plan ralenti ne reçoit pas de zoom en plus") {
        // Le plan fort (multi-kill sur la drop) est ralenti, l'autre reçoit le zoom : une seule emphase par plan.
        val p = plan()
        p.clips.map { it.slow != null } shouldBe listOf(true, false)
        MontageRenderBuilder.zooms(p) shouldBe listOf(false, true)

        val heavy = plan(settings.copy(effectDensity = EffectDensity.HEAVY))
        heavy.clips.map { it.slow != null } shouldBe listOf(true, true)
        MontageRenderBuilder.zooms(heavy) shouldBe listOf(true, true)

        val sober = plan(settings.copy(effectDensity = EffectDensity.SOBER))
        MontageRenderBuilder.zooms(sober) shouldBe listOf(false, false)
        sober.clips.map { it.slow != null } shouldBe listOf(true, false)
    }

    test("son du ralenti : joué à sa vitesse puis effacé, ou étiré, ou tu") {
        val audio = settings.audio
        val slow = MontageRenderBuilder.SpeedPart(Duration.ZERO, 500.milliseconds, 0.5, SpeedKind.SLOW)
        // 500 ms de source à jouer sur 1 s : le son sort normalement, s'efface sur 250 ms, le silence complète.
        MontageRenderBuilder.slowAudio(slow, Duration.ZERO, audio) shouldBe
            ",afade=t=out:st=0.250:d=0.250,apad=whole_dur=1.000,atrim=duration=1.000"
        MontageRenderBuilder.slowAudio(slow, Duration.ZERO, audio.copy(slowMotion = SlowAudio.MUTE)) shouldBe
            ",volume=0,apad=whole_dur=1.000,atrim=duration=1.000"
        MontageRenderBuilder.slowAudio(slow, Duration.ZERO, audio.copy(slowMotion = SlowAudio.STRETCH)) shouldBe ",atempo=0.5000"

        // Une rampe de multi-kill reste étirée : ±15 % ne s'entend pas. Et à vitesse normale, rien du tout.
        val ramp = MontageRenderBuilder.SpeedPart(Duration.ZERO, 500.milliseconds, 1.1, SpeedKind.RAMP)
        MontageRenderBuilder.slowAudio(ramp, Duration.ZERO, audio) shouldBe ",atempo=1.1000"
        MontageRenderBuilder.slowAudio(slow.copy(factor = 1.0), Duration.ZERO, audio) shouldBe ""
    }

    test("ralenti : images calculées seulement sur les portions ralenties, et sur demande") {
        val g = build(plan(settings.copy(slowMotion = settings.slowMotion.copy(interpolate = true)))).filterGraph
        g shouldContain "setpts=(PTS-STARTPTS)/0.5000,minterpolate=fps=60"
        // Les portions à vitesse normale gardent une simple conversion de cadence.
        g shouldNotContain "PTS-STARTPTS,minterpolate"
        // Par défaut, seul le ralenti de la drop, et seulement si la capture manque d'images.
        val drop = plan().clips.indexOfFirst { it.slot.dropBeat != null }
        Regex("""\[g(\d+)s\d+\]trim[^;]*minterpolate""").findAll(build(plan()).filterGraph).map { it.groupValues[1].toInt() }.toSet() shouldBe setOf(drop)
        build(plan(settings.copy(slowMotion = settings.slowMotion.copy(interpolateDrop = false)))).filterGraph shouldNotContain "minterpolate"
    }

    test("compteur de kills : absent par défaut ; par plan 1, 2 puis 1 ; cumulé 1, 2, puis 3") {
        val counter = Regex("""text='(\d+)'""")
        fun numbers(mode: dev.highlights.core.model.KillCounterMode) =
            counter.findAll(build(plan(settings.copy(text = settings.text.copy(killCounter = mode)))).filterGraph).map { it.groupValues[1] }.toList()
        numbers(dev.highlights.core.model.KillCounterMode.OFF) shouldBe emptyList()
        // Le doublé ouvre (accroche), le kill seul suit.
        numbers(dev.highlights.core.model.KillCounterMode.CLIP) shouldBe listOf("1", "2", "1")
        // Cumulé : le plan du kill seul garde 2 affiché jusqu'à son kill.
        numbers(dev.highlights.core.model.KillCounterMode.MONTAGE) shouldBe listOf("1", "2", "2", "3")
    }

    test("bandeau de score : absent par défaut ; activé, le score du round de chaque plan, rien sans score lu") {
        val on = plan(settings.copy(text = settings.text.copy(roundScore = true)))
        fun e(at: Int, kind: String) = dev.highlights.core.model.TimelineEvent(at.seconds, kind, 1.0, "score")
        // 4-6 au doublé (100 s), 5-6 au kill seul (500 s).
        val events = List(4) { e(0, RoundScore.WON) } + List(6) { e(0, RoundScore.LOST) } + e(300, RoundScore.WON)
        fun graph(p: MontagePlan, scores: RoundScores) = MontageRenderBuilder.build(
            MontageRenderRequest(p, OutputFormat.VERTICAL, edit, EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt"), roundScores = scores),
        ).filterGraph
        val scores = RoundScores(mapOf(media.path to events))
        graph(plan(), scores) shouldNotContain "drawbox"
        val g = graph(on, scores)
        Regex("""text='ROUND (\d+)'""").findAll(g).map { it.groupValues[1] }.toList() shouldBe listOf("11", "12")
        graph(on, RoundScores.NONE) shouldNotContain "drawbox"
    }

    test("chaque plan coupé à son nombre d'images, posé sur la grille : la vidéo ne dérive pas du son") {
        val g = build(plan(), OutputFormat.SOURCE).filterGraph
        g shouldNotContain ",trim=duration"
        // Le total des images par plan est celui du plan entier.
        val frames = Regex("""trim=end_frame=(\d+),setpts=N/\(60\*TB\)""").findAll(g).sumOf { it.groupValues[1].toLong() }
        frames shouldBe Math.round(plan().duration.inWholeMicroseconds * 60 / 1_000_000.0)
    }

    test("flou de mouvement : images mélangées sur 17 ms, flou radial aux coupes franches, rien si désactivé") {
        MotionBlur().blendFrames(60) shouldBe 1
        MotionBlur(blend = true).blendFrames(60) shouldBe 2
        MotionBlur(blend = true).blendFrames(30) shouldBe 2
        MotionBlur().cutFrames(60) shouldBe 3
        MotionBlur(enabled = false).blendFrames(60) shouldBe 1
        MotionBlur(cuts = false).cutFrames(60) shouldBe 0
        val noWhip = settings.copy(whip = WhipPanEffect(enabled = false), motionBlur = MotionBlur(blend = true))
        val g = build(plan(noWhip), OutputFormat.SOURCE).filterGraph
        g shouldContain "tmix=frames=2"
        g shouldContain "]mix=inputs=8"
        val off = build(plan(noWhip.copy(motionBlur = MotionBlur(enabled = false, blend = true))), OutputFormat.SOURCE).filterGraph
        off shouldNotContain "tmix"
        off shouldNotContain "]mix=inputs"
    }

    test("flou de coupe : seulement les bords du plan, recollés à l'image près ; rien sur un plan trop court") {
        val lines = MontageRenderBuilder.cutBlurStages("q", "v", "k", 30, 3, head = true, tail = true, 1920, 1080, 60, 0.08)
        lines.first() shouldBe "[q]split=3[ka0][ka1][ka2]"
        lines.any { it.startsWith("[ka0]trim=start_frame=0:end_frame=3,") } shouldBe true
        lines.any { it.startsWith("[ka1]trim=start_frame=3:end_frame=27,setpts=PTS-STARTPTS[ks1]") } shouldBe true
        lines.any { it.startsWith("[ka2]trim=start_frame=27:end_frame=30,") } shouldBe true
        // Le flou est le plus fort sur la coupe : au début du plan entrant, à la fin du plan sortant.
        lines.any { it.contains("(1+0.0800*(1-t*60/3))") } shouldBe true
        lines.any { it.contains("(1+0.0800*((t*60+1)/3))") } shouldBe true
        lines.last() shouldBe "[ks0][ks1][ks2]concat=n=3:v=1:a=0,setpts=N/(60*TB),format=yuv420p,settb=AVTB[v]"
        MontageRenderBuilder.cutBlurStages("q", "v", "k", 30, 3, head = false, tail = true, 1920, 1080, 60, 0.08).first() shouldBe "[q]split=2[ka0][ka1]"
        MontageRenderBuilder.cutBlurStages("q", "v", "k", 7, 3, head = true, tail = true, 1920, 1080, 60, 0.08) shouldBe emptyList()
        MontageRenderBuilder.cutBlurStages("q", "v", "k", 30, 3, head = false, tail = false, 1920, 1080, 60, 0.08) shouldBe emptyList()
    }

    test("flou par vecteurs : présent sur les plans dont la caméra a été mesurée, absent sinon ou désactivé") {
        val p = plan()
        val moving = p.clips.map { MotionTrack(it.start - 1.seconds, List(600) { FlickMeter.Motion(3.0, 0.0) }) }
        fun graph(s: MontageSettings, motion: List<MotionTrack?>) = MontageRenderBuilder.build(
            MontageRenderRequest(plan(s), OutputFormat.SOURCE, edit, EncoderProfile("h264_amf", listOf("-c:v", "h264_amf"), true), Path("out.mp4"), Path("f.txt"), motion = motion),
        ).filterGraph
        graph(settings, moving) shouldContain "sendcmd=c='"
        graph(settings, moving) shouldContain "gblur@vb0=sigma=0:sigmaV=0"
        graph(settings, emptyList()) shouldNotContain "gblur@vb"
        graph(settings.copy(motionBlur = MotionBlur(vectors = false)), moving) shouldNotContain "gblur@vb"
    }

    test("flou de coupe : jamais sur la retombée d'un kill") {
        val fast = settings.copy(whip = WhipPanEffect(enabled = false)).forFast()
        // Assez de kills pour que le montage dépasse sa durée minimale sans allonger les plans.
        val groups = (0 until 24).map { KillGroup(media, listOf((100 + it * 60).seconds), 1.0, emptyList(), emptyList()) }
        // R2D2 : 161 BPM, un temps de 0,37 s.
        val n = 320
        val fastMusic = MusicAnalysis(
            Path("r2d2.wav"), 120.seconds, 161.0, List(n) { (it * 60.0 / 161).seconds }, 0, DoubleArray(n) { 1.0 }, DoubleArray(n) { 0.8 },
            listOf(MusicSection(0, 128, -14.0, 0.4), MusicSection(128, n, -8.0, 1.0)), 128,
        )
        val p = MontagePlanner.plan(groups, fastMusic, fast)
        val g = build(p, OutputFormat.SOURCE).filterGraph
        // Plans d'un temps : le kill tombe 0,2 s après la coupe, la coupe sortante 0,17 s après lui, dans la zone
        // protégée (0,25 s) : seul le début des plans est flouté.
        // Plans d'un temps suivis d'un plan d'un temps (la coupe avancée de 0,2 s) : 0,17 s entre le kill et la coupe.
        val oneBeat = p.clips.indices.filter { it > 0 && p.clips[it].beats == 1 && p.clips.getOrNull(it + 1)?.leadIn?.isPositive() == true }
        (oneBeat.size >= 4) shouldBe true
        oneBeat.forEach { i -> g.lines().none { it.startsWith("[k${i}b") && it.contains("((t*60+1)/") } shouldBe true }
        // Le début du plan, lui, reste flouté (0,2 s avant le kill, hors de la zone protégée de 0,1 s).
        oneBeat.any { i -> g.lines().any { it.startsWith("[k${i}b") && it.contains("(1-t*60/") } } shouldBe true
    }

    test("flou de coupe : jamais sur une coupe en whip pan") {
        val p = flickPlan(FlickDirection.LEFT, settings)
        val whips = MontageRenderBuilder.whips(p)
        whips[1] shouldBe FlickDirection.LEFT
        val g = build(p, OutputFormat.SOURCE).filterGraph
        // Le plan 1 entre par un whip : pas de flou radial à son début.
        g shouldNotContain "[k1a0]trim=start_frame=0:end_frame=3,setpts=PTS-STARTPTS,split"
    }

    test("couleurs boostées : absentes par défaut, sur chaque plan après le zoom et avant flash et textes") {
        build(plan()).filterGraph shouldNotContain "vibrance"
        val boosted = settings.copy(colors = settings.colors.copy(enabled = true))
        val lines = build(plan(boosted)).filterGraph.lines().filter { it.contains("vibrance=intensity=0.500,eq=saturation=1.200:contrast=1.120:brightness=-0.020") }
        lines.size shouldBe plan(boosted).clips.size
        lines.forEach { line ->
            val grade = line.indexOf("vibrance")
            line.indexOf("eval=frame:flags=").let { if (it >= 0) (it < grade) shouldBe true }
            line.indexOf("fade=t=in").let { if (it >= 0) (it > grade) shouldBe true }
            line.indexOf("drawtext").let { if (it >= 0) (it > grade) shouldBe true }
        }
    }
})
