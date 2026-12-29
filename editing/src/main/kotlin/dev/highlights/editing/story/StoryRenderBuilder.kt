package dev.highlights.editing.story

import dev.highlights.editing.HudPin
import dev.highlights.editing.WebcamLayout
import dev.highlights.core.model.WebcamFeed
import dev.highlights.editing.ZoomCrop
import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import dev.highlights.editing.CardRequest
import dev.highlights.editing.IntroOutroCards
import dev.highlights.editing.RenderCommand
import dev.highlights.editing.RenderCommandBuilder
import dev.highlights.editing.SourceCut
import dev.highlights.editing.SourceCuts
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.extension
import kotlin.random.Random
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

data class StoryRenderRequest(
    val plan: StoryPlan,
    val format: OutputFormat,
    val encoder: EncoderProfile,
    val output: Path,
    val filterScript: Path,
    val audioBitrate: String = "192k",
    val hwaccel: String? = null,
    val cuts: SourceCuts = SourceCuts.NONE,
    val audioLayout: AudioLayout = AudioLayout(),
    val filterScriptOption: String = FfmpegService.FILTER_COMPLEX_FROM_FILE,
    /** Bruitages pris dans les dossiers du profil ; vide = fichier unique du profil, ou variantes générées. */
    val sfxBank: SfxBank = SfxBank(),
    /** Webcam de chaque capture (clé : chemin de la capture), voir [WebcamLayout]. */
    val webcams: Map<Path, WebcamFeed> = emptyMap(),
)

/** Fichiers de bruitages disponibles, dans l'ordre où ils serviront. */
data class SfxBank(val whoosh: List<String> = emptyList(), val impact: List<String> = emptyList()) {
    companion object {
        private val AUDIO = setOf("wav", "mp3", "ogg", "flac", "m4a", "aac", "opus")

        /**
         * Fichiers audio d'un dossier, dans un ordre mélangé mais toujours le même (graine fixe) : le montage change
         * de son d'un bruitage à l'autre sans que deux exports des mêmes moments ne sonnent différemment.
         */
        fun list(dir: Path?): List<String> {
            if (dir == null || !Files.isDirectory(dir)) return emptyList()
            val files = Files.list(dir).use { s -> s.filter { Files.isRegularFile(it) && it.extension.lowercase() in AUDIO }.toList() }
            return files.map { it.toString() }.sorted().shuffled(Random(SEED))
        }

        private const val SEED = 7L
    }
}

/**
 * Graphe FFmpeg du montage « story » : une entrée par plan (seek rapide), cadrage fixe alterné, punch-in et secousses
 * par une seule paire scale/crop évaluée à chaque image, flash blanc à l'ouverture de chaque moment ; le son de chaque
 * plan est adouci à ses bords (une coupe au milieu d'un son claque), les plans sont concaténés, puis viennent les
 * bruitages générés (whoosh sur les changements de moment, impact sous les secousses), la musique de fond facultative
 * (baissée sous la voix, coupée sur le pic), la normalisation et le fondu final.
 */
object StoryRenderBuilder {
    /** Le whoosh culmine sur la coupe : il démarre un peu avant. */
    val WHOOSH_LENGTH = 450.milliseconds
    val WHOOSH_PEAK = 300.milliseconds
    private val IMPACT_LENGTH = 600.milliseconds

    /** Effacement du son du jeu pendant un ralenti, une fois joué à sa vitesse. */
    private val SLOW_AUDIO_FADE = 200.milliseconds

    /** Voir MontageRenderBuilder : trames courtes pour qu'une enveloppe de volume ne fasse pas d'escalier. */
    private const val GAIN_FRAMES = "asetnsamples=n=64:p=0"
    private const val AUDIO_FORMAT = "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"

    fun build(request: StoryRenderRequest): RenderCommand {
        val plan = request.plan
        val edit = plan.settings
        val story = edit.story
        val shots = plan.shots
        val offsets = plan.offsets()
        val total = plan.outputDuration

        val args = mutableListOf<String>()
        shots.forEach { shot ->
            val input = request.cuts.input(shot.media, shot.range)
            request.hwaccel?.let { args += listOf("-hwaccel", it) }
            args += listOf("-ss", Durations.ffmpegSecondsPrecise(input.start), "-t", sec(shot.length), "-i", input.path.toString())
        }
        var nextInput = shots.size
        fun input(vararg extra: String): Int {
            args += extra
            return nextInput++
        }
        val sfx = story.sfx
        // Bruitages fournis (dossier ou fichier) : une entrée par fichier ; sinon les variantes générées.
        val bank = request.sfxBank
        val whooshFiles = bank.whoosh.ifEmpty { listOfNotNull(sfx.whooshFile) }
        val impactFiles = bank.impact.ifEmpty { listOfNotNull(sfx.impactFile) }
        val whooshSources = if (!sfx.enabled) emptyList() else whooshFiles.map { "[${input("-i", it)}:a]" }.ifEmpty { WHOOSHES }
        val impactSources = if (!sfx.enabled) emptyList() else impactFiles.map { "[${input("-i", it)}:a]" }.ifEmpty { IMPACTS }
        // La musique tourne en boucle : un montage plus long qu'elle n'y perd pas son fond sonore.
        val musicInput = story.music.file?.let { input("-stream_loop", "-1", "-i", it) }

        val frames = frameCounts(plan)
        val (w, h) = RenderCommandBuilder.outputSize(request.format, shots.first().media, edit)
        val camBox = if (request.webcams.isEmpty()) null else WebcamLayout.target(request.format, w, h, edit, shots.first().media)
        val graph = mutableListOf<String>()
        // Instants des effets passés à l'écran (ralenti compris) : le reste du graphe ne connaît que le temps de sortie.
        val screen = shots.map(::onScreen)
        shots.forEachIndexed { i, source ->
            val shot = screen[i]
            val fits = RenderCommandBuilder.outputSize(request.format, shot.media, edit) == w to h
            // HUD recollé en 9:16 : empilé sous l'image, recollé fixe après le punch-in et la secousse (HudPin).
            val cam = if (fits) WebcamLayout.input(args, request.webcams, source.media, source.range.start, source.length, edit, camBox) else null
            // Capture sans webcam : le jeu reprend toute l'image (WebcamLayout.forClip).
            val own = WebcamLayout.forClip(edit, cam)
            val targets = if (fits) RenderCommandBuilder.hudTargets(request.format, shot.media, own) else emptyList()
            graph += RenderCommandBuilder.videoChain(i, shot.media, request.format, own, "g$i", pinHud = targets.isNotEmpty() || cam != null, webcam = cam)
            val sized = if (fits) {
                "g$i"
            } else {
                graph += "[g$i]scale=$w:$h:force_original_aspect_ratio=decrease:flags=lanczos,pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1[z$i]"
                "z$i"
            }
            // Webcam sortie de la trame avant punch-in et secousse, reposée sur la vidéo finie (WebcamLayout).
            val (base, camLabel) = WebcamLayout.detach(graph, slowVideo(graph, i, sized, source, edit.fps), cam, camBox, targets.sumOf { it.h }, w, h, "wd$i")
            val effects = mutableListOf<String>()
            val motion = framing(shot, w, h, story.punchIn.amount, story.punchIn.ramp, story.shake.amplitude, story.shake.duration, story.shake.frequency)
            // Sous-titres et libellés par-dessus le HUD recollé.
            val start = HudPin.statements(base, emptyList(), motion, targets, w, h, "hp$i")?.let { (lines, out) ->
                graph += lines
                out
            } ?: base.also { effects += motion }
            // Après le cadrage : le texte ne suit ni le zoom ni la secousse.
            val captionY = if (request.format == OutputFormat.VERTICAL) story.captions.verticalY else story.captions.y
            shot.captions.forEach { effects += Captions.drawText(it, story.captions, w, h, captionY, edit.safeArea) }
            val labels = story.labels
            val labelY = if (request.format == OutputFormat.VERTICAL) labels.verticalY else labels.y
            shot.labels.forEach { (at, text) ->
                val end = minOf(at + labels.duration, shot.outputLength)
                effects += Captions.drawLabel(text, TimeRange(at, end), story.captions.font, labels.size, labels.color, w, h, labelY, story.captions.pop, edit.safeArea)
            }
            if (story.transition.flash && shot.role == ShotRole.OPENING && i > 0) {
                effects += "fade=t=in:st=0:d=${sec(story.transition.flashDuration)}:color=white"
            }
            // Longueur en images, pas en durée : `trim=duration` gardait l'image entamée en fin de plan, une image de
            // trop par plan dont la longueur ne tombe pas sur la grille (10 plans de 1,017 s à 30 img/s : 310 images
            // pour 10,17 s de son). L'image répétée en fin de source (`tpad`) couvre un plan qui en manquerait une.
            effects += "tpad=stop_mode=clone:stop=1"
            effects += "setpts=PTS-STARTPTS"
            effects += "trim=end_frame=${frames[i]}"
            effects += "setpts=N/(${edit.fps}*TB)"
            // Le zoom arrondit largeur et hauteur chacune à un nombre pair : leur rapport n'est plus exact et `scale`
            // compense par la forme des pixels (SAR), que `crop` garde. Sans remise à 1:1, concat refuse le plan.
            effects += "setsar=1"
            effects += "format=yuv420p"
            effects += "settb=AVTB"
            graph += "[$start]${effects.joinToString(",")}[v$i]"
            camBox?.let { WebcamLayout.finish(graph, camLabel, it, emptyList(), frames[i], edit.fps, "wc$i", request.format, edit) }
            graph += audioChain(graph, i, source, edit.audioIndices(AudioTracks.of(shot.media.audio, request.audioLayout), shot.range.start + shot.range.length / 2), story.transition.audioFade)
        }
        graph += shots.indices.joinToString("") { "[v$it][a$it]" } + "concat=n=${shots.size}:v=1:a=1[vcat][acat]"

        val fadeOut = minOf(story.fadeOut, total / 4)
        val video = WebcamLayout.overlay(graph, "vcat", if (camBox != null) shots.indices.map { "wc$it" } else emptyList(), camBox)
        graph += "[$video]" + (if (fadeOut.isPositive()) "fade=t=out:st=${sec(total - fadeOut)}:d=${sec(fadeOut)}," else "") + "format=yuv420p[vstory]"

        // --- bruitages : whoosh sur chaque changement de moment, impact sous chaque secousse
        val mixInputs = mutableListOf("[acat]")
        if (sfx.enabled) {
            val whooshes = shots.indices.filter { shots[it].role == ShotRole.OPENING && it > 0 }
                .map { (offsets[it] - WHOOSH_PEAK).coerceAtLeast(Duration.ZERO) }
            val impacts = shots.indices.flatMap { i -> screen[i].shakes.map { offsets[i] + it } }
            mixInputs += placeSfx(graph, "wh", whooshes, sfx.whooshVolume, whooshSources, WHOOSH_LENGTH)
            mixInputs += placeSfx(graph, "im", impacts, sfx.impactVolume, impactSources, IMPACT_LENGTH)
        }

        // Cartes d'ouverture et de fin, posées avant la normalisation : le volume se juge sur la vidéo entière.
        val (introStill, outroStill) = IntroOutroCards.stills(plan.moments)
        val cardRequest = CardRequest.of(edit, w, h, introStill, outroStill)
        // Carte de fin : la musique continue sous elle et s'y éteint, sans le fondu de fin du reste du son.
        val outroMusic = if (musicInput != null) IntroOutroCards.outroLength(cardRequest) else Duration.ZERO

        // --- musique de fond : baissée sous la voix, coupée sur le pic de chaque moment
        if (musicInput != null) {
            val music = story.music
            val voice = shots.indices.flatMap { i -> screen[i].voice.map { TimeRange(offsets[i] + it.start, offsets[i] + it.end) } }
            val drops = if (music.dropOut) shots.indices.flatMap { i -> screen[i].drops.map { offsets[i] + it } } else emptyList()
            val volume = "volume='${musicVolume(music.volume, music.underVoice, voice, drops, music.dropLength)}':eval=frame"
            graph += if (outroMusic.isPositive()) {
                "[$musicInput:a]asetpts=PTS-STARTPTS,$AUDIO_FORMAT,atrim=duration=${sec(total + outroMusic)},$GAIN_FRAMES,$volume," +
                    "asplit=2[musicall][musicrest];[musicall]atrim=duration=${sec(total)}[music];" +
                    "[musicrest]atrim=start=${sec(total)},asetpts=PTS-STARTPTS[musicoutro]"
            } else {
                "[$musicInput:a]asetpts=PTS-STARTPTS,$AUDIO_FORMAT,atrim=duration=${sec(total)},$GAIN_FRAMES,$volume[music]"
            }
            if (!outroMusic.isPositive()) mixInputs += "[music]"
        }

        val audioTail = (if (fadeOut.isPositive()) "afade=t=out:st=${sec(total - fadeOut)}:d=${sec(fadeOut)}," else "") + "anull"
        val faded = if (outroMusic.isPositive()) "astorybase" else "astory"
        graph += if (mixInputs.size == 1) {
            "[acat]$audioTail[$faded]"
        } else {
            mixInputs.joinToString("") + "amix=inputs=${mixInputs.size}:normalize=0:duration=first,$audioTail[$faded]"
        }
        // La musique rejoint le mélange après le fondu de fin : elle file sur la carte de fin.
        if (outroMusic.isPositive()) graph += "[astorybase][music]amix=inputs=2:normalize=0:duration=first[astory]"
        val cards = IntroOutroCards.append(args, graph, "vstory", "astory", cardRequest, "musicoutro".takeIf { outroMusic.isPositive() })
        graph += "[${cards.video}]format=yuv420p[vout]"
        graph += "[${cards.audio}]" + (edit.loudnessLufs?.let { "loudnorm=I=${fmt(it, 1)}:TP=-1.5:LRA=11," } ?: "") + "aresample=48000[aout]"

        args += listOf(request.filterScriptOption, request.filterScript.toString(), "-map", "[vout]", "-map", "[aout]")
        args += request.encoder.videoArgs
        args += listOf("-c:a", "aac", "-b:a", request.audioBitrate, "-ar", "48000", "-movflags", "+faststart", "-progress", "pipe:1", "-y", request.output.toString())
        return RenderCommand(
            FfmpegCommand(args, "rendu story ${request.format.label} (${plan.moments.size} moments, ${shots.size} plans, ${request.encoder.name})"),
            graph.joinToString(";\n") + "\n",
            total + cards.added,
        )
    }

    /**
     * Nombre d'images de chaque plan, arrondi sur la position cumulée et non plan par plan : la vidéo ne s'écarte
     * jamais de plus d'une demi-image du son (coupé à la durée exacte de chaque plan), quel que soit le nombre de coupes.
     */
    internal fun frameCounts(plan: StoryPlan): List<Int> {
        val fps = plan.settings.fps
        val bounds = (plan.offsets() + plan.outputDuration).map { (it.inWholeMicroseconds * fps / 1_000_000.0).roundToLong() }
        return bounds.zipWithNext { a, b -> (b - a).toInt().coerceAtLeast(1) }
    }

    /** Extraits lus par le rendu : ce que le pré-découpage doit préparer. */
    fun sourceCuts(plan: StoryPlan): List<SourceCut> = plan.shots.map { SourceCut(it.media, it.range) }

    /** Whoosh : bruit rose filtré, qui enfle jusqu'à la coupe puis retombe vite. */
    /**
     * Variantes générées, utilisées à tour de rôle quand aucun fichier n'est fourni : whooshes plus ou moins aigus et
     * longs, impacts plus ou moins graves.
     */
    val WHOOSHES = listOf(
        WHOOSH_SOURCE_1,
        "anoisesrc=d=0.40:c=pink:r=48000:a=0.8,bandpass=f=2200:t=q:w=0.9,afade=t=in:d=0.28:curve=exp,afade=t=out:st=0.28:d=0.12",
        "anoisesrc=d=0.50:c=brown:r=48000:a=0.9,bandpass=f=900:t=q:w=0.6,afade=t=in:d=0.32:curve=exp,afade=t=out:st=0.32:d=0.18",
    )
    val IMPACTS = listOf(
        IMPACT_SOURCE_1,
        "aevalsrc=exprs='sin(2*PI*(38+70*exp(-t*22))*t)*exp(-t*6)':s=48000:d=0.6",
        "aevalsrc=exprs='sin(2*PI*(55+120*exp(-t*35))*t)*exp(-t*9)':s=48000:d=0.6",
    )

    internal const val WHOOSH_SOURCE_1 = "anoisesrc=d=0.45:c=pink:r=48000:a=0.8,bandpass=f=1400:t=q:w=0.7," +
        "afade=t=in:d=0.3:curve=exp,afade=t=out:st=0.3:d=0.15"

    /** Impact : une sinusoïde grave dont la hauteur plonge, qui s'éteint en un peu plus d'une demi-seconde. */
    internal const val IMPACT_SOURCE_1 = "aevalsrc=exprs='sin(2*PI*(45+90*exp(-t*28))*t)*exp(-t*7)':s=48000:d=0.6"

    /**
     * Pose un bruitage à chaque instant de [at] et renvoie les labels à mixer. [source] est soit un label d'entrée
     * (fichier fourni), soit la description d'une source générée.
     */
    fun placeSfx(graph: MutableList<String>, prefix: String, at: List<Duration>, volume: Double, sources: List<String>, maxLength: Duration): List<String> {
        if (at.isEmpty() || volume <= 0.0 || sources.isEmpty()) return emptyList()
        // Chaque source à son tour : deux bruitages voisins ne sont jamais le même son (dès qu'il y en a deux).
        val uses = at.indices.groupBy { it % sources.size }
        for ((j, placements) in uses) {
            val source = sources[j]
            val chain = if (source.startsWith("[")) "${source}asetpts=PTS-STARTPTS,atrim=duration=${sec(maxLength * 3)}," else "$source,"
            graph += "$chain$AUDIO_FORMAT,volume=${fmt(volume, 3)},asplit=${placements.size}" +
                placements.joinToString("") { "[${prefix}s$it]" }
        }
        return at.mapIndexed { k, t ->
            val ms = t.inWholeMilliseconds
            graph += "[${prefix}s$k]adelay=$ms|$ms[${prefix}$k]"
            "[${prefix}$k]"
        }
    }

    /**
     * Cadrage d'un plan, en un seul scale + crop évalués à chaque image : zoom fixe (jump cut alterné), punch-in
     * pendant les réactions (montée de [ramp], retour à la fin de la réaction), secousse amortie sur les impacts. La
     * secousse agrandit l'image juste assez pour que le déplacement ne découvre jamais de bord noir. Chaîne vide quand
     * le plan est en plein cadre, sans effet.
     */
    internal fun framing(shot: StoryShot, w: Int, h: Int, punch: Double, ramp: Duration, amplitude: Double, shakeLength: Duration, frequency: Double): List<String> {
        val punches = if (punch > 0) shot.punchIns else emptyList()
        val shakes = if (amplitude > 0) shot.shakes else emptyList()
        if (shot.zoom == 1.0 && punches.isEmpty() && shakes.isEmpty()) return emptyList()

        val r = num(secs(ramp).coerceAtLeast(0.001))
        val punchTerms = punches.map { p ->
            val s = num(secs(p.start))
            val e = num(secs(p.end))
            // Monte en [ramp] au début de la réaction, redescend en [ramp] à sa fin (sans effet si le plan coupe avant).
            "min(max((t-$s)/$r\\,0)\\,1)*min(max(($e+$r-t)/$r\\,0)\\,1)"
        }
        val d = secs(shakeLength).coerceAtLeast(0.001)
        val shakeEnv = shakes.map { k ->
            val tk = num(secs(k))
            "if(between(t\\,$tk\\,$tk+${num(d)})\\,exp(-(t-$tk)*${num(5 / d)})\\,0)"
        }
        val punchExpr = if (punchTerms.isEmpty()) "0" else maxOfAll(punchTerms)
        val shakeExpr = if (shakeEnv.isEmpty()) "0" else shakeEnv.joinToString("+")
        // Marge de la secousse : 2,5 amplitudes, de quoi absorber le déplacement dans les deux sens.
        val zoom = "(${num(shot.zoom)}*(1+${num(punch)}*$punchExpr)*(1+${num(amplitude * 2.5)}*min($shakeExpr\\,1)))"
        // Recadrage recentré à chaque image (voir ZoomCrop : `iw` resterait celui de la première image).
        if (shakes.isEmpty()) return ZoomCrop.filters(w, h, zoom, "bicubic")
        val amp = num(amplitude * h)
        val f = num(2 * Math.PI * frequency)
        val dx = "$amp*sin($f*t)*($shakeExpr)"
        val dy = "$amp*cos(${num(2 * Math.PI * frequency * 1.3)}*t)*($shakeExpr)"
        return ZoomCrop.filters(w, h, zoom, "bicubic", dx, dy)
    }

    /**
     * Son d'un plan : pistes choisies par leur rôle, fondu très court à chaque bord (une coupe au milieu d'un son
     * claque), longueur forcée à celle du plan pour que la synchro ne dérive pas au fil des coupes.
     */
    private fun audioChain(graph: MutableList<String>, i: Int, shot: StoryShot, streams: List<Int>, fade: Duration): String {
        val length = shot.outputLength
        val f = minOf(fade, length / 4)
        val fades = if (f.isPositive()) "afade=t=in:d=${sec(f)},afade=t=out:st=${sec(length - f)}:d=${sec(f)}," else ""
        val tail = "$AUDIO_FORMAT,apad,atrim=duration=${sec(length)},${fades}asetpts=PTS-STARTPTS[a$i]"
        val source = when (streams.size) {
            0 -> return "anullsrc=r=48000:cl=stereo,$tail"
            1 -> "[$i:a:${streams[0]}]asetpts=PTS-STARTPTS,"
            else -> streams.joinToString("") { "[$i:a:$it]" } + "amix=inputs=${streams.size}:normalize=0:duration=longest,"
        }
        if (shot.slow == null) return source + tail

        // Ralenti : le son garde sa vitesse (un tir étiré sonne faux) puis s'efface, le silence comble le reste du
        // ralenti. Avant et après, il est lu tel quel.
        val parts = speedParts(shot)
        graph += "$source$AUDIO_FORMAT,asplit=${parts.size}" + parts.indices.joinToString("") { "[x${i}s$it]" }
        parts.forEachIndexed { p, (range, factor) ->
            val cut = "[x${i}s$p]atrim=start=${sec(range.start)}:end=${sec(range.end)},asetpts=PTS-STARTPTS"
            graph += if (factor == 1.0) {
                "$cut[x${i}p$p]"
            } else {
                val out = range.length / factor
                val fadeLength = minOf(SLOW_AUDIO_FADE, range.length)
                "$cut,afade=t=out:st=${sec(range.length - fadeLength)}:d=${sec(fadeLength)},apad=whole_dur=${sec(out)},atrim=duration=${sec(out)}[x${i}p$p]"
            }
        }
        return parts.indices.joinToString("") { "[x${i}p$it]" } + "concat=n=${parts.size}:v=0:a=1,$tail"
    }

    /**
     * Vidéo d'un plan ralenti : découpée en portions à vitesse constante, la portion lente étirée (`setpts`) puis
     * ramenée à la cadence du montage. Renvoie le label à suivre (celui d'entrée si le plan n'est pas ralenti).
     */
    private fun slowVideo(graph: MutableList<String>, i: Int, input: String, shot: StoryShot, fps: Int): String {
        if (shot.slow == null) return input
        val parts = speedParts(shot)
        graph += "[$input]split=${parts.size}" + parts.indices.joinToString("") { "[r${i}s$it]" }
        parts.forEachIndexed { p, (range, factor) ->
            val pts = if (factor == 1.0) "setpts=PTS-STARTPTS" else "setpts=(PTS-STARTPTS)/${num(factor)},fps=$fps"
            graph += "[r${i}s$p]trim=start=${sec(range.start)}:end=${sec(range.end)},$pts[r${i}p$p]"
        }
        graph += parts.indices.joinToString("") { "[r${i}p$it]" } + "concat=n=${parts.size}:v=1:a=0[r$i]"
        return "r$i"
    }

    /** Portions à vitesse constante d'un plan ralenti (relatives à son début, en temps source), sans portion vide. */
    internal fun speedParts(shot: StoryShot): List<Pair<TimeRange, Double>> {
        val slow = shot.slow ?: return listOf(TimeRange(Duration.ZERO, shot.length) to 1.0)
        return listOf(
            TimeRange(Duration.ZERO, slow.start) to 1.0,
            slow to shot.slowFactor,
            TimeRange(slow.end, shot.length) to 1.0,
        ).filter { it.first.length.isPositive() }
    }

    /** Plan dont tous les instants d'effets sont passés à l'écran (voir [StoryShot.toOutput]). */
    internal fun onScreen(shot: StoryShot): StoryShot = if (shot.slow == null) {
        shot
    } else {
        shot.copy(
            punchIns = shot.punchIns.map(shot::toOutput),
            shakes = shot.shakes.map(shot::toOutput),
            drops = shot.drops.map(shot::toOutput),
            voice = shot.voice.map(shot::toOutput),
            captions = shot.captions.map { it.mapTimes(shot::toOutput) },
            labels = shot.labels.map { (at, text) -> shot.toOutput(at) to text },
        )
    }

    /**
     * Volume de la musique de fond : [base], baissé à [under] pendant la voix, et à zéro sur chaque pic ([drops]) le
     * temps de [dropLength] — la coupe est franche (c'est elle qui fait l'effet), la reprise se fait en fondu.
     */
    internal fun musicVolume(base: Double, under: Double, voice: List<TimeRange>, drops: List<Duration>, dropLength: Duration): String {
        val attack = 80.milliseconds
        val release = 250.milliseconds
        val duck = if (voice.isEmpty()) num(base) else "${num(base)}-${num(base - under)}*(" +
            maxOfAll(voice.map { envelope(it, attack, release) }) + ")"
        if (drops.isEmpty()) return duck
        val silence = maxOfAll(drops.map { envelope(TimeRange(it, it + dropLength), 20.milliseconds, 600.milliseconds) })
        return "($duck)*(1-($silence))"
    }

    /**
     * Maximum de [terms] pour une expression de FFmpeg, en arbre équilibré : `max(max(a,b),max(c,d))`. En chaîne
     * (`max(max(max(a,b),c),d)`), FFmpeg refuse l'expression dès une centaine de termes (« Error when evaluating the
     * volume expression ») : la musique d'une partie entière montée passait sous ~400 prises de parole (vidéo des
     * réactions du 29/11). En arbre, 400 termes ne font que 9 niveaux.
     */
    fun maxOfAll(terms: List<String>): String {
        require(terms.isNotEmpty()) { "maxOfAll : aucun terme" }
        var level = terms
        while (level.size > 1) level = level.chunked(2).map { if (it.size == 2) "max(${it[0]}\\,${it[1]})" else it[0] }
        return level[0]
    }

    /** Trapèze : 0 hors de [range], 1 dedans, montée de [attack] avant, descente de [release] après. */
    internal fun envelope(range: TimeRange, attack: Duration, release: Duration): String {
        val from = (range.start - attack).coerceAtLeast(Duration.ZERO)
        val rise = (range.start - from).coerceAtLeast(1.milliseconds)
        val fall = release.coerceAtLeast(1.milliseconds)
        val up = "min(max((t-${sec(from)})/${num(secs(rise))}\\,0)\\,1)"
        val down = "min(max((${sec(range.end + fall)}-t)/${num(secs(fall))}\\,0)\\,1)"
        return "$up*$down"
    }

    private fun sec(d: Duration) = Durations.ffmpegSeconds(d)

    private fun secs(d: Duration) = d.inWholeMicroseconds / 1e6

    private fun num(v: Double) = fmt(v, 4)

    private fun fmt(v: Double, digits: Int) = String.format(Locale.ROOT, "%.${digits}f", v)
}
