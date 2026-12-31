package dev.highlights.montage

import dev.highlights.editing.story.TextMeasure
import dev.highlights.core.ffmpeg.EncoderProfile
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.model.ColorBoost
import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.EditSettings
import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.GameAudio
import dev.highlights.core.model.MontageAudio
import dev.highlights.core.model.OutputFormat
import dev.highlights.core.model.SafeArea
import dev.highlights.core.model.SlowAudio
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.WhipPanEffect
import dev.highlights.core.serialization.Durations
import dev.highlights.editing.CardRequest
import dev.highlights.editing.CardStill
import dev.highlights.editing.IntroOutroCards
import dev.highlights.editing.MusicLeadIn
import dev.highlights.editing.RenderCommand
import dev.highlights.editing.RenderPart
import dev.highlights.editing.HudPin
import dev.highlights.editing.WebcamLayout
import dev.highlights.editing.RenderCommandBuilder
import dev.highlights.editing.ZoomCrop
import dev.highlights.editing.SourceCut
import dev.highlights.editing.SourceCuts
import dev.highlights.editing.story.StoryRenderBuilder
import dev.highlights.editing.story.VideoFonts
import dev.highlights.export.LoudnessMaster
import java.nio.file.Path
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

data class MontageRenderRequest(
    val plan: MontagePlan,
    val format: OutputFormat,
    val edit: EditSettings,
    val encoder: EncoderProfile,
    val output: Path,
    val filterScript: Path,
    val audioBitrate: String = "192k",
    val hwaccel: String? = null,
    /** Pré-découpes des extraits, lues à la place des sources. Voir [SourceCuts]. */
    val cuts: SourceCuts = SourceCuts.NONE,
    /** Indices de pistes imposés par le profil ; vide = rôles déduits de la capture. */
    val audioLayout: AudioLayout = AudioLayout(),
    /** Option de lecture du graphe depuis un fichier, selon la version de FFmpeg (voir [FfmpegService.filterScriptOption]). */
    val filterScriptOption: String = FfmpegService.FILTER_COMPLEX_FROM_FILE,
    /** Rotation de la caméra de chaque plan, pour le flou par vecteurs (voir [CameraMotion]) ; vide : pas de ce flou. */
    val motion: List<MotionTrack?> = emptyList(),
    /** Souffles des whip pans pris dans `whip.sounds`, dans l'ordre où ils serviront ; vide : souffles générés. */
    val whooshFiles: List<String> = emptyList(),
    /** Options de décodage ajoutées devant chaque extrait (aperçu : voir [MontagePreview.DECODE]). */
    val decodeOptions: List<String> = emptyList(),
    /** Montage des réactions : sous-titres de chaque plan, en temps de la source (voir [ReactionRender.transcribe]). */
    val captions: List<List<dev.highlights.editing.story.Caption>> = emptyList(),
    /** Score des rounds de chaque capture, pour le bandeau de score ([RoundScoreBanner]) ; vide : pas de bandeau. */
    val roundScores: RoundScores = RoundScores.NONE,
    /** Webcam de chaque capture (clé : chemin de la capture), voir [WebcamLayout]. */
    val webcams: Map<java.nio.file.Path, dev.highlights.core.model.WebcamFeed> = emptyMap(),
    /** Volume final mis au niveau après le rendu ([dev.highlights.export.LoudnessMaster]) : son sans perte, sans `loudnorm`. */
    val master: Boolean = false,
    /** Couleurs de chaque plan, réglées sur son image et ses voisins ([ClipTones]) ; vide : celles du réglage partout. */
    val colors: List<ColorBoost> = emptyList(),
    /** Montage sans les voix : pistes du jeu de chaque plan ([GameSound]) ; null : le son habituel. */
    val gameTracks: GameTracks? = null,
    /** Plans rendus ensemble (voir [MontageRenderBuilder.batchFor]) ; 0 : tout le montage en une commande. */
    val batch: Int = 0,
)

/**
 * Graphe FFmpeg du montage : une entrée par clip (seek rapide), ralenti et rampes de vitesse par découpe + étirement des
 * horodatages, zoom « punch » et textes aux kills, flash blanc à chaque coupe, image gelée si la source ne couvre pas
 * le slot, concaténation vidéo et fondu au noir final ; le son du jeu de chaque clip est posé à son décalage et mixé
 * (il peut déborder un peu sur le plan suivant pour finir un kill ou une phrase), puis mixé avec la musique (jeu au
 * premier plan pendant les kills et les réactions, musique baissée sous la voix ; ou, en mode « kills », le son du
 * kill seul avec la musique baissée dessous), dans le rapport choisi par `audio.balance`. Les frontières suivent les
 * temps réels de la musique, arrondis à l'image.
 */
object MontageRenderBuilder {
    private val KILL_AUDIO_BEFORE = 150.milliseconds
    private val KILL_AUDIO_AFTER = 600.milliseconds
    private val TEXT_DURATION = 900.milliseconds

    /**
     * Découpe le son en trames de 64 échantillons (1,3 ms) avant une enveloppe de volume : `volume` n'évalue son
     * expression qu'une fois par trame, et sur les trames de 1024 échantillons d'un AAC une rampe de 80 ms devient un
     * escalier de 4 marches, qui claque à chaque kill quand le jeu part du silence ou que la musique plonge dessous.
     * `p=0` : la dernière trame n'est pas complétée de silence, la durée ne bouge pas.
     */
    private const val GAIN_FRAMES = "asetnsamples=n=64:p=0"

    /** Au-delà, l'image est rendue par lots de plans. */
    private const val MAX_TOGETHER = 40
    private const val BATCH = 24

    /**
     * Plans par lot pour un montage de [clips] plans ; 0 : une seule commande. FFmpeg ouvre toutes ses entrées d'un
     * coup et garde les images de celles qui attendent leur tour : 177 plans en 3440x1440 prenaient 11 Go au départ,
     * 15 Go à mi-parcours, et le rendu a dû être arrêté avant de remplir les 32 Go du PC (30/12). Pas avec une webcam,
     * dont l'image se pose sur le montage entier.
     */
    fun batchFor(clips: Int, webcams: Boolean): Int = if (clips > MAX_TOGETHER && !webcams) BATCH else 0

    /** Lots de tailles voisines : le dernier n'est jamais un plan seul, plus court que le fondu final. */
    internal fun batches(clips: Int, size: Int): List<IntRange> {
        val count = (clips + size - 1) / size
        return List(count) { k -> (clips * k / count) until (clips * (k + 1) / count) }
    }

    fun build(request: MontageRenderRequest): RenderCommand {
        val plan = request.plan
        val settings = plan.settings
        val edit = request.edit.copy(fps = request.edit.fps)
        val clips = plan.clips
        val fps = request.edit.fps
        val leads = leads(plan, fps)
        val boundaries = boundaries(plan, fps, leads)
        val offsets = boundaries.dropLast(1).map { (it * 1_000_000 / fps).microseconds }
        val total = (boundaries.last() * 1_000_000 / fps).microseconds
        val audio = settings.audio
        val bleeds = bleeds(plan, fps)
        val flashes = flashes(plan)
        val whips = whips(plan)
        val zooms = zooms(plan)
        // Montage des morts : un texte par mort (OUPS, RIP…), le même pour la même mort d'un rendu à l'autre.
        val failTexts = if (settings.fails.enabled && settings.text.enabled) FailLabels.assign(clips, FailLabels.available(settings.fails)) else clips.map { null }

        val args = mutableListOf<String>()
        val batched = request.batch > 0
        // Par lots : la commande finale ne lit que le son des extraits, chaque lot leur image.
        val clipInputs = clips.mapIndexed { i, clip ->
            val range = sourceRange(clip, bleeds[i], leads[i])
            val input = request.cuts.input(clip.group.media, range)
            listOf("-ss", Durations.ffmpegSecondsPrecise(input.start), "-t", sec(range.length), "-i", input.path.toString())
        }
        val decode = request.hwaccel?.let { listOf("-hwaccel", it) }.orEmpty() + request.decodeOptions
        clipInputs.forEach { args += (if (batched) listOf("-vn") else decode) + it }
        val pictures = mutableListOf<List<String>>()
        val musicInput = clips.size
        // Carte de fin : la musique continue sous elle et s'y éteint, au lieu de finir en fondu avec la dernière image.
        val outroMusic = IntroOutroCards.outroLength(CardRequest.of(request.edit, 0, 0))
        args += listOf("-ss", sec(plan.musicStart), "-t", sec(total + outroMusic + plan.period), "-i", plan.music.file.toString())
        // Souffles fournis : une entrée par fichier servi, à la suite de la musique.
        val whooshCount = if (settings.whip.whoosh > 0) whips.count { it != null } else 0
        val whooshSources = request.whooshFiles.take(whooshCount).mapIndexed { j, file ->
            args += listOf("-i", file)
            "[${musicInput + 1 + j}:a]"
        }.ifEmpty { StoryRenderBuilder.WHOOSHES }

        val graph = mutableListOf<String>()
        val musicDuck = mutableListOf<TimeRange>()

        // Taille commune à tout le montage, prise sur la première capture : les suivantes y sont ramenées, avec des
        // bandes noires si leur format diffère. Sans cela, un montage mélangeant du 1080p et du 1440p (ou du 16:9 et
        // de l'ultrawide) échouerait au moment de concaténer des images de tailles différentes.
        val (w, h) = RenderCommandBuilder.outputSize(request.format, clips.first().group.media, edit)
        val camBox = if (request.webcams.isEmpty()) null else WebcamLayout.target(request.format, w, h, edit, clips.first().group.media)
        val blend = settings.motionBlur.blendFrames(fps)
        val cutFrames = settings.motionBlur.cutFrames(fps)

        clips.forEachIndexed { i, clip ->
            val pictureFrom = graph.size
            val media = clip.group.media
            val colors = RenderCommandBuilder.grade((request.colors.getOrNull(i) ?: settings.colors).grade()).removeSuffix(",")
            val lead = leads[i]
            val frames = (boundaries[i + 1] - boundaries[i]).toInt()
            val length = (frames.toLong() * 1_000_000 / fps).microseconds
            // La coupe avance de quelques images, le contenu du plan la suit : le kill reste sur son temps.
            val outKills = clip.outputKills().map { it + lead }
            val parts = speedParts(clip, lead)

            // --- vidéo : géométrie du format (recadrage 9:16 + HUD), puis ralenti et rampes
            val own = RenderCommandBuilder.outputSize(request.format, media, edit)
            // HUD recollé en 9:16 (bandeau, killfeed, bloc du bas) : empilé sous l'image, recollé fixe après zoom et
            // flous, sous couleurs, textes et compteur (HudPin). Seulement quand le plan a déjà la taille du montage.
            val cam = if (own == w to h) sourceRange(clip, bleeds[i], leads[i]).let { WebcamLayout.input(args, request.webcams, media, it.start, it.length, edit, camBox) } else null
            // Capture sans webcam : le jeu reprend toute l'image (WebcamLayout.forClip) ; HUD et zoom suivent ce cadre.
            val clipEdit = WebcamLayout.forClip(edit, cam)
            val targets = if (own == w to h) RenderCommandBuilder.hudTargets(request.format, media, clipEdit) else emptyList()
            graph += RenderCommandBuilder.videoChain(i, media, request.format, clipEdit, "g$i", pinHud = targets.isNotEmpty() || cam != null, webcam = cam)
            val sized = if (own == w to h) {
                "g$i"
            } else {
                graph += "[g$i]scale=$w:$h:force_original_aspect_ratio=decrease:flags=lanczos," +
                    "pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1[z$i]"
                "z$i"
            }
            val base = if (parts.size > 1) {
                graph += "[$sized]split=${parts.size}" + parts.indices.joinToString("") { "[g${i}s$it]" }
                parts.forEachIndexed { p, part ->
                    // Sans interpolation, ralentir répète les images de la source ; minterpolate en calcule de nouvelles,
                    // au prix d'un rendu bien plus lent — réservé aux portions effectivement ralenties.
                    // Recherche `epzs` bornée : deux fois plus vite que `aobmc:bidir:vsbmc` (27 s contre 59 s pour 0,8 s de source
                    // en 1080x1920, le 28/12), et des images intermédiaires aussi nettes.
                    val smooth = settings.slowMotion.interpolate ||
                        (settings.slowMotion.interpolateDrop && clip.slot.dropBeat != null && (media.video?.fps ?: 0.0) * part.factor < edit.fps * 0.9)
                    val resample = if (smooth && part.factor < 1.0) {
                        "minterpolate=fps=${edit.fps}:mi_mode=mci:mc_mode=obmc:me_mode=bilat:me=epzs:search_param=16"
                    } else {
                        "fps=${edit.fps}"
                    }
                    val pts = if (part.factor == 1.0) "setpts=PTS-STARTPTS" else "setpts=(PTS-STARTPTS)/${num(part.factor)},$resample"
                    graph += "[g${i}s$p]trim=start=${sec(part.from)}:end=${sec(part.to)},$pts[g${i}p$p]"
                }
                graph += parts.indices.joinToString("") { "[g${i}p$it]" } + "concat=n=${parts.size}:v=1:a=0[s$i]"
                "s$i"
            } else {
                sized
            }

            // Avant les effets qui bougent l'image (zoom, flous) : le gel du début ; ces effets ; puis le reste.
            val pre = mutableListOf<String>()
            val motion = mutableListOf<String>()
            // Source trop courte pour le slot : image gelée avant / après.
            if (clip.padBefore.isPositive()) pre += "tpad=start_mode=clone:start_duration=${sec(clip.padBefore)}"
            // Le dernier kill du clip est celui calé sur le temps : c'est lui qui mérite le zoom en priorité.
            val zoomKills = if (settings.zoom.onEveryKill) outKills else outKills.takeLast(1)
            if (settings.zoom.enabled && zooms[i] && zoomKills.isNotEmpty()) {
                val decay = settings.zoom.decay.inWholeMicroseconds / 1e6
                val punch = "${num(settings.zoom.amount)}*(" + zoomKills.joinToString("+") { k ->
                    val tk = sec(k)
                    "if(gte(t\\,$tk)\\,exp(-(t-$tk)/${num(decay)})\\,0)"
                } + ")"
                // Approche : montée en douceur (carré du temps) jusqu'au kill, puis retombée avec le punch.
                // Partie rapide de la musique (FastSections) : l'approche du rythme rapide, même si le montage n'en a pas.
                val approachAmount = if (clip.fastPart) settings.fast.zoomApproach else settings.zoom.approach
                val approachLead = if (clip.fastPart) settings.fast.zoomApproachLead else settings.zoom.approachLead
                val approach = approachAmount.takeIf { it > 0 }?.let { a ->
                    val lead = approachLead.inWholeMicroseconds / 1e6
                    "+${num(a)}*(" + zoomKills.joinToString("+") { k ->
                        val tk = sec(k)
                        val from = num((k.inWholeMicroseconds / 1e6 - lead).coerceAtLeast(0.0))
                        "if(lt(t\\,$tk)\\,if(gte(t\\,$from)\\,pow((t-$from)/${num(lead)}\\,2)\\,0)\\,exp(-(t-$tk)/${num(decay)}))"
                    } + ")"
                } ?: ""
                val z = "(1+$punch$approach)"
                // Recadrage recentré à chaque image (voir ZoomCrop : `iw` resterait celui de la première image).
                // Vers le réticule réel : le centre de la capture, qui n'est plus au centre du cadre si le 9:16 est décalé.
                // Ou la hauteur choisie par le profil (vertical.zoomFocus) : VALORANT vise sous le réticule, l'icône du kill reste dans l'image.
                val (fx, fy) = RenderCommandBuilder.zoomFocus(request.format, media, clipEdit)
                motion += ZoomCrop.filters(w, h, z, settings.zoom.scaleFlags, focusX = fx, focusY = fy)
            }
            // Flou de mouvement après le zoom : le punch-in traîne lui aussi ; avant textes et flash, qui restent nets.
            if (blend > 1) motion += "tmix=frames=$blend"
            // Flou par vecteurs : une traînée dans le sens où le décor glisse, de la longueur parcourue.
            val track = request.motion.getOrNull(i)
            if (track != null && settings.motionBlur.usesVectors) {
                val pixelsPerWidth = (media.video?.width ?: w) * RenderCommandBuilder.pixelScale(request.format, media, clipEdit)
                motion += VectorBlur.filters("vb$i", VectorBlur.sigmas(clip, track, lead, frames, fps, pixelsPerWidth, w, settings.motionBlur, outKills), fps)
            }
            val effects = mutableListOf<String>()
            // Webcam sortie de la trame avant zoom, flous, flash et couleurs ; reposée sur la vidéo finie (WebcamLayout).
            val (game, camLabel) = WebcamLayout.detach(graph, base, cam, camBox, targets.sumOf { it.h }, w, h, "wd$i")
            camBox?.let { WebcamLayout.finish(graph, camLabel, it, pre, frames, fps, "wc$i", request.format, edit) }
            val start = HudPin.statements(game, pre, motion, targets, w, h, "hp$i")?.let { (lines, out) ->
                graph += lines
                out
            } ?: game.also { effects += pre + motion }
            // Couleurs boostées après le zoom (le vignettage reste fixe dans le cadre), avant flash et textes (leur
            // blanc reste blanc).
            if (colors.isNotEmpty()) effects += colors
            if (settings.flash.enabled && flashes[i]) {
                effects += "fade=t=in:st=0:d=${sec(settings.flash.duration)}:color=white"
            }
            if (settings.text.enabled) {
                // Vertical : entre le kill feed replacé en haut et le réticule ; sinon sous la boussole.
                val labelY = if (request.format == OutputFormat.VERTICAL) "h*0.25" else "h*0.20"
                val font = settings.text.font
                val labels = settings.text.labels
                // Montage des morts : le texte (à la place des DOUBLÉ, TRIPLÉ des kills) arrive avec l'image figée qu'il
                // commente ; sans gel, sur la mort. Posé sur la mort, il s'effaçait juste quand l'image se figeait.
                failTexts[i]?.let { text -> outKills.lastOrNull()?.let { k ->
                    val at = clip.speeds.firstOrNull { it.kind == SpeedKind.FREEZE }?.let { clip.toOutput(it.range.start) + lead } ?: k
                    // Aussi gros que possible sans sortir de l'image : « BIEN ESSAYÉ » à 12 % de la hauteur débordait du 9:16.
                    val nominal = h * 0.12
                    val size = TextMeasure.width(VideoFonts.forText(font, text), nominal, text)
                        ?.let { measured -> if (measured > w * 0.88) nominal * w * 0.88 / measured else nominal } ?: nominal
                    effects += drawText(font, text, at, size.roundToInt(), labelY, border = (size * 0.06).roundToInt().coerceAtLeast(3), safe = request.edit.safeArea)
                } }
                if (!settings.fails.enabled) outKills.forEachIndexed { j, k ->
                    if (j >= 1 && labels.isNotEmpty()) {
                        val label = labels[minOf(j - 1, labels.lastIndex)]
                        effects += drawText(font, label, k, (h * 0.10).roundToInt(), labelY, border = (h * 0.006).roundToInt().coerceAtLeast(3), safe = request.edit.safeArea)
                    }
                }
            }
            effects += ReactionRender.captionFilters(request.captions.getOrNull(i), clip, lead, length, request.edit, request.format, w, h)
            effects += KillCounter.filters(KillCounter.marks(clips, i, outKills, length, settings.text.killCounter), settings.text.font, request.format, h, request.edit.safeArea, edit.vertical)
            if (settings.text.roundScore) effects += RoundScoreBanner.filters(request.roundScores.marks(clip, lead, length), length, settings.text.font, request.format, w, h, request.edit.safeArea, edit.vertical)
            effects += "tpad=stop_mode=clone:stop_duration=${sec(clip.padAfter + 500.milliseconds)}"
            // Longueur en images, pas en durée : les horodatages de la source ne tombent pas sur la grille de sortie,
            // et `trim=duration` gardait parfois une image de plus. Sur un montage de 31 plans, 11 images de trop
            // (0,18 s) : la vidéo dépassait le son et les derniers kills tombaient après leur temps. Les images sont
            // ensuite reposées sur la grille, pour que concat les enchaîne sans trou ni chevauchement.
            effects += "setpts=PTS-STARTPTS"
            effects += "trim=end_frame=$frames"
            effects += "setpts=N/($fps*TB)"
            // Le zoom arrondit largeur et hauteur séparément : `scale` modifie alors la forme des pixels (SAR), que
            // concat refuse si elle diffère d'un plan à l'autre.
            effects += "setsar=1"
            val finish = "format=yuv420p,settb=AVTB"
            val stages = whipStages(settings.whip, whips[i], whips.getOrNull(i + 1), length, w, h)
            // Flou de coupe sur les coupes franches : pas sur celles du whip pan, déjà floutées dans le sens du flick.
            // Ni sur la retombée d'un kill (l'ennemi qui tombe), ni juste avant lui : dans un plan d'un temps, la coupe
            // sortante tombe 0,17 s après le kill, et son flou couvrait la fin du kill.
            val edge = settings.motionBlur.cutFrames(fps, frames)
            val edgeLength = (edge.toLong() * 1_000_000 / fps).microseconds
            val blurIn = cutFrames > 0 && i > 0 && whips[i] == null &&
                outKills.none { it - settings.motionBlur.clearBefore < edgeLength }
            val blurOut = cutFrames > 0 && i < clips.lastIndex && whips.getOrNull(i + 1) == null &&
                outKills.none { it + settings.motionBlur.clearAfter > length - edgeLength }
            val cutBlur = cutBlurStages("q$i", "v$i", "k$i", frames, edge, blurIn, blurOut, w, h, fps, settings.motionBlur.cutZoom)
            val clipOut = if (cutBlur.isEmpty()) "v$i" else "q$i"
            if (stages.isEmpty()) {
                graph += "[$start]${(effects + finish).joinToString(",")}[$clipOut]"
            } else {
                // Whip pan : chaque étape superpose deux copies décalées du plan, puis la dernière rend le plan fini.
                var label = "w${i}e"
                graph += "[$start]${effects.joinToString(",")}[$label]"
                stages.forEachIndexed { k, (first, second) ->
                    val out = if (k == stages.lastIndex) clipOut else "w${i}s$k"
                    val tail = if (k == stages.lastIndex) ",$finish" else ""
                    graph += "[$label]split=3[w${i}m$k][w${i}a$k][w${i}b$k]"
                    graph += "[w${i}m$k][w${i}a$k]$first[w${i}o$k]"
                    graph += "[w${i}o$k][w${i}b$k]$second$tail[$out]"
                    label = out
                }
            }
            graph += cutBlur
            if (batched) graph.subList(pictureFrom, graph.size).let { lines ->
                pictures += lines.toList()
                lines.clear()
            }

            // --- audio du jeu : même découpe, volume adaptatif, posé à son décalage (peut déborder sur le clip suivant)
            // Les pistes sont choisies par leur rôle : une capture à pistes séparées (OBS) est mixée ici même.
            val streams = request.gameTracks?.byClip?.get(i) ?: edit.audioIndices(AudioTracks.of(media.audio, request.audioLayout), (clip.start + clip.end) / 2)
            val source = ReactionRender.source(i, media, (clip.start + clip.end) / 2, request.audioLayout, settings.reactionMontage, graph) ?: when {
                streams.isEmpty() -> null
                streams.size == 1 -> "[$i:a:${streams.first()}]"
                else -> "[xa$i]".also {
                    graph += streams.joinToString("") { s -> "[$i:a:$s]" } +
                        "amix=inputs=${streams.size}:normalize=0:duration=longest$it"
                }
            }
            val voice = clip.group.voiceSegments.mapNotNull { seg ->
                val s = maxOf(seg.start, clip.start)
                val e = minOf(seg.end, clip.end + bleeds[i])
                if (e > s) TimeRange(clip.toOutput(s) + lead, clip.toOutput(e) + lead) else null
            }
            val g = audio.gameGain * (request.gameTracks?.gains?.get(i) ?: 1.0)
            val volume = when (audio.game) {
                GameAudio.FULL -> {
                    voice.forEach { musicDuck += TimeRange(offsets[i] + it.start, minOf(offsets[i] + it.end, total)) }
                    volumeExpression(audio.gameVolume * g, audio.killVolume * g, audio.voiceVolume * g, outKills, voice, audio.duckAttack, audio.duckRelease)
                }
                // Seul le kill s'entend : la musique lui laisse la place le temps du tir et de la notification.
                GameAudio.KILLS -> {
                    outKills.forEach { musicDuck += TimeRange(offsets[i] + killWindow(it).start, minOf(offsets[i] + killWindow(it).end, total)) }
                    volumeExpression(0.0, audio.killVolume * g, 0.0, outKills, emptyList(), audio.duckAttack, audio.duckRelease)
                }
            }
            val format = "aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo"
            val delay = if (clip.padBefore.isPositive()) "adelay=${clip.padBefore.inWholeMilliseconds}|${clip.padBefore.inWholeMilliseconds}," else ""
            val bleed = bleeds[i]
            val tail = if (bleed.isPositive()) "afade=t=out:st=${sec(length)}:d=${sec(bleed)}," else ""
            val cut = "apad=whole_dur=${sec(length + bleed)},atrim=duration=${sec(length + bleed)}"
            val place = "adelay=${offsets[i].inWholeMilliseconds}|${offsets[i].inWholeMilliseconds}"
            if (source == null) {
                graph += "anullsrc=r=48000:cl=stereo,atrim=duration=${sec(length)},$place[a$i]"
            } else if (parts.size > 1) {
                graph += "${source}asetpts=PTS-STARTPTS,$format,asplit=${parts.size}" + parts.indices.joinToString("") { "[x${i}s$it]" }
                parts.forEachIndexed { p, part ->
                    val extra = if (p == parts.lastIndex) bleed else Duration.ZERO
                    val to = sec(part.to + extra)
                    graph += "[x${i}s$p]atrim=start=${sec(part.from)}:end=$to,asetpts=PTS-STARTPTS" +
                        slowAudio(part, extra, audio) + "[x${i}p$p]"
                }
                graph += parts.indices.joinToString("") { "[x${i}p$it]" } + "concat=n=${parts.size}:v=0:a=1,${delay}$GAIN_FRAMES,volume='$volume':eval=frame,$tail$cut,$place[a$i]"
            } else {
                graph += "${source}asetpts=PTS-STARTPTS,$format,${delay}$GAIN_FRAMES,volume='$volume':eval=frame,$tail$cut,$place[a$i]"
            }
        }

        val (fadeStart, fadeOut) = finalFade(plan, fps)
        // Par lots : les morceaux déjà rendus, lus à la suite. Sans carte autour, leur image est recopiée telle quelle.
        val copyPicture = batched && request.edit.intro == null
        val pictureInput = args.count { it == "-i" }
        val list = request.filterScript.resolveSibling("${request.filterScript.fileName}.morceaux")
        if (batched) args += listOf("-f", "concat", "-safe", "0", "-i", list.toString())
        val finalFade = "fade=t=out:st=%s:d=${sec(fadeOut)}"
        if (batched) graph += "[$pictureInput:v]null[vcat]"
        else graph += clips.indices.joinToString("") { "[v$it]" } + "concat=n=${clips.size}:v=1:a=0[vcat]"
        // Format imposé juste avant l'encodeur : concat et xfade peuvent sinon négocier du 4:4:4 (selon la version
        // de FFmpeg), que le profil « high » de x264 refuse.
        val video = WebcamLayout.overlay(graph, "vcat", if (camBox != null) clips.indices.map { "wc$it" } else emptyList(), camBox)
        graph += "[$video]${finalFade.format(sec(fadeStart))},format=yuv420p[vmontage]"
        if (copyPicture) repeat(2) { graph.removeLast() }
        graph += clips.indices.joinToString("") { "[a$it]" } +
            "amix=inputs=${clips.size}:normalize=0:duration=longest,apad=whole_dur=${sec(total)},atrim=duration=${sec(total)}[game]"

        // Ducking progressif : une marche de volume sous la voix s'entend plus que la voix elle-même.
        val music = audio.musicVolume * audio.musicGain * (if (audio.levelMusic) MusicLevel.gain(plan) else 1.0)
        val duck = if (musicDuck.isEmpty()) {
            num(music)
        } else {
            val env = dev.highlights.editing.story.StoryRenderBuilder.maxOfAll(musicDuck.map { envelope(it, audio.duckAttack, audio.duckRelease) })
            val under = if (audio.game == GameAudio.KILLS) audio.musicUnderKill else audio.musicUnderVoice
            "${num(music)}-${num(music * (1 - under))}*($env)"
        }
        val musicHead = "[$musicInput:a]asetpts=PTS-STARTPTS,aformat=sample_fmts=fltp:sample_rates=48000:channel_layouts=stereo," +
            "$GAIN_FRAMES,volume='$duck':eval=frame,"
        graph += if (outroMusic.isPositive()) {
            val whole = sec(total + outroMusic)
            musicHead + "apad=whole_dur=$whole,atrim=duration=$whole,asplit=2[musicall][musicrest];" +
                "[musicall]atrim=duration=${sec(total)}[music];[musicrest]atrim=start=${sec(total)},asetpts=PTS-STARTPTS[musicoutro]"
        } else {
            musicHead + "afade=t=out:st=${sec(fadeStart)}:d=${sec(fadeOut)},apad=whole_dur=${sec(total)},atrim=duration=${sec(total)}[music]"
        }
        // Souffle sur chaque whip pan, son sommet sur la coupe (le milieu du raccord) : le mouvement s'entend autant
        // qu'il se voit. Il suit la musique dans `audio.balance` : un habillage, qui reste sous elle quel que soit le réglage.
        val whooshes = if (settings.whip.whoosh > 0) {
            whips.indices.filter { whips[it] != null }.map { (offsets[it] - StoryRenderBuilder.WHOOSH_PEAK).coerceAtLeast(Duration.ZERO) }
        } else {
            emptyList()
        }
        val sfx = StoryRenderBuilder.placeSfx(graph, "wh", whooshes, settings.whip.whoosh * audio.musicGain, whooshSources, StoryRenderBuilder.WHOOSH_LENGTH)
        val mix = listOf("[game]", "[music]") + sfx
        graph += mix.joinToString("") + "amix=inputs=${mix.size}:normalize=0:duration=first[amontage]"
        val cards = cards(args, graph, plan, request.edit, w, h, music, "musicoutro".takeIf { outroMusic.isPositive() })
        if (!copyPicture) graph += "[${cards.video}]format=yuv420p[vout]"
        graph += if (request.master) "[${cards.audio}]aresample=48000[aout]"
        else "[${cards.audio}]loudnorm=I=${num(audio.loudnessLufs)}:TP=-1.5:LRA=11,aresample=48000[aout]"

        args += listOf(request.filterScriptOption, request.filterScript.toString(), "-map", if (copyPicture) "$pictureInput:v" else "[vout]", "-map", "[aout]")
        args += if (copyPicture) listOf("-c:v", "copy") else request.encoder.videoArgs
        args += if (request.master) LoudnessMaster.INTERMEDIATE_AUDIO else listOf("-c:a", "aac", "-b:a", request.audioBitrate)
        args += listOf("-ar", "48000", "-movflags", "+faststart", "-progress", "pipe:1", "-y", request.output.toString())
        val parts = if (!batched) emptyList() else batches(clips.size, request.batch).mapIndexed { k, range ->
            val script = request.filterScript.resolveSibling("${request.filterScript.fileName}.$k.txt")
            val from = boundaries[range.first]
            val length = ((boundaries[range.last + 1] - from) * 1_000_000 / fps).microseconds
            val lines = range.flatMap { pictures[it] }.map { line -> PICTURE_INPUT.replace(line) { "[${it.groupValues[1].toInt() - range.first}:v" } }
            // Le fondu final est posé ici quand l'image est ensuite recopiée.
            val fade = if (copyPicture && range.last == clips.lastIndex) finalFade.format(sec(fadeStart - offsets[range.first])) + "," else ""
            RenderPart(
                FfmpegCommand(
                    range.flatMap { decode + clipInputs[it] } + listOf(request.filterScriptOption, script.toString(), "-map", "[vpart]") +
                        // Une carte autour : l'image sera réencodée, le morceau reste presque sans perte.
                        (if (copyPicture) request.encoder.videoArgs else listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "8")) +
                        listOf("-an", "-progress", "pipe:1", "-y", script.resolveSibling("${request.filterScript.fileName}.$k.mp4").toString()),
                    "montage kills ${request.format.label}, plans ${range.first + 1} à ${range.last + 1} sur ${clips.size}",
                ),
                script,
                (lines + (range.joinToString("") { "[v$it]" } + "concat=n=${range.count()}:v=1:a=0,${fade}format=yuv420p[vpart]")).joinToString(";\n") + "\n",
                length,
            )
        }
        return RenderCommand(
            FfmpegCommand(args, "montage kills ${request.format.label} (${clips.size} clips, ${"%.0f".format(plan.music.bpm)} BPM)"),
            graph.joinToString(";\n") + "\n",
            total + cards.added,
            parts = parts,
            files = if (batched) mapOf(list to "ffconcat version 1.0\n" + parts.joinToString("") { "file '${it.command.args.last().let(Path::of).fileName}'\nduration ${sec(it.expectedDuration)}\n" }) else emptyMap(),
        )
    }

    /** Entrée d'un extrait dans le graphe d'un lot : ses numéros repartent de zéro. */
    private val PICTURE_INPUT = Regex("""\[(\d+):v""")

    /**
     * Cartes d'ouverture et de fin autour du montage (voir [IntroOutroCards]) : l'ouverture dure un nombre entier de
     * temps et joue l'amorce de la musique, au volume qu'elle a dans le montage ; la vidéo et le son reculent ensemble
     * d'autant, chaque kill reste sur son temps. Fonds floutés : le meilleur groupe en ouverture, le dernier plan en fin.
     */
    private fun cards(
        args: MutableList<String>, graph: MutableList<String>, plan: MontagePlan, edit: EditSettings, w: Int, h: Int, music: Double, outroMusic: String?,
    ): IntroOutroCards.Appended {
        val intro = edit.intro ?: return IntroOutroCards.append(args, graph, "vmontage", "amontage", null)
        fun still(clip: MontageClip) = CardStill(clip.group.media.path, clip.group.kills.firstOrNull() ?: clip.start)
        val best = plan.clips.filterNot { it.showcase }.maxByOrNull { it.group.rank } ?: plan.clips.first()
        val request = CardRequest.of(
            edit, w, h,
            introStill = still(best),
            outroStill = still(plan.clips.last()),
            leadIn = MusicLeadIn(plan.music.file, plan.musicStart, music),
            introLength = IntroOutroCards.beatLength(intro.introLength, plan.period),
        )
        return IntroOutroCards.append(args, graph, "vmontage", "amontage", request, outroMusic)
    }

    /** Extraits lus par le rendu de [plan] : ce que [SourceCutter] doit pré-découper. */
    fun sourceCuts(plan: MontagePlan, fps: Int): List<SourceCut> {
        val leads = leads(plan, fps)
        return bleeds(plan, fps).mapIndexed { i, bleed -> SourceCut(plan.clips[i].group.media, sourceRange(plan.clips[i], bleed, leads[i])) }
    }

    /**
     * Coupes qui reçoivent un flash blanc. Par défaut les seules coupes fortes : entrée dans une nouvelle section de la
     * musique, plan de la drop, multi-kill. Un flash sur chaque coupe noie l'action au lieu de la souligner.
     */
    internal fun flashes(plan: MontagePlan): List<Boolean> {
        val whips = whips(plan)
        return plan.clips.mapIndexed { i, clip -> flash(plan, i, clip) && whips[i] == null }
    }

    private fun flash(plan: MontagePlan, i: Int, clip: MontageClip): Boolean =
        when {
            // Le montage n'ouvre pas sur un écran blanc.
            i == 0 -> false
            // Un raccord sur une animation doit passer inaperçu : le flash le casserait.
            clip.matchCut -> false
            plan.settings.flash.onEveryCut -> true
            clip.slot.dropBeat != null -> true
            clip.slot.section != plan.clips[i - 1].slot.section -> true
            // Au minimum, seules la drop et les frontières de section méritent encore un flash.
            plan.settings.effectDensity == EffectDensity.SOBER -> false
            // Les kills visibles, pas ceux du groupe : un multi-kill dont le début a été coupé n'en est plus un à l'écran.
            else -> clip.kills.size > 1
        }

    /**
     * Sens du whip pan à la coupe qui ouvre chaque clip, ou null : coupe franche. Le plan qui s'achève sur un flick
     * donne son sens (le mouvement se prolonge au-delà de la coupe) ; sinon le plan qui arrive, si son premier kill
     * visible en est un (le mouvement l'annonce). Le premier plan n'a pas de coupe d'entrée.
     */
    internal fun whips(plan: MontagePlan): List<FlickDirection?> {
        fun flickOf(clip: MontageClip, kill: Duration?) =
            kill?.let { clip.group.traitsOf(it) }?.takeIf { it.flick >= KillTraits.STRONG_FLICK }?.direction
        // Repères de l'étape 1 : une transition là où elle est posée, et seulement là (sens du flick, sinon vers la droite).
        if (plan.byIntents) return plan.clips.mapIndexed { i, clip ->
            if (i == 0 || !clip.transitionIn) null
            else flickOf(plan.clips[i - 1], plan.clips[i - 1].kills.lastOrNull()) ?: flickOf(clip, clip.kills.firstOrNull()) ?: FlickDirection.RIGHT
        }
        if (!plan.settings.whip.enabled) return plan.clips.map { null }
        return plan.clips.mapIndexed { i, clip ->
            // Le raccord sur une animation a déjà son mouvement : le whip le couvrirait. Un plan d'un temps n'a que son
            // contexte avant le kill : le whip le brouillerait en entier.
            if (i == 0 || clip.matchCut || clip.leadIn.isPositive()) return@mapIndexed null
            val previous = plan.clips[i - 1]
            flickOf(previous, previous.kills.lastOrNull()) ?: flickOf(clip, clip.kills.firstOrNull())
        }
    }

    /**
     * Souffle entendu à la coupe qui ouvre chaque clip, pour le rapport : nom du fichier de [files], « généré N » pour
     * une variante générée, null sans whip pan ou souffle coupé. Même rotation que [StoryRenderBuilder.placeSfx].
     */
    fun whooshes(plan: MontagePlan, files: List<String>): List<String?> {
        val whips = whips(plan)
        if (plan.settings.whip.whoosh <= 0) return whips.map { null }
        val used = files.take(whips.count { it != null })
        val names = used.map { Path.of(it).fileName.toString() }.ifEmpty { StoryRenderBuilder.WHOOSHES.indices.map { "généré ${it + 1}" } }
        var k = 0
        return whips.map { w -> w?.let { names[k++ % names.size] } }
    }

    /**
     * Étapes du whip pan d'un plan de [length] : [enter], sens du raccord à son début ; [exit], à sa fin. Chaque étape
     * décale l'image dans le sens où le décor file (à l'opposé de la caméra), deux fois de suite pour que le bord laissé
     * libre soit rempli par l'image elle-même, puis la floute le long du mouvement. Le plan sortant accélère jusqu'à une
     * demi-image de décalage sur la coupe ; l'entrant repart de là et ralentit jusqu'à une image entière, qui retombe
     * exactement sur l'image d'origine. Une étape : superposition de la première copie, puis de la seconde et flou.
     */
    internal fun whipStages(whip: WhipPanEffect, enter: FlickDirection?, exit: FlickDirection?, length: Duration, w: Int, h: Int): List<Pair<String, String>> {
        val half = minOf(whip.duration / 2, length / 3)
        val hs = num(secs(half))
        val tail = num(secs(length - half))
        fun stage(direction: FlickDirection, active: String, progress: String): Pair<String, String> {
            val size = if (direction.horizontal) "W" else "H"
            val first = "${sign(direction)}*$progress*$size"
            // La seconde copie suit la première à une image d'écart, du côté que le décalage laisse vide.
            val second = if (sign(direction) == "-1") "$first+$size" else "$first-$size"
            fun overlay(offset: String) =
                if (direction.horizontal) "overlay=x='$offset':y=0:enable='$active'" else "overlay=x=0:y='$offset':enable='$active'"
            val sigma = whip.blur * (if (direction.horizontal) w else h)
            val blur = if (sigma <= 0) "" else {
                val (sx, sy) = if (direction.horizontal) sigma to 0.5 else 0.5 to sigma
                ",gblur=sigma=${num(sx)}:sigmaV=${num(sy)}:enable='$active'"
            }
            return overlay(first) to overlay(second) + blur
        }
        return listOfNotNull(
            enter?.let { stage(it, "lt(t\\,$hs)", "(1-0.5*pow(1-t/$hs\\,2))") },
            exit?.let { stage(it, "gte(t\\,$tail)", "0.5*pow((t-$tail)/$hs\\,2)") },
        )
    }

    /**
     * Flou radial des coupes franches d'un plan de [frames] images, déjà rendu sur [input] : ses [k] premières images
     * ([head]) et ses [k] dernières ([tail]) sont floutées, le reste passe tel quel, et le tout est recollé sur [output]
     * à l'image près (la longueur du plan ne change pas, les kills restent sur leurs temps). Le flou mélange l'image et
     * sept copies agrandies jusqu'à [zoom], d'autant plus que l'image est proche de la coupe. Rien si le plan est trop
     * court pour garder un milieu net, ou s'il n'a aucune coupe à flouter.
     */
    internal fun cutBlurStages(
        input: String, output: String, prefix: String, frames: Int, k: Int,
        head: Boolean, tail: Boolean, w: Int, h: Int, fps: Int, zoom: Double,
    ): List<String> {
        if (k <= 0 || (!head && !tail) || frames < 2 * k + 2) return emptyList()
        // (début, fin exclue, force du flou selon le temps t du segment, null = net)
        val segments = buildList {
            if (head) add(Triple(0, k, "(1-t*$fps/$k)"))
            add(Triple(if (head) k else 0, if (tail) frames - k else frames, null))
            if (tail) add(Triple(frames - k, frames, "((t*$fps+1)/$k)"))
        }
        val lines = mutableListOf<String>()
        lines += "[$input]split=${segments.size}" + segments.indices.joinToString("") { "[${prefix}a$it]" }
        segments.forEachIndexed { j, (from, to, strength) ->
            val trim = "trim=start_frame=$from:end_frame=$to,setpts=PTS-STARTPTS"
            if (strength == null) {
                lines += "[${prefix}a$j]$trim[${prefix}s$j]"
            } else {
                lines += "[${prefix}a$j]$trim,split=$COPIES" + (0 until COPIES).joinToString("") { "[${prefix}b$j$it]" }
                for (c in 1 until COPIES) {
                    val f = "(1+${num(zoom * c / (COPIES - 1))}*$strength)"
                    lines += "[${prefix}b$j$c]scale=w='${ZoomCrop.scaled(w, f)}':h='${ZoomCrop.scaled(h, f)}':eval=frame," +
                        "${ZoomCrop.crop(w, h, f)},setsar=1[${prefix}c$j$c]"
                }
                lines += "[${prefix}b${j}0]" + (1 until COPIES).joinToString("") { "[${prefix}c$j$it]" } +
                    "mix=inputs=$COPIES[${prefix}s$j]"
            }
        }
        // Images reposées sur la grille : un segment d'une seule image (k = 1, à 30 i/s) sort de `mix` sans durée, et
        // l'image suivante prenait sa place. Une image perdue par plan : 0,2 s d'avance sur le son au bout de 12 s.
        lines += segments.indices.joinToString("") { "[${prefix}s$it]" } + "concat=n=${segments.size}:v=1:a=0,setpts=N/($fps*TB),format=yuv420p,settb=AVTB[$output]"
        return lines
    }

    /**
     * Copies mélangées pour le flou radial d'une coupe : l'image et sept agrandissements. Avec quatre, les copies se
     * voyaient (HUD en double) ; à huit, une traînée lisse.
     */
    private const val COPIES = 8

    /** Sens où le décor file dans l'image : à l'opposé de la caméra (elle tourne à droite, la scène part à gauche). */
    private fun sign(direction: FlickDirection) = when (direction) {
        FlickDirection.RIGHT, FlickDirection.DOWN -> "-1"
        FlickDirection.LEFT, FlickDirection.UP -> "1"
    }

    /**
     * Plans qui reçoivent un zoom « punch ». Au rythme normal, un plan déjà ralenti n'en reçoit pas : le ralenti est
     * son emphase, et empiler les deux surcharge l'image sans rien souligner de plus.
     */
    internal fun zooms(plan: MontagePlan): List<Boolean> = plan.clips.map { clip ->
        when (plan.settings.effectDensity) {
            EffectDensity.SOBER -> false
            EffectDensity.BALANCED -> clip.slow == null
            EffectDensity.HEAVY -> true
        }
    }

    /** Intervalle lu dans la source pour un clip, débordement sonore compris. */
    private fun sourceRange(clip: MontageClip, bleed: Duration, lead: Duration) =
        TimeRange(clip.start - lead, clip.start + clip.sourceLength + bleed)

    /**
     * Fondu au noir de la fin (début, durée) : deux temps, au plus le quart du montage, mais jamais avant que le dernier
     * kill ait eu [CutSettings.minTail] pour se voir. Avec des plans de deux temps (onetaps), le fondu recouvrait le
     * dernier kill, qui paraissait coupé ; il se resserre alors sur ce qui reste après lui, une image au moins.
     */
    internal fun finalFade(plan: MontagePlan, fps: Int): Pair<Duration, Duration> {
        val leads = leads(plan, fps)
        val frames = boundaries(plan, fps, leads)
        val frame = (1_000_000L / fps).microseconds
        val total = (frames.last() * 1_000_000 / fps).microseconds
        val last = plan.clips.last()
        val lastKill = last.outputKills().maxOrNull()?.let { (frames[frames.lastIndex - 1] * 1_000_000 / fps).microseconds + leads.last() + it }
        val wanted = minOf(plan.period * 2, total / 4)
        val start = maxOf(total - wanted, lastKill?.let { it + plan.settings.cuts.minTail } ?: Duration.ZERO).coerceAtMost(total - frame)
        return start to (total - start)
    }

    /**
     * Avance de la coupe qui ouvre chaque clip : le plan démarre quelques images avant son temps et montre d'autant
     * plus de source avant le kill, si bien que le kill, lui, reste exactement sur le temps. Le premier plan n'a pas de
     * coupe à anticiper, et un plan qui commence au tout début de sa capture n'a rien de plus à montrer.
     * [MontageClip.leadIn] ne prend que ce que le plan d'avant peut céder : son kill et [CutSettings.minTail] après lui, ou
     * la moitié d'un plan sans kill, restent à l'écran (« DRIP », 31/12 : un kill sur sept n'y restait que 2 images).
     */
    internal fun leads(plan: MontagePlan, fps: Int): List<Duration> {
        val frame = (1_000_000L / fps).microseconds
        return plan.clips.mapIndexed { i, clip ->
            if (i == 0) return@mapIndexed Duration.ZERO
            val available = (clip.start - clip.group.media.bounds.start).coerceAtLeast(Duration.ZERO)
            val before = plan.clips[i - 1]
            val spare = before.outputKills().maxOrNull()?.let { before.outputLength - it - plan.settings.cuts.minTail } ?: (before.outputLength / 2)
            val wanted = frame * plan.settings.cuts.preBeatFrames + minOf(clip.leadIn, spare.coerceAtLeast(Duration.ZERO))
            frame * ((wanted / frame).roundToLong().toInt()).coerceAtMost((available / frame).toInt())
        }
    }

    /**
     * Frontières des clips en images, sur la position cumulée : vidéo et audio de même longueur, sans dérive vis-à-vis
     * du beat. Chaque coupe intérieure est avancée de [leads] ; les deux extrémités du montage ne bougent pas.
     */
    private fun boundaries(plan: MontagePlan, fps: Int, leads: List<Duration>): List<Long> {
        val raw = (plan.clipOffsets() + plan.duration).map { (it.inWholeMicroseconds * fps / 1_000_000.0).roundToLong() }
        return raw.mapIndexed { i, b ->
            if (i == 0 || i == raw.lastIndex) b
            else (b - (leads[i].inWholeMicroseconds * fps / 1_000_000.0).roundToLong()).coerceAtLeast(raw[i - 1] + 1)
        }
    }

    /** Débordement sonore de chaque clip sur le suivant : jusqu'à audio.bleed pour finir un kill ou une phrase. */
    private fun bleeds(plan: MontagePlan, fps: Int): List<Duration> {
        val boundaries = boundaries(plan, fps, leads(plan, fps))
        val bleed = plan.settings.audio.bleed
        return plan.clips.mapIndexed { i, clip ->
            if (i == plan.clips.lastIndex) return@mapIndexed Duration.ZERO
            val length = ((boundaries[i + 1] - boundaries[i]) * 1_000_000 / fps).microseconds
            val killTail = clip.outputKills().maxOfOrNull { it + KILL_AUDIO_AFTER - length } ?: Duration.ZERO
            val voiceTail = clip.group.voiceSegments.filter { it.start < clip.end && it.end > clip.end }.maxOfOrNull { it.end - clip.end } ?: Duration.ZERO
            maxOf(killTail, voiceTail, Duration.ZERO).coerceAtMost(bleed).coerceAtMost(clip.group.media.duration - clip.end)
        }
    }

    /** Portion de l'extrait (relative à son début) jouée à une vitesse donnée. */
    internal data class SpeedPart(val from: Duration, val to: Duration, val factor: Double, val kind: SpeedKind = SpeedKind.RAMP) {
        val sourceLength: Duration get() = to - from
        val outputLength: Duration get() = sourceLength / factor
    }

    /**
     * Découpe de l'extrait en portions à vitesse constante (1 entre les segments), sans portion vide. Les instants sont
     * relatifs au début de l'entrée, qui commence [lead] avant le plan (avance de la coupe).
     */
    internal fun speedParts(clip: MontageClip, lead: Duration = Duration.ZERO): List<SpeedPart> {
        val parts = mutableListOf<SpeedPart>()
        var pos = clip.start
        for (seg in clip.speeds) {
            val from = maxOf(seg.range.start, clip.start)
            val to = minOf(seg.range.end, clip.end)
            if (to <= from) continue
            if (from > pos) parts += SpeedPart(pos - clip.start + lead, from - clip.start + lead, 1.0)
            // Saut : rien de cette portion n'est lu, la suivante reprend après elle (image et son).
            if (seg.kind != SpeedKind.JUMP) parts += SpeedPart(from - clip.start + lead, to - clip.start + lead, seg.factor, seg.kind)
            pos = to
        }
        if (clip.end > pos || parts.isEmpty()) parts += SpeedPart(pos - clip.start + lead, clip.end - clip.start + lead, 1.0)
        // Les images d'avance se jouent à vitesse normale : elles prolongent la première portion, ou en ouvrent une.
        if (!lead.isPositive()) return parts
        return if (parts.first().factor == 1.0) {
            listOf(parts.first().copy(from = Duration.ZERO)) + parts.drop(1)
        } else {
            listOf(SpeedPart(Duration.ZERO, lead, 1.0)) + parts
        }
    }

    /**
     * Traitement du son d'une portion, préfixé d'une virgule (vide à vitesse normale). Étirer le son du jeu comme
     * l'image délite le timbre d'un tir ou d'un impact : pendant un ralenti, il vaut mieux le laisser à sa vitesse
     * puis l'effacer, ou le taire, et laisser la musique porter la suite. Les rampes de vitesse d'un multi-kill, elles,
     * restent à ±15 % : `atempo` y est inaudible. [extra] est le débordement sonore sur le plan suivant, jamais étiré.
     */
    internal fun slowAudio(part: SpeedPart, extra: Duration, audio: MontageAudio): String {
        if (part.factor == 1.0) return ""
        val out = part.outputLength + extra
        // Image figée : le son ne s'étire pas (atempo ne descend pas sous 0,5) ; il se tait, la musique porte le gel.
        if (part.kind == SpeedKind.FREEZE) return ",volume=0,apad=whole_dur=${sec(out)},atrim=duration=${sec(out)}"
        if (part.kind != SpeedKind.SLOW || (audio.slowMotion == SlowAudio.STRETCH && part.factor >= 0.5)) return ",atempo=${num(part.factor)}"
        val played = part.sourceLength + extra
        val fade = audio.slowFade.coerceAtMost(played)
        val head = when (audio.slowMotion) {
            SlowAudio.MUTE -> "volume=0"
            else -> "afade=t=out:st=${sec(played - fade)}:d=${sec(fade)}"
        }
        return ",$head,apad=whole_dur=${sec(out)},atrim=duration=${sec(out)}"
    }

    /**
     * Enveloppe trapézoïdale d'un intervalle : 0 en dehors, 1 dedans, avec une montée de [attack] juste avant et une
     * descente de [release] après. Un `between` brut ferait une marche de volume, audible à chaque kill.
     */
    internal fun envelope(range: TimeRange, attack: Duration, release: Duration): String {
        val from = (range.start - attack).coerceAtLeast(Duration.ZERO)
        val rise = (range.start - from).coerceAtLeast(1.milliseconds)
        val fall = release.coerceAtLeast(1.milliseconds)
        val up = "min(max((t-${sec(from)})/${num(secs(rise))}\\,0)\\,1)"
        val down = "min(max((${sec(range.end + fall)}-t)/${num(secs(fall))}\\,0)\\,1)"
        return "$up*$down"
    }

    /** Fenêtre sonore d'un kill : le tir juste avant, l'impact et la notification juste après. */
    private fun killWindow(k: Duration) = TimeRange((k - KILL_AUDIO_BEFORE).coerceAtLeast(Duration.ZERO), k + KILL_AUDIO_AFTER)

    /** Volume du jeu : base faible, fort autour des kills, voix et rires bien audibles, sans marche entre les niveaux. */
    internal fun volumeExpression(
        base: Double,
        kill: Double,
        voice: Double,
        kills: List<Duration>,
        voiceRanges: List<TimeRange>,
        attack: Duration,
        release: Duration,
    ): String {
        val terms = mutableListOf(num(base))
        kills.forEach { k -> terms += "(${num(base)}+${num(kill - base)}*${envelope(killWindow(k), attack, release)})" }
        voiceRanges.forEach { r -> terms += "(${num(base)}+${num(voice - base)}*${envelope(r, attack, release)})" }
        return terms.reduce { acc, term -> "max($acc\\,$term)" }
    }

    /**
     * Texte centré dans la largeur utile de [safe], [y] ramené entre ses marges du haut et du bas : l'interface de la
     * plateforme (boutons à droite, légende en bas) ne le cache pas.
     */
    internal fun drawText(font: String, text: String, at: Duration, size: Int, y: String, border: Int, safe: SafeArea = SafeArea.NONE): String {
        val t0 = sec(at)
        val t1 = sec(at + TEXT_DURATION)
        val fadeIn = sec(at + 80.milliseconds)
        val fadeOutStart = sec(at + TEXT_DURATION - 250.milliseconds)
        val alpha = "if(lt(t\\,$fadeIn)\\,(t-$t0)/0.08\\,if(gt(t\\,$fadeOutStart)\\,($t1-t)/0.25\\,1))"
        // Police qui a tous les caractères du libellé : Impact pour DOUBLE KILL ou ДАБЛ КИЛЛ, Yu Gothic pour ダブルキル.
        val file = VideoFonts.drawtextPath(VideoFonts.forText(font, text))
        return "drawtext=fontfile='$file':text='$text':fontsize=$size:fontcolor=white:borderw=$border:bordercolor=black" +
            (if (safe == SafeArea.NONE) ":x=(w-text_w)/2:y=$y" else ":x=w*${num(safe.left)}+(w*${num(safe.width)}-text_w)/2:y='min(max($y\\,h*${num(safe.top)})\\,h*${num(1 - safe.bottom)}-text_h)'") +
            ":enable='between(t\\,$t0\\,$t1)':alpha='$alpha'"
    }

    private fun sec(d: Duration) = Durations.ffmpegSeconds(d)

    private fun secs(d: Duration) = d.inWholeMicroseconds / 1e6

    private fun num(v: Double) = String.format(Locale.ROOT, "%.4f", v)
}
