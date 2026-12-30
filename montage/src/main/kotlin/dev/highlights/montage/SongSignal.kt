package dev.highlights.montage

import dev.highlights.core.dsp.RealFft
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Outils de signal de l'écoute piste par piste ([SongMoments], [SongPins]) : bords en miroir, centiles interpolés. */
internal object SongSignal {
    fun quantile(values: DoubleArray, q: Double): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sortedArray()
        val at = q * (sorted.size - 1)
        val i = floor(at).toInt()
        return if (i + 1 >= sorted.size) sorted.last() else sorted[i] + (at - i) * (sorted[i + 1] - sorted[i])
    }

    /** Indice en miroir (d c b a | a b c d | d c b a). */
    private fun mirror(i: Int, n: Int): Int {
        val k = i.mod(2 * n)
        return if (k < n) k else 2 * n - 1 - k
    }

    fun gaussian(x: DoubleArray, sigma: Double): DoubleArray {
        if (x.isEmpty()) return x
        val radius = (4 * sigma + 0.5).toInt()
        val kernel = DoubleArray(radius + 1) { exp(-0.5 * (it / sigma) * (it / sigma)) }
        val norm = kernel[0] + 2 * kernel.drop(1).sum()
        val n = x.size
        return DoubleArray(n) { i ->
            var acc = kernel[0] * x[i]
            for (k in 1..radius) {
                val a = if (i - k >= 0) x[i - k] else x[mirror(i - k, n)]
                val b = if (i + k < n) x[i + k] else x[mirror(i + k, n)]
                acc += kernel[k] * (a + b)
            }
            acc / norm
        }
    }

    /** Maximum sur [size] valeurs autour de chacune (taille paire : une de plus avant qu'après). */
    fun maximum(x: DoubleArray, size: Int): DoubleArray {
        val before = size / 2
        val after = size - before - 1
        val n = x.size
        val out = DoubleArray(n)
        // File des maxima possibles : chaque valeur y entre et en sort une fois.
        val queue = IntArray(n)
        var head = 0
        var tail = 0
        var next = 0
        for (i in 0 until n) {
            while (next < n && next <= i + after) {
                while (tail > head && x[queue[tail - 1]] <= x[next]) tail--
                queue[tail++] = next++
            }
            while (queue[head] < i - before) head++
            out[i] = x[queue[head]]
        }
        return out
    }

    /** Médiane sur [size] valeurs (impair). */
    fun median(x: DoubleArray, size: Int): DoubleArray {
        val n = x.size
        if (n == 0) return x
        val r = size / 2
        val window = DoubleArray(size) { x[mirror(it - r, n)] }.also { it.sort() }
        return DoubleArray(n) { i ->
            if (i > 0) {
                var k = window.binarySearch(x[mirror(i - 1 - r, n)])
                val add = x[mirror(i + r, n)]
                while (k + 1 < size && window[k + 1] < add) { window[k] = window[k + 1]; k++ }
                while (k > 0 && window[k - 1] > add) { window[k] = window[k - 1]; k-- }
                window[k] = add
            }
            window[r]
        }
    }

    private fun hann(n: Int) = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }

    /** Une bande de fréquences dont on suit les attaques. */
    data class Band(val low: Double, val high: Double)

    /**
     * Flux des attaques de chaque bande de [bands] : ce qui monte entre deux trames à [lag] trames d'écart (échelle
     * logarithmique, amplitude × [gain]), pour [frames] trames de [size] échantillons tous les [hop].
     */
    fun flux(x: FloatArray, rate: Int, size: Int, hop: Int, frames: Int, lag: Int, gain: Double, bands: List<Band>): List<DoubleArray> {
        val fft = RealFft(size)
        val window = hann(size)
        val buffer = DoubleArray(size)
        val power = DoubleArray(fft.bins)
        val out = bands.map { DoubleArray(frames) }
        val ranges = bands.map { b -> (0 until fft.bins).filter { k -> (k.toDouble() * rate / size).let { it >= b.low && it < b.high } }.let { it.first()..it.last() } }
        val first = ranges.minOf { it.first }
        val last = ranges.maxOf { it.last }
        val ring = Array(lag + 1) { DoubleArray(fft.bins) }
        for (f in 0 until frames) {
            val start = f * hop
            for (i in 0 until size) buffer[i] = x[start + i] * window[i]
            fft.power(buffer, power)
            val now = ring[f % (lag + 1)]
            for (k in first..last) now[k] = ln(1 + gain * sqrt(power[k]))
            if (f < lag) continue
            val then = ring[(f - lag) % (lag + 1)]
            ranges.forEachIndexed { b, range ->
                var sum = 0.0
                for (k in range) sum += max(0.0, now[k] - then[k])
                out[b][f] = sum
            }
        }
        return out
    }

    /** Sommes cumulées des carrés : le volume de n'importe quel passage en deux lectures. */
    class Energy(x: FloatArray) {
        private val sums = DoubleArray(x.size + 1).also { s -> for (i in x.indices) s[i + 1] = s[i] + x[i].toDouble() * x[i] }
        val size: Int get() = sums.size - 1

        fun sum(from: Int, to: Int): Double {
            val a = from.coerceIn(0, size)
            val b = to.coerceIn(a, size)
            return sums[b] - sums[a]
        }

        /** Volume (dB) d'un passage ; −100 s'il est vide. */
        fun db(from: Int, to: Int): Double {
            val a = from.coerceIn(0, size)
            val b = to.coerceIn(a, size)
            return if (b == a) -100.0 else 20 * log10(sqrt((sums[b] - sums[a]) / (b - a)) + 1e-5)
        }

        /** Volume (dB) sur [window] échantillons autour de chaque trame. */
        fun curve(frames: Int, hop: Int, center: Int, window: Int): DoubleArray = DoubleArray(frames) { i ->
            val m = i * hop + center
            10 * log10(sum(m - window / 2, m + window / 2) / window + 1e-9)
        }
    }

    /** Part de l'énergie de [x] entre [from] et [to] sous [below] Hz. */
    fun lowShare(x: FloatArray, rate: Int, from: Int, to: Int, below: Double): Double {
        val a = max(0, from)
        val n = min(x.size, to) - a
        if (n < 100) return 1.0
        var total = 0.0
        for (i in 0 until n) total += x[a + i].toDouble() * x[a + i]
        var low = 0.0
        var sum = 0.0
        var k = 0
        while (k.toDouble() * rate / n < below) {
            // Une raie à la fois : il n'y en a que quelques dizaines sous [below].
            val c = 2 * cos(2 * PI * k / n)
            var s1 = 0.0
            var s2 = 0.0
            for (i in 0 until n) { val s = x[a + i] + c * s1 - s2; s2 = s1; s1 = s }
            val p = s1 * s1 + s2 * s2 - c * s1 * s2
            if (k == 0) sum += p
            low += p
            k++
        }
        return low / ((n * total + sum) / 2 + 1e-12)
    }
}
