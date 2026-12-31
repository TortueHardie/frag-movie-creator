package dev.highlights.vision

import dev.highlights.core.analysis.AnalysisContext
import dev.highlights.core.ffmpeg.Hwaccel
import dev.highlights.core.model.CropRegion
import dev.highlights.core.model.RegionAnchor
import dev.highlights.core.model.ScreenGeometry
import dev.highlights.core.progress.ProgressReporter
import dev.highlights.core.serialization.Durations
import dev.highlights.core.serialization.SerialDuration
import dev.highlights.core.video.FrameSpec
import dev.highlights.core.video.FrameZone
import dev.highlights.core.video.ZoneFrame
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private val log = KotlinLogging.logger {}

/**
 * Icône de kill sous le réticule (VALORANT) : le jeu ne l'affiche que pour un vrai kill du joueur. Une résurrection
 * (« joueur ▲ allié »), Phoenix sous « Run it Back » ou un décor jaune font une ligne de killfeed, jamais d'icône.
 *
 * Le dessin change avec le skin de l'arme (crâne, licorne, ancre…), pas l'anneau blanc qui l'entoure, visible de 0,3 à
 * 1,9 s après le kill environ, toujours centré au même endroit ; seul son rayon change (69 à 78 px mesurés en 1440p). C'est lui qui
 * est cherché : la part de ses directions nettement plus claires ([contrast]) que les pixels à [side] px en dedans et
 * en dehors, au meilleur rayon.
 *
 * Mesuré le 31/12 en 3440x1440 (quatrième meilleure image de chaque kill) : 67 vrais kills à 0,67 au moins, 160 instants
 * au hasard et tous les faux kills à 0,18 au plus. Mêmes écarts sur les images réduites en 1080p, 720p et 480p ; HUD
 * d'une vraie capture 16:9 non vérifié, d'où [minShare].
 */
@Serializable
data class KillIconParams(
    /** Carré centré sur l'anneau, en 21:9 ou au format de référence du killfeed, accroché au centre de l'écran. */
    val region: CropRegion,
    /** Rayons cherchés, en pixels de référence. */
    val minRadius: Int = 62,
    val maxRadius: Int = 84,
    val side: Int = 6,
    val contrast: Int = 20,
    /** Part de l'anneau visible à partir de laquelle l'image montre l'icône. */
    val threshold: Double = 0.4,
    /** Images qui doivent la montrer : un éclat d'un instant n'est pas l'icône, affichée une quinzaine d'images. */
    val minSeen: Int = 3,
    /** Fenêtre lue autour de l'apparition de la ligne. */
    val before: SerialDuration = 200.milliseconds,
    val after: SerialDuration = 2200.milliseconds,
    val fps: Double = 10.0,
    /** Zone plus claire que ça en médiane : flash, l'anneau blanc ne s'y voit pas, l'image ne prouve rien. */
    val blinded: Int = 200,
    /**
     * Part des kills qui doivent avoir leur icône pour croire son absence sur les autres : sous elle, c'est l'icône qu'on
     * ne sait pas lire dans cette capture (autre HUD, format jamais mesuré), et aucun kill n'est écarté.
     */
    val minShare: Double = 0.5,
) {
    init {
        require(side in 1 until minRadius && minRadius <= maxRadius) { "icon : 1 ≤ side < minRadius ≤ maxRadius" }
        require(contrast in 1..254 && blinded in 1..255) { "icon : contrast et blinded entre 1 et 255" }
        require(threshold in 0.0..1.0 && minShare in 0.0..1.0) { "icon : threshold et minShare entre 0 et 1" }
        require(minSeen >= 1 && fps > 0) { "icon : minSeen et fps positifs" }
        require(!before.isNegative() && after.isPositive()) { "icon : before positif ou nul, after positif" }
    }
}

/** Ce que les images disent d'un kill. */
internal enum class IconSeen { YES, NO, UNREADABLE }

/** Lecture de l'anneau dans la zone carrée [SIZE] x [SIZE] ; [k] : pixels de la zone par pixel de référence. */
internal class KillIconReader(private val params: KillIconParams, k: Double) {
    private val radii = generateSequence((params.minRadius - params.side).toDouble()) { it + 1 }
        .takeWhile { it <= params.maxRadius + params.side }.toList()

    /** Décalages (x, y) de chaque point échantillonné depuis le centre, par rayon puis par direction. */
    private val points = radii.map { r ->
        List(DIRECTIONS) { a -> 2 * PI * a / DIRECTIONS }.map { r * k * cos(it) to r * k * sin(it) }
    }

    /** Part visible de l'anneau, au meilleur rayon et à [SHIFT] pixel près autour du centre. */
    fun share(frame: ZoneFrame): Double = CENTERS.maxOf { (dx, dy) ->
        val cx = (frame.width - 1) / 2.0 + dx
        val cy = (frame.height - 1) / 2.0 + dy
        val light = points.map { ring -> DoubleArray(DIRECTIONS) { sample(frame, cx + ring[it].first, cy + ring[it].second) } }
        (params.side until radii.size - params.side).maxOf { r ->
            val inner = light[r - params.side]
            val outer = light[r + params.side]
            (0 until DIRECTIONS).count { light[r][it] - inner[it] > params.contrast && light[r][it] - outer[it] > params.contrast }
        } / DIRECTIONS.toDouble()
    }

    fun blinded(frame: ZoneFrame): Boolean {
        val bright = frame.pixels.count { (it.toInt() and 0xFF) >= params.blinded }
        return bright * 2 > frame.pixels.size
    }

    /** Verdict d'un kill : icône vue, absente d'images lisibles, ou trop peu d'images lisibles pour le dire. */
    fun verdict(shares: List<Double>, blinded: Int): IconSeen = when {
        shares.count { it >= params.threshold } >= params.minSeen -> IconSeen.YES
        // Fenêtre coupée par la fin de la vidéo, ou flash sur la moitié des images : l'icône a pu passer sans être vue.
        shares.size - blinded < expected / 2 -> IconSeen.UNREADABLE
        else -> IconSeen.NO
    }

    private val expected = ((params.before + params.after).inWholeMilliseconds / 1000.0 * params.fps).roundToInt()

    private fun sample(frame: ZoneFrame, x: Double, y: Double): Double {
        val x0 = x.toInt().coerceIn(0, frame.width - 2)
        val y0 = y.toInt().coerceIn(0, frame.height - 2)
        val fx = (x - x0).coerceIn(0.0, 1.0)
        val fy = (y - y0).coerceIn(0.0, 1.0)
        fun at(px: Int, py: Int) = (frame.pixels[py * frame.width + px].toInt() and 0xFF).toDouble()
        return (at(x0, y0) * (1 - fx) + at(x0 + 1, y0) * fx) * (1 - fy) + (at(x0, y0 + 1) * (1 - fx) + at(x0 + 1, y0 + 1) * fx) * fy
    }

    companion object {
        /** Côté de la zone lue : 0,75 pixel par pixel de référence, l'anneau (4 px) en garde 3. */
        const val SIZE = 150

        private const val DIRECTIONS = 72
        private const val SHIFT = 0.75
        private val CENTERS = listOf(0.0 to 0.0, SHIFT to 0.0, -SHIFT to 0.0, 0.0 to SHIFT, 0.0 to -SHIFT)
    }
}

/**
 * Kills sans icône parmi [seen] : à écarter seulement si l'icône se lit dans cette capture, c'est-à-dire si [minShare]
 * au moins des kills lisibles ont la leur.
 */
internal fun withoutIcon(seen: List<IconSeen>, minShare: Double): Set<Int> {
    val yes = seen.count { it == IconSeen.YES }
    val no = seen.count { it == IconSeen.NO }
    if (yes == 0 || yes < minShare * (yes + no)) return emptySet()
    return seen.indices.filter { seen[it] == IconSeen.NO }.toSet()
}

/** Numéros, dans [kills], de ceux que le jeu n'a pas marqués de son icône ([KillIconParams]). */
internal suspend fun killsWithoutIcon(
    ctx: AnalysisContext,
    id: String,
    params: KillIconParams,
    feed: KillfeedParams,
    kills: List<Duration>,
): Set<Int> {
    val video = ctx.media.video ?: return emptySet()
    if (kills.isEmpty()) return emptySet()
    val region = feed.referenceWidth?.let {
        ScreenGeometry.rescale(params.region, it.toDouble() / feed.referenceHeight, video.width.toDouble() / video.height, RegionAnchor.CENTER)
    } ?: params.region
    val width = (region.width * video.width).roundToInt().coerceIn(2, video.width)
    val height = (region.height * video.height).roundToInt().coerceIn(2, video.height)
    val zone = FrameZone(
        (region.x * video.width).roundToInt().coerceIn(0, video.width - width),
        (region.y * video.height).roundToInt().coerceIn(0, video.height - height),
        width, height, KillIconReader.SIZE, KillIconReader.SIZE, DARKEST,
    )
    val reader = KillIconReader(params, KillIconReader.SIZE / (params.region.height * feed.referenceHeight))
    val semaphore = Semaphore(PARALLEL_READS)
    val seen = try {
        coroutineScope {
            kills.map { kill ->
                async {
                    semaphore.withPermit {
                        val shares = mutableListOf<Double>()
                        var blinded = 0
                        val from = (kill - params.before).coerceAtLeast(Duration.ZERO)
                        ctx.frames.extractRange(
                            spec = FrameSpec.fps(params.fps, feed.hwaccel),
                            zones = listOf(zone),
                            from = from,
                            length = minOf(params.before + params.after, ctx.media.duration - from).coerceAtLeast(100.milliseconds),
                            label = id,
                            progress = ProgressReporter.NONE,
                            onReset = { shares.clear(); blinded = 0 },
                            onFrame = { _, zones ->
                                shares += reader.share(zones[0])
                                if (reader.blinded(zones[0])) blinded++
                            },
                        )
                        reader.verdict(shares, blinded)
                    }
                }
            }.awaitAll()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Un contrôle en plus : s'il ne se fait pas, les kills lus dans le killfeed restent.
        log.warn(e) { "$id : icône de kill non relue, aucun kill écarté" }
        return emptySet()
    }
    val rejected = withoutIcon(seen, params.minShare)
    log.info {
        "$id : icône de kill vue pour ${seen.count { it == IconSeen.YES }} kill(s) sur ${kills.size}" +
            (if (rejected.isEmpty()) "" else ", écartés : " + rejected.joinToString { Durations.format(kills[it]) }) +
            (if (rejected.isEmpty() && IconSeen.NO in seen) ", trop peu pour écarter les autres" else "")
    }
    return rejected
}

/** Canal le plus sombre : l'anneau blanc y ressort, un décor coloré même très clair non. */
private const val DARKEST = "min(min(r(X,Y),g(X,Y)),b(X,Y))"

private const val PARALLEL_READS = 3
