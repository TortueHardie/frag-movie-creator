package dev.highlights.montage

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/** Ce qui se passe dans le morceau à un instant ([SongMoment]). */
enum class MomentKind {
    IMPACT, VOICE_IN, DRUMS_IN, BASS_IN, MELODY_IN, SILENCE, HOOK, WORD, LINE_END, SHOUT, FILL, DRUM_HARD, DRUM;

    val entry: Boolean get() = this == VOICE_IN || this == DRUMS_IN || this == BASS_IN || this == MELODY_IN
    val drum: Boolean get() = this == DRUM_HARD || this == DRUM
}

/**
 * Un moment du morceau à [at] secondes, de force [strength] (0..1). [drumHit] : une frappe de batterie y tombe aussi ;
 * [hard] : c'est une grosse caisse ou une caisse claire.
 */
data class SongMoment(val at: Double, val kind: MomentKind, val strength: Double, val drumHit: Boolean = false, val hard: Boolean = false)

/**
 * Les moments d'un morceau écouté piste par piste ([SongParts]) : une piste qui entre, tout qui s'arrête puis frappe, un
 * impact (plusieurs pistes montent ensemble), le refrain et les mots forts, chaque frappe de batterie. Les choix viennent
 * de l'utilisateur (30/12, huit morceaux jugés à l'écoute) : impacts, entrées, frappes après un silence, refrains et mots
 * d'abord ; frappes dures ensuite ; fins de phrase, cris et roulements en complément seulement.
 */
class SongMoments private constructor(
    val duration: Double,
    val moments: List<SongMoment>,
    val kicks: DoubleArray,
    val snares: DoubleArray,
    /** Instants des mots calés sur une attaque de la voix. */
    val words: List<Double>,
) {
    companion object {
        private const val RATE = 22050
        private const val HOP = 110
        private const val SIZE = 1024
        private const val DT = HOP.toDouble() / RATE

        /**
         * Les seuils ont été réglés sur un mono de somme √2/2·(gauche + droite), pas sur la moyenne : à la moyenne, une
         * caisse claire discrète sur cinq passait dessous (« Big Dawgs »).
         */
        private const val GAIN = 1.4142135623730951

        /** Mots sur lesquels un kill a du sens. */
        private val STRONG = (
            "shot shoot shoots gun guns bang boom kill killed killer killing dead death die dies dying blood bleed bleeding fire burn burning burns down drop " +
                "fall fight war hit bullet bullets blast smoke run back gone destroy enemy hell bodies body head trigger knife cut blow explode"
            ).split(" ").toSet()

        /** Repères d'appoint : ils comblent les trous, sans jamais prendre la place d'un grand moment. */
        private val WEAK = mapOf(MomentKind.LINE_END to 0.3, MomentKind.SHOUT to 0.4, MomentKind.FILL to 0.4)

        private fun r3(x: Double) = round(x * 1000) / 1000
        private fun r2(x: Double) = round(x * 100) / 100
        private fun norm(s: String) = s.lowercase().filter { it in 'a'..'z' || it == '\'' }

        /** Mots du titre d'un fichier (« Artiste - Titre (remix) ») : chantés, ils comptent comme des mots forts. */
        fun titleWords(name: String): Set<String> =
            name.substringAfterLast(" - ").substringBefore("(").split(Regex("[^\\p{L}']+")).map(::norm).filter { it.length >= 4 }.toSet()

        fun of(parts: SongParts, music: MusicAnalysis, title: Set<String>): SongMoments {
            val tracks = parts.tracks.mapValues { Decimator.half(it.value, GAIN) }
            return Listener(tracks, parts.lines, music, title).listen()
        }
    }

    private class Spotted(var at: Double, val kind: MomentKind, var strength: Double, val labels: MutableSet<String>, var drum: Boolean = false, var hard: Boolean = false)

    private class Listener(tracks: Map<SongPart, FloatArray>, val lines: List<List<SungWord>>, music: MusicAnalysis, val title: Set<String>) {
        val size = tracks.values.minOf { it.size }
        val tracks = tracks.mapValues { it.value.copyOf(size) }
        val n = (size - SIZE) / HOP + 1
        val period = 60 / music.bpm
        val beats = music.beats.map { it.inWholeMicroseconds / 1e6 }
        val found = mutableListOf<Spotted>()

        fun time(frame: Int) = (frame * HOP + SIZE / 2.0) / RATE
        fun attack(frame: Int) = time(frame) - 0.010
        fun frame(at: Double) = (at / DT).toInt()
        fun DoubleArray.part(from: Int, to: Int) = copyOfRange(from.coerceIn(0, size), to.coerceIn(from.coerceIn(0, size), size))
        fun DoubleArray.mean(from: Int, to: Int) = part(from, to).let { if (it.isEmpty()) -100.0 else it.average() }
        fun DoubleArray.top(from: Int, to: Int) = part(from, to).maxOrNull() ?: -100.0

        fun peaks(raw: DoubleArray, share: Double, gap: Double = 0.09): Pair<IntArray, DoubleArray> {
            val top = SongSignal.quantile(raw, 0.99) + 1e-9
            val local = SongSignal.maximum(raw, 2 * (gap / DT).toInt() + 1)
            val base = SongSignal.gaussian(raw, 0.4 / DT)
            val at = raw.indices.filter { raw[it] == local[it] && raw[it] > share * top && raw[it] > 1.3 * base[it] }.toIntArray()
            return at to DoubleArray(at.size) { (raw[at[it]] / top).coerceIn(0.0, 1.0) }
        }

        fun fluxes(part: SongPart, vararg bands: Pair<Double, Double>) =
            SongSignal.flux(tracks.getValue(part), RATE, SIZE, HOP, n, 3, 1.0, bands.map { SongSignal.Band(it.first, it.second) }).map { SongSignal.gaussian(it, 1.5) }

        fun add(at: Double, kind: MomentKind, strength: Double, label: String = kind.name) {
            found += Spotted(r3(at), kind, WEAK[kind] ?: r2(strength.coerceIn(0.0, 1.0)), mutableSetOf(label))
        }

        fun near(times: DoubleArray, at: Double, reach: Double): Int? =
            times.indices.minByOrNull { abs(times[it] - at) }?.takeIf { abs(times[it] - at) <= reach }

        fun listen(): SongMoments {
            val level = tracks.mapValues { SongSignal.Energy(it.value).curve(n, HOP, SIZE / 2, (0.05 * RATE).toInt()) }
            val mix = FloatArray(size) { i -> tracks.values.sumOf { it[i].toDouble() }.toFloat() }
            val all = SongSignal.Energy(mix).curve(n, HOP, SIZE / 2, (0.06 * RATE).toInt())
            val drums = level.getValue(SongPart.DRUMS)
            val (low, highs, mids, any) = fluxes(SongPart.DRUMS, 30.0 to 130.0, 1500.0 to 7000.0, 160.0 to 450.0, 30.0 to 8000.0)
            val kicks = peaks(low, 0.45).first.map(::attack).toDoubleArray()
            val snares = peaks(DoubleArray(n) { highs[it] * 0.6 + mids[it] }, 0.5).first.map(::attack).toDoubleArray()
            val hits = peaks(any, 0.3).first.map(::attack).toDoubleArray()
            val (voiceAt, _) = peaks(fluxes(SongPart.VOCALS, 150.0 to 6000.0).single(), 0.25)
            val voice = voiceAt.map(::attack).toDoubleArray()
            val melody = peaks(fluxes(SongPart.OTHER, 150.0 to 6000.0).single(), 0.45).first.map(::attack).toDoubleArray()
            val bass = peaks(fluxes(SongPart.BASS, 30.0 to 300.0).single(), 0.4, 0.12).first.map(::attack).toDoubleArray()
            val drumHits = (kicks + snares + hits).sortedArray()

            val loud = level.mapValues { SongSignal.quantile(it.value, 0.9) }
            val loudest = loud.values.max()
            fun present(p: SongPart) = loud.getValue(p) > loudest - 22

            entries(level, loud, loudest, mapOf(SongPart.VOCALS to voice, SongPart.DRUMS to drumHits, SongPart.BASS to bass, SongPart.OTHER to melody))
            silences(all, drums, drumHits)
            impacts(level, loud, ::present, (kicks + snares + bass + hits + melody).sortedArray())
            fills((kicks + snares).sortedArray())
            val words = voices(level.getValue(SongPart.VOCALS), loud.getValue(SongPart.VOCALS) >= loudest - 22, loud.getValue(SongPart.VOCALS), voiceAt, voice)
            return SongMoments(size.toDouble() / RATE, merged(drums, loudest, drumHits, kicks, snares), kicks.map(::r3).toDoubleArray(), snares.map(::r3).toDoubleArray(), words)
        }

        /** Une piste entre après s'être tue. */
        fun entries(level: Map<SongPart, DoubleArray>, loud: Map<SongPart, Double>, loudest: Double, attacks: Map<SongPart, DoubleArray>) {
            val kinds = listOf(
                Triple(SongPart.VOCALS, MomentKind.VOICE_IN, 1.5), Triple(SongPart.DRUMS, MomentKind.DRUMS_IN, 1.0),
                Triple(SongPart.BASS, MomentKind.BASS_IN, 1.0), Triple(SongPart.OTHER, MomentKind.MELODY_IN, 1.5),
            )
            for ((part, kind, away) in kinds) {
                if (loud.getValue(part) < loudest - 22) continue
                val db = level.getValue(part)
                val on = active(db, loud.getValue(part))
                val starts = (1 until n).filter { on[it] && !on[it - 1] }
                val ends = (1 until n).filter { !on[it] && on[it - 1] }
                for (c in starts) {
                    val gap = (c - (ends.lastOrNull { it < c } ?: 0)) * DT
                    val lasts = ((ends.firstOrNull { it > c } ?: n) - c) * DT
                    if (gap < away || lasts < 1.2) continue
                    val a = time(c) + 0.175
                    val full = SongSignal.quantile(db.part(c, c + (2.5 / DT).toInt()), 0.7)
                    val at = attacks.getValue(part).firstOrNull { it > a - 0.3 && it < a + 1.0 && db.top(frame(it), frame(it + 0.12) + 1) > full - 3 } ?: a
                    add(at, kind, 0.55 + 0.3 * min(1.0, gap / 8) + 0.15 * min(1.0, lasts / 8))
                }
            }
        }

        fun active(db: DoubleArray, loud: Double): BooleanArray =
            SongSignal.maximum(DoubleArray(n) { if (db[it] > loud - 16) 1.0 else 0.0 }, (0.35 / DT).toInt()).let { m -> BooleanArray(n) { m[it] > 0 } }

        /** Tout s'arrête puis revient ; une frappe après un passage calme ; une frappe seule, même après un bref silence. */
        fun silences(all: DoubleArray, drums: DoubleArray, hits: DoubleArray) {
            val coarse = SongSignal.median(DoubleArray((n + 9) / 10) { all[it * 10] }, (4 / DT / 10).toInt() or 1)
            val quiet = BooleanArray(n) { all[it] < coarse[it / 10] - 13 }
            val floor = SongSignal.quantile(all, 0.25)
            var from = -1
            for (i in 1 until n) {
                if (quiet[i] && !quiet[i - 1]) from = i
                if (!quiet[i] && quiet[i - 1] && from >= 0) {
                    val gap = (i - from) * DT
                    val back = all.mean(i, i + (0.4 / DT).toInt()) - all.mean(from, i)
                    if (gap >= 0.09 && back > 12 && all.mean(from - (1 / DT).toInt(), from) > floor) {
                        add(time(i), MomentKind.SILENCE, 0.6 + 0.25 * min(1.0, gap / 0.6) + 0.15 * min(1.0, back / 25), "RETURN")
                    }
                }
            }
            val top = SongSignal.quantile(all, 0.9)
            val stretch = (1.5 * period / DT).toInt()
            for (h in hits) {
                val i = frame(h)
                val after = all.top(i, i + (0.1 / DT).toInt())
                if (i >= stretch + 5) {
                    val before = SongSignal.quantile(drums.part(i - stretch, max(1, i - (0.05 / DT).toInt())), 0.9)
                    val just = all.mean(i - (0.2 / DT).toInt(), max(1, i - (0.05 / DT).toInt()))
                    if (drums.top(i, i + (0.1 / DT).toInt()) - before > 14 && after - just > 12 && after > top - 12) {
                        add(h, MomentKind.SILENCE, 0.65 + 0.3 * min(1.0, (after - before) / 30))
                    }
                }
            }
            for (h in hits) {
                val i = frame(h)
                if (i < (0.3 / DT).toInt()) continue
                val just = SongSignal.quantile(all.part(i - (0.22 / DT).toInt(), i - (0.05 / DT).toInt()), 0.5)
                val after = all.top(i, i + (0.1 / DT).toInt())
                if (just < top - 17 && after > top - 5 && after - just > 18) add(h, MomentKind.SILENCE, 0.6 + 0.3 * min(1.0, (after - just) / 35))
            }
        }

        /** Plusieurs pistes montent ensemble, mesuré sur deux mesures de part et d'autre. */
        fun impacts(level: Map<SongPart, DoubleArray>, loud: Map<SongPart, Double>, present: (SongPart) -> Boolean, hits: DoubleArray) {
            val w = (8 * period / DT).toInt()
            val rise = DoubleArray(n)
            for ((part, db) in level) {
                if (!present(part)) continue
                val sums = DoubleArray(n + 1)
                for (i in 0 until n) sums[i + 1] = sums[i] + max(db[i], loud.getValue(part) - 30)
                val weight = if (part == SongPart.DRUMS || part == SongPart.BASS) 1.3 else 1.0
                for (i in w until n - w) rise[i] += ((sums[i + w] - 2 * sums[i] + sums[i - w]) / w).coerceIn(0.0, 20.0) * weight
            }
            val local = SongSignal.maximum(rise, w)
            val two = (2 * period / DT).toInt()
            for (i in 0 until n) {
                if (rise[i] != local[i] || rise[i] <= 12) continue
                val at = hits.filter { abs(it - time(i)) < period * 4.3 }.maxByOrNull { h ->
                    val f = frame(h)
                    level.filterKeys(present).values.sumOf { (it.mean(f, f + two) - it.mean(f - two, max(1, f - 4))).coerceIn(-5.0, 20.0) } - abs(h - time(i)) / period
                } ?: time(i)
                val entry = found.filter { it.kind.entry && abs(it.at - at) < 2.6 * period }.minByOrNull { abs(it.at - at) }
                add(entry?.at ?: at, MomentKind.IMPACT, 0.55 + 0.45 * min(1.0, rise[i] / 45))
            }
        }

        /** Roulement : un temps bien plus chargé que d'habitude, puis le temps suivant. */
        fun fills(hits: DoubleArray) {
            val density = beats.map { b -> hits.count { it >= b - 0.03 && it < b + period - 0.03 }.toDouble() }.toDoubleArray()
            val fills = (8 until beats.size - 1).mapNotNull { i ->
                val usual = SongSignal.quantile(density.part(i - 16, i + 16), 0.5)
                (beats[i] to 0.4 + 0.08 * (density[i] - usual)).takeIf { density[i] >= max(4.0, usual + 2) && density[i] > density[i - 4] && density[i + 1] < density[i] }
            }
            for ((at, s) in fills) if (fills.count { abs(at - it.first) < 16 * period } <= 3) add(at, MomentKind.FILL, s)
        }

        /** Cris, refrain, mots forts et fins de phrase, calés sur l'attaque de la voix. Rend les mots calés. */
        fun voices(db: DoubleArray, present: Boolean, loud: Double, peaks: IntArray, attacks: DoubleArray): List<Double> {
            val smooth = SongSignal.gaussian(db, 0.06 / DT)
            val on = if (present) active(db, loud) else BooleanArray(n)
            val shout = if (on.any { it }) SongSignal.quantile(smooth.filterIndexed { i, _ -> on[i] }.toDoubleArray(), 0.93) else Double.MAX_VALUE
            peaks.forEachIndexed { j, x ->
                val lv = smooth.top(x, x + (0.3 / DT).toInt())
                if (lv > shout && lv - smooth[max(0, x - (0.25 / DT).toInt())] > 9) add(attacks[j], MomentKind.SHOUT, 0.4)
            }
            class Word(val text: String, var at: Double, val sure: Double, var placed: Boolean)
            val placed = lines.map { line ->
                var last = -9.0
                line.map { w ->
                    val j = near(attacks, w.from, 0.18)
                    if (j != null && attacks[j] > last + 0.05) { last = attacks[j]; Word(norm(w.text), attacks[j], w.sure, true) } else Word(norm(w.text), w.from, w.sure, false)
                }
            }
            // Refrain : suite de 3 à 5 mots qui revient dans au moins quatre phrases.
            val counts = mutableMapOf<List<String>, Int>()
            for (line in placed) (3..5).flatMap { k -> (0..line.size - k).map { i -> line.subList(i, i + k).map { it.text } } }.toSet().forEach { counts.merge(it, 1, Int::plus) }
            val order = Comparator<List<String>> { a, b -> a.indices.firstNotNullOfOrNull { i -> if (i >= b.size) 1 else a[i].compareTo(b[i]).takeIf { it != 0 } } ?: a.size.compareTo(b.size) }
            val often = counts.entries.sortedWith(compareByDescending<Map.Entry<List<String>, Int>> { it.value }.thenByDescending { it.key.size }.thenBy(order) { it.key }).take(60)
                .filter { (g, c) -> c >= 4 && g.toSet().size >= 2 && g.count { it.length >= 4 } >= 2 }.map { it.key }
            val hooks = often.filter { g -> often.none { h -> h.size > g.size && counts.getValue(h) >= 0.7 * counts.getValue(g) && h.windowed(g.size).any { it == g } } }.take(3)
            for (line in placed) {
                val used = mutableSetOf<Int>()
                for (g in hooks) for (i in 0..line.size - g.size) {
                    val range = i until i + g.size
                    if (line.subList(i, i + g.size).map { it.text } != g || range.any { it in used }) continue
                    used += range
                    val first = line[i]
                    if (!first.placed) near(attacks, first.at, 0.3)?.let { first.at = attacks[it]; first.placed = true }
                    if (first.placed) add(first.at, MomentKind.HOOK, 0.8, "HOOK$g")
                }
                line.forEachIndexed { i, w ->
                    if (!w.placed || w.sure <= 0.35 || i in used) return@forEachIndexed
                    if (w.text in STRONG || w.text in title) add(w.at, MomentKind.WORD, 0.7, "WORD${w.text}")
                    else if (i == line.lastIndex && i > 1) add(w.at, MomentKind.LINE_END, 0.3, "END${w.text}")
                }
            }
            return placed.flatten().filter { it.placed }.map { it.at }
        }

        /** Un seul moment par instant, le plus fort d'abord ; puis chaque frappe de batterie qui n'en touche aucun. */
        fun merged(drums: DoubleArray, loudest: Double, hits: DoubleArray, kicks: DoubleArray, snares: DoubleArray): List<SongMoment> {
            val big = mutableListOf<Spotted>()
            for (e in found.sortedByDescending { it.strength }) {
                val same = big.firstOrNull { abs(it.at - e.at) < 0.14 }
                if (same != null) {
                    if (same.labels.addAll(e.labels)) same.strength = r2(min(1.0, same.strength + 0.12))
                } else if (big.all { abs(it.at - e.at) >= 0.45 }) big += e
            }
            val apart = mutableListOf<Double>()
            for (h in hits) if (apart.isEmpty() || h - apart.last() >= 0.07) apart += h
            val levels = apart.map { drums.top(frame(it), frame(it + 0.09) + 1) }
            val full = SongSignal.quantile(levels.toDoubleArray(), 0.9)
            val drum = apart.zip(levels).filter { it.second >= loudest - 24 }.map { (h, lv) ->
                val named = near(kicks, h, 0.07) != null || near(snares, h, 0.07) != null
                val hard = named && lv > full - 4
                Spotted(r3(h), if (hard) MomentKind.DRUM_HARD else MomentKind.DRUM, if (hard) 0.5 else 0.2, mutableSetOf(), hard = named)
            }.sortedWith(compareByDescending<Spotted> { it.strength }.thenBy { it.at })
            val pins = mutableListOf<Spotted>()
            val settled = mutableSetOf<Spotted>()
            for (e in drum) {
                val m = big.firstOrNull { abs(it.at - e.at) < 0.14 }
                if (m != null) {
                    m.drum = true
                    m.hard = e.hard
                    // Un repère faible se pose sur la frappe dure d'à côté, une fois : reposé à chaque frappe, il glissait
                    // le long d'un roulement et avalait toutes les autres (« Tenebre Rosso Sangue », 5 s sans une frappe).
                    if (m.strength < 0.5 && e.strength >= 0.5 && settled.add(m)) m.at = e.at
                } else if (pins.all { abs(it.at - e.at) >= 0.18 }) pins += e
            }
            return (big + pins).sortedBy { it.at }.map { SongMoment(it.at, it.kind, it.strength, it.drum, it.hard) }
        }
    }
}

/** Passage de 44,1 à 22,05 kHz : filtre passe-bas (sinus cardinal fenêtré) puis un échantillon sur deux. */
internal object Decimator {
    private const val HALF = 32
    private val taps = DoubleArray(2 * HALF + 1) { i ->
        val k = i - HALF
        val x = Math.PI * k / 2.0
        val sinc = if (k == 0) 1.0 else kotlin.math.sin(x) / x
        0.5 * sinc * (0.42 + 0.5 * kotlin.math.cos(Math.PI * k / HALF) + 0.08 * kotlin.math.cos(2 * Math.PI * k / HALF))
    }

    fun half(x: FloatArray, gain: Double = 1.0): FloatArray = FloatArray(x.size / 2) { j ->
        val c = 2 * j
        var acc = 0.0
        for (i in taps.indices) {
            val at = c + i - HALF
            if (at >= 0 && at < x.size) acc += taps[i] * x[at]
        }
        (acc * gain).toFloat()
    }
}
