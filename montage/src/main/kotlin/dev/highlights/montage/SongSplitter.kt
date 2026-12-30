package dev.highlights.montage

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.highlights.core.dsp.Fft
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Sépare un morceau en pistes, rendues au fil de l'eau ([SongSplitter] en vrai, un faux dans les tests). */
fun interface PartSplitter {
    /**
     * [onStep] : part faite (0..1), appelé avant chaque segment ; y lever une exception arrête la séparation.
     * [emit] : la suite du son de chaque piste, dans l'ordre du morceau.
     */
    fun split(song: Stereo, onStep: (Double) -> Unit, emit: (Map<SongPart, Stereo>) -> Unit)
}

/** Son stéréo à [SongParts.RATE] Hz. */
class Stereo(val left: FloatArray, val right: FloatArray) {
    val size: Int get() = left.size
}

/**
 * Sépare un morceau en voix, batterie, basse et reste avec le réseau « htdemucs » de Demucs (Meta, licence MIT), exporté en
 * ONNX par `outils/exporter-demucs.py` : ni Python ni réseau. Le fichier ne contient que le réseau ; les transformées de
 * Fourier, que l'ONNX rend mal, et l'assemblage des morceaux sont ici, avec les réglages mêmes de Demucs.
 */
class SongSplitter(model: Path, threads: Int = threads()) : PartSplitter, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session = env.createSession(model.toString(), OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) })

    override fun split(song: Stereo, onStep: (Double) -> Unit, emit: (Map<SongPart, Stereo>) -> Unit) {
        val total = song.size
        var sum = 0.0
        for (i in 0 until total) sum += (song.left[i].toDouble() + song.right[i]) / 2
        val mean = sum / max(1, total)
        var squares = 0.0
        for (i in 0 until total) ((song.left[i].toDouble() + song.right[i]) / 2 - mean).let { squares += it * it }
        val deviation = sqrt(squares / max(1, total - 1)) + 1e-8
        // Un segment en mémoire, pas le morceau : quatre pistes stéréo de cinq minutes prendraient 400 Mo.
        val out = List(PARTS.size * 2) { FloatArray(SEGMENT) }
        val weights = FloatArray(SEGMENT)
        val offsets = (0 until total step STRIDE).toList()
        val mix = FloatArray(2 * SEGMENT)
        for ((step, offset) in offsets.withIndex()) {
            onStep(step.toDouble() / offsets.size)
            // Le dernier segment, plus court, prend le son qui le précède plutôt que du silence.
            val length = min(SEGMENT, total - offset)
            val trim = (SEGMENT - length) / 2
            for (i in 0 until SEGMENT) {
                val at = offset - trim + i
                val inside = at in 0 until total
                mix[i] = if (inside) ((song.left[at] - mean) / deviation).toFloat() else 0f
                mix[SEGMENT + i] = if (inside) ((song.right[at] - mean) / deviation).toFloat() else 0f
            }
            val parts = segment(mix)
            for (i in 0 until length) {
                val w = min(i + 1, SEGMENT - i).toFloat() / (SEGMENT / 2)
                weights[i] += w
                for (c in out.indices) out[c][i] += w * parts[c * SEGMENT + trim + i]
            }
            // Le segment suivant commence [STRIDE] plus loin : ce qui le précède ne bougera plus.
            val ready = min(STRIDE, length)
            val done = out.map { track -> FloatArray(ready) { (track[it] / weights[it] * deviation + mean).toFloat() } }
            emit(PARTS.withIndex().associate { (k, part) -> part to Stereo(done[2 * k], done[2 * k + 1]) })
            for (track in out + listOf(weights)) {
                track.copyInto(track, 0, STRIDE, SEGMENT)
                track.fill(0f, SEGMENT - STRIDE)
            }
        }
    }

    /** Un segment ([SEGMENT] échantillons, gauche puis droite) : les quatre pistes à la suite, gauche puis droite. */
    internal fun segment(mix: FloatArray): FloatArray {
        val spectrum = Spectrum.of(mix)
        OnnxTensor.createTensor(env, direct(mix), longArrayOf(1, 2, SEGMENT.toLong())).use { wave ->
            OnnxTensor.createTensor(env, direct(spectrum), longArrayOf(1, 4, Spectrum.BINS.toLong(), Spectrum.FRAMES.toLong())).use { spec ->
                session.run(mapOf("mix" to wave, "spec" to spec)).use { result ->
                    val spectra = (result[0] as OnnxTensor).floatBuffer
                    val waves = (result[1] as OnnxTensor).floatBuffer
                    val out = FloatArray(PARTS.size * 2 * SEGMENT)
                    waves.get(out)
                    val one = FloatArray(4 * Spectrum.BINS * Spectrum.FRAMES)
                    for (k in PARTS.indices) {
                        spectra.get(one)
                        Spectrum.addTo(one, out, k * 2 * SEGMENT)
                    }
                    return out
                }
            }
        }
    }

    private fun direct(x: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(x.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(x).rewind()

    override fun close() = session.close()

    companion object {
        /** Longueur des segments sur lesquels le réseau a été entraîné (7,8 s), et l'avance de l'un au suivant. */
        const val SEGMENT = 343980
        private const val STRIDE = (SEGMENT * 0.9).toInt()

        /** Ordre des pistes rendues par le réseau. */
        private val PARTS = listOf(SongPart.DRUMS, SongPart.BASS, SongPart.OTHER, SongPart.VOCALS)

        /** La moitié des fils du processeur : les autres ne l'accélèrent guère, et l'ordinateur reste utilisable. */
        fun threads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 12)
    }

    /** Transformée de Fourier à court terme de Demucs : 4096 points, un quart d'avance, fenêtre de Hann, bords en miroir. */
    internal object Spectrum {
        private const val SIZE = 4096
        private const val HOP = SIZE / 4
        const val BINS = SIZE / 2
        const val FRAMES = (SEGMENT + HOP - 1) / HOP
        private const val PAD = HOP / 2 * 3
        private val window = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / SIZE) }
        private val scale = 1 / sqrt(SIZE.toDouble())

        /** Quatre fenêtres au carré se recouvrent partout : leur somme est constante. */
        private const val OVERLAP = 1.5

        private fun mirror(i: Int): Int = if (i < 0) -i else if (i >= SEGMENT) 2 * (SEGMENT - 1) - i else i

        /** [mix] gauche puis droite → réel et imaginaire de chaque canal, [BINS] × [FRAMES]. Les deux canaux en une FFT. */
        fun of(mix: FloatArray): FloatArray {
            val out = FloatArray(4 * BINS * FRAMES)
            val plane = BINS * FRAMES
            val re = DoubleArray(SIZE)
            val im = DoubleArray(SIZE)
            for (f in 0 until FRAMES) {
                for (i in 0 until SIZE) {
                    val at = mirror(f * HOP + i - PAD)
                    re[i] = mix[at] * window[i] * scale
                    im[i] = mix[SEGMENT + at] * window[i] * scale
                }
                Fft.transform(re, im)
                for (k in 0 until BINS) {
                    val m = (SIZE - k) % SIZE
                    val at = k * FRAMES + f
                    out[at] = ((re[k] + re[m]) / 2).toFloat()
                    out[plane + at] = ((im[k] - im[m]) / 2).toFloat()
                    out[2 * plane + at] = ((im[k] + im[m]) / 2).toFloat()
                    out[3 * plane + at] = ((re[m] - re[k]) / 2).toFloat()
                }
            }
            return out
        }

        /** Le son du spectre [spec] (même forme que [of]) ajouté à [out] : gauche à [offset], droite [SEGMENT] plus loin. */
        fun addTo(spec: FloatArray, out: FloatArray, offset: Int) {
            val plane = BINS * FRAMES
            val re = DoubleArray(SIZE)
            val im = DoubleArray(SIZE)
            for (f in 0 until FRAMES) {
                re[SIZE / 2] = 0.0
                im[SIZE / 2] = 0.0
                for (k in 0 until BINS) {
                    val at = k * FRAMES + f
                    val lr = spec[at].toDouble()
                    val li = if (k == 0) 0.0 else spec[plane + at].toDouble()
                    val rr = spec[2 * plane + at].toDouble()
                    val ri = if (k == 0) 0.0 else spec[3 * plane + at].toDouble()
                    // gauche + i·droite, conjugué : une FFT directe fait alors l'inverse.
                    re[k] = lr - ri
                    im[k] = -(li + rr)
                    if (k > 0) {
                        re[SIZE - k] = lr + ri
                        im[SIZE - k] = -(rr - li)
                    }
                }
                Fft.transform(re, im)
                for (i in 0 until SIZE) {
                    val at = f * HOP + i - PAD
                    if (at !in 0 until SEGMENT) continue
                    val w = window[i] * scale / OVERLAP
                    out[offset + at] += (re[i] * w).toFloat()
                    out[offset + SEGMENT + at] += (-im[i] * w).toFloat()
                }
            }
        }
    }
}
