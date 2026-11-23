package dev.highlights.export

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.highlights.core.dsp.RealFft
import dev.highlights.core.ffmpeg.FfmpegCommand
import dev.highlights.core.ffmpeg.FfmpegService
import dev.highlights.core.ffmpeg.StdoutHandler
import dev.highlights.core.model.AudioLayout
import dev.highlights.core.model.AudioRole
import dev.highlights.core.model.AudioTracks
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.SpeakerSettings
import dev.highlights.core.model.TimeRange
import dev.highlights.core.serialization.Durations
import dev.highlights.editing.story.Caption
import dev.highlights.editing.story.Speaker
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Path
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/**
 * Une couleur par ami : la piste du chat (Discord) mélange tous les coéquipiers sur une seule piste. Chaque phrase d'un
 * ami reçoit l'empreinte de sa voix ([SpeakerEmbedder], WeSpeaker ResNet34 en ONNX, ~26 Mo), les phrases de toute la
 * vidéo sont regroupées par voix ([VoiceClusters]) et chaque groupe devient un ami ([Caption.voice]) : 0 pour celui
 * qui parle le plus, et ainsi de suite, si bien que chacun garde sa couleur du début à la fin. Sans modèle, ou en
 * échec, les phrases restent sans voix (couleur commune des amis) : jamais d'export en échec pour ça.
 */
class FriendVoices(private val ffmpeg: FfmpegService) {
    /** Résultat : les sous-titres (voix posées) et le nombre d'amis distingués. */
    data class Result(val captions: Map<Path, List<Caption>>, val friends: Int)

    suspend fun assign(captions: Map<Path, List<Caption>>, medias: Map<Path, MediaInfo>, layout: AudioLayout, settings: SpeakerSettings): Result {
        val model = settings.model?.let { Path.of(it) }?.takeIf { settings.enabled && it.isRegularFile() }
        val friendLines = captions.flatMap { (path, list) -> list.filter { it.speaker == Speaker.FRIEND }.map { path to it } }
        if (model == null || friendLines.isEmpty()) return Result(captions, 0)
        return try {
            SpeakerEmbedder(model).use { embedder ->
                val embeddings = mutableMapOf<Caption, FloatArray>()
                for ((path, lines) in friendLines.groupBy({ it.first }, { it.second })) {
                    val media = medias[path] ?: continue
                    val track = AudioTracks.of(media.audio, layout).indexOf(AudioRole.CHAT) ?: continue
                    val span = lines.map { it.range }.reduce { a, b -> a.union(b) }
                    val from = (span.start - PAD).coerceAtLeast(Duration.ZERO)
                    val audio = decode(media, TimeRange(from, span.end + PAD), track)
                    for (line in lines) {
                        val spoken = spokenRange(line)
                        val s = ((spoken.start - PAD - from).inWholeMilliseconds * RATE / 1000).toInt().coerceIn(0, audio.size)
                        val e = ((spoken.end + PAD - from).inWholeMilliseconds * RATE / 1000).toInt().coerceIn(s, audio.size)
                        if (e - s >= KaldiFbank.FRAME) embeddings[line] = embedder.embed(audio.copyOfRange(s, e))
                    }
                }
                val items = friendLines.map { it.second }.filter { it in embeddings }
                val strong = items.filter { spokenRange(it).length >= STRONG }
                val clusters = VoiceClusters.cluster(strong.map { embeddings.getValue(it) }, strong.map { spokenRange(it).length.inWholeMilliseconds / 1000.0 }, settings.threshold, settings.maxFriends)
                val centroids = clusters.centroids
                val voices = mutableMapOf<Caption, Int>()
                strong.forEachIndexed { i, c -> voices[c] = clusters.labels[i] }
                // Phrases courtes (« Nice. », « Ok. ») : à la voix qui leur ressemble le plus.
                for (c in items) if (c !in voices && centroids.isNotEmpty()) voices[c] = VoiceClusters.nearest(embeddings.getValue(c), centroids)
                log.info { "Voix du chat : ${centroids.size} ami(s) sur ${items.size} phrases (${strong.size} assez longues pour les regrouper)" }
                Result(captions.mapValues { (_, list) -> list.map { c -> voices[c]?.let { v -> c.copy(voice = v) } ?: c } }, centroids.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn(e) { "Reconnaissance des voix du chat impossible, une seule couleur pour les amis : ${e.message}" }
            Result(captions, 0)
        }
    }

    /** Ce qui est vraiment dit : du premier au dernier mot (l'affichage, lui, dure plus longtemps). */
    private fun spokenRange(c: Caption): TimeRange =
        if (c.words.isEmpty()) c.range else TimeRange(c.words.first().range.start, maxOf(c.words.first().range.start, c.words.last().range.end))

    private suspend fun decode(media: MediaInfo, range: TimeRange, track: Int): FloatArray {
        var samples = FloatArray(0)
        ffmpeg.run(
            FfmpegCommand(
                listOf(
                    "-ss", Durations.ffmpegSecondsPrecise(range.start), "-t", Durations.ffmpegSeconds(range.length), "-i", media.path.toString(),
                    "-map", "0:a:$track", "-vn", "-ac", "1", "-ar", "$RATE", "-f", "f32le", "-acodec", "pcm_f32le", "pipe:1",
                ),
                "voix des amis ${media.path.name}",
            ),
            StdoutHandler.Binary { input ->
                val bytes = input.readAllBytes()
                samples = FloatArray(bytes.size / 4).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            },
        )
        return samples
    }

    companion object {
        const val RATE = 16000

        /** Un peu de son autour des mots : les instants de whisper coupent parfois l'attaque ou la fin. */
        val PAD = 150.milliseconds

        /** Phrase assez longue pour une empreinte fiable : seules celles-là forment les groupes. */
        val STRONG = 1.seconds
    }
}

/**
 * Empreinte d'une voix : bancs de filtres « Kaldi » (80 bandes, comme à l'entraînement de WeSpeaker), puis le réseau
 * ONNX, qui rend un vecteur de 256 valeurs ; deux phrases d'une même personne ont des vecteurs proches (cosinus).
 */
class SpeakerEmbedder(model: Path, threads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.toString(), OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) })
    private val input = session.inputNames.first()
    private val fbank = KaldiFbank()

    /** [samples] : mono 16 kHz, entre −1 et 1. */
    fun embed(samples: FloatArray): FloatArray {
        val feats = fbank.compute(samples)
        val frames = feats.size / KaldiFbank.BINS
        OnnxTensor.createTensor(env, FloatBuffer.wrap(feats), longArrayOf(1, frames.toLong(), KaldiFbank.BINS.toLong())).use { tensor ->
            session.run(mapOf(input to tensor)).use { result ->
                @Suppress("UNCHECKED_CAST")
                return (result[0].value as Array<FloatArray>)[0]
            }
        }
    }

    override fun close() = session.close()
}

/**
 * Bancs de filtres à la manière de Kaldi (`torchaudio.compliance.kaldi.fbank`, réglages de WeSpeaker) : fenêtres de
 * 25 ms tous les 10 ms, échantillons ×32768, moyenne retirée, préaccentuation 0,97, fenêtre de Hamming, FFT de 512,
 * 80 bandes mel de 20 Hz à 8 kHz, logarithme ; puis la moyenne de chaque bande sur la phrase est retirée.
 */
class KaldiFbank {
    private val fft = RealFft(FFT)
    private val window = DoubleArray(FRAME) { 0.54 - 0.46 * cos(2 * PI * it / (FRAME - 1)) }
    private val banks: Array<DoubleArray> = melBanks()

    /** Valeurs à plat, [frames × BINS], au moins une fenêtre (l'audio trop court est complété de silence). */
    fun compute(samples: FloatArray): FloatArray {
        val padded = if (samples.size >= FRAME) samples else samples.copyOf(FRAME)
        val frames = 1 + (padded.size - FRAME) / SHIFT
        val out = FloatArray(frames * BINS)
        val buf = DoubleArray(FFT)
        val power = DoubleArray(fft.bins)
        for (f in 0 until frames) {
            val o = f * SHIFT
            var mean = 0.0
            for (i in 0 until FRAME) mean += padded[o + i] * 32768.0
            mean /= FRAME
            val x = DoubleArray(FRAME) { padded[o + it] * 32768.0 - mean }
            for (i in FRAME - 1 downTo 1) x[i] -= PREEMPH * x[i - 1]
            x[0] -= PREEMPH * x[0]
            java.util.Arrays.fill(buf, 0.0)
            for (i in 0 until FRAME) buf[i] = x[i] * window[i]
            fft.power(buf, power)
            for (b in 0 until BINS) {
                var e = 0.0
                val bank = banks[b]
                for (k in bank.indices) e += bank[k] * power[k]
                out[f * BINS + b] = ln(maxOf(e, EPS)).toFloat()
            }
        }
        for (b in 0 until BINS) {
            var m = 0.0
            for (f in 0 until frames) m += out[f * BINS + b]
            m /= frames
            for (f in 0 until frames) out[f * BINS + b] = (out[f * BINS + b] - m).toFloat()
        }
        return out
    }

    private fun melBanks(): Array<DoubleArray> {
        fun mel(f: Double) = 1127.0 * ln(1 + f / 700.0)
        val low = mel(LOW_HZ)
        val high = mel(RATE / 2.0)
        val delta = (high - low) / (BINS + 1)
        val bins = FFT / 2
        return Array(BINS) { b ->
            val left = low + b * delta
            val center = left + delta
            val right = center + delta
            DoubleArray(bins) { k ->
                val m = mel(k * RATE.toDouble() / FFT)
                when {
                    m > left && m <= center -> (m - left) / (center - left)
                    m > center && m < right -> (right - m) / (right - center)
                    else -> 0.0
                }
            }
        }
    }

    companion object {
        const val RATE = 16000
        const val FRAME = 400
        const val SHIFT = 160
        const val FFT = 512
        const val BINS = 80
        private const val PREEMPH = 0.97
        private const val LOW_HZ = 20.0
        private const val EPS = 1.1920928955078125e-07
    }
}

/**
 * Regroupement des empreintes par voix : agglomératif à lien moyen sur le cosinus. Deux groupes fusionnent tant qu'ils
 * se ressemblent à [threshold] au moins, ou tant qu'il y en a plus que [maxGroups] ; un groupe de moins de [MIN_SPEECH]
 * secondes de parole rejoint le plus proche (un éclat de rire, un bruit, pas un ami de plus).
 */
object VoiceClusters {
    const val MIN_SPEECH = 3.0

    class Clusters(val labels: IntArray, val centroids: List<FloatArray>)

    fun cluster(embeddings: List<FloatArray>, seconds: List<Double>, threshold: Double, maxGroups: Int): Clusters {
        if (embeddings.isEmpty()) return Clusters(IntArray(0), emptyList())
        val unit = embeddings.map(::normalized)
        val n = unit.size
        val sim = Array(n) { i -> DoubleArray(n) { j -> dot(unit[i], unit[j]) } }
        var groups = (0 until n).map { mutableListOf(it) }.toMutableList()
        fun link(a: List<Int>, b: List<Int>): Double = a.sumOf { i -> b.sumOf { j -> sim[i][j] } } / (a.size * b.size)
        while (groups.size > 1) {
            var best = Double.NEGATIVE_INFINITY
            var pair = 0 to 1
            for (i in groups.indices) for (j in i + 1 until groups.size) {
                val l = link(groups[i], groups[j])
                if (l > best) { best = l; pair = i to j }
            }
            val small = groups.size > 1 && groups.any { g -> g.sumOf { seconds[it] } < MIN_SPEECH }
            if (best < threshold && groups.size <= maxGroups && !small) break
            if (best < threshold && groups.size <= maxGroups && small) {
                // Le plus petit groupe rejoint celui qui lui ressemble le plus.
                val g = groups.indices.minBy { k -> groups[k].sumOf { seconds[it] } }
                val target = groups.indices.filter { it != g }.maxBy { link(groups[g], groups[it]) }
                groups[target].addAll(groups[g])
                groups.removeAt(g)
                continue
            }
            groups[pair.first].addAll(groups[pair.second])
            groups.removeAt(pair.second)
        }
        // Le plus bavard d'abord : il prend la première couleur.
        groups = groups.sortedByDescending { g -> g.sumOf { seconds[it] } }.toMutableList()
        val labels = IntArray(n)
        groups.forEachIndexed { k, g -> g.forEach { labels[it] = k } }
        val centroids = groups.map { g ->
            val c = FloatArray(unit[0].size)
            g.forEach { i -> for (d in c.indices) c[d] += unit[i][d] }
            normalized(c)
        }
        return Clusters(labels, centroids)
    }

    /** Groupe dont le centre ressemble le plus à [embedding]. */
    fun nearest(embedding: FloatArray, centroids: List<FloatArray>): Int {
        val u = normalized(embedding)
        return centroids.indices.maxBy { dot(u, centroids[it]) }
    }

    private fun normalized(v: FloatArray): FloatArray {
        val norm = sqrt(v.sumOf { (it * it).toDouble() }).takeIf { it > 0 } ?: 1.0
        return FloatArray(v.size) { (v[it] / norm).toFloat() }
    }

    private fun dot(a: FloatArray, b: FloatArray): Double {
        var s = 0.0
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}
