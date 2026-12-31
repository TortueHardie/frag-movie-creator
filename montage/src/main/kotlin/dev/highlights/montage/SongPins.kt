package dev.highlights.montage

import io.github.oshai.kotlinlogging.KotlinLogging
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.seconds

private val log = KotlinLogging.logger {}

/** Le son qui mène une partie du morceau : c'est sur lui que les kills tombent. */
enum class SongLead { DRUMS, CLAPS, VOICE, MELODY, NONE }

/** Pourquoi un kill est proposé là. */
enum class PinReason { DROP, BEAT_IN, MOMENT, DRUMS, CLAP, VOICE, MELODY, BURST }

/** Un kill proposé à [at] (instant du morceau) ; [strength] (0..1) : les meilleurs kills vont aux plus forts. */
data class SongPin(val at: Duration, val reason: PinReason, val strength: Double)

/** Partie du morceau : le son qui la mène. */
data class SongStretch(val start: Duration, val end: Duration, val lead: SongLead)

/** Passage calme : la batterie s'est tue, ou n'est pas encore entrée. Sans kill quand le montage est assez long ([SongIntents]). */
data class SongCalm(val start: Duration, val end: Duration)

/** Rafale possible : un kill par demi-temps, en plus des [SongPinMap.pins]. [toEnd] : elle monte vers sa fin (sinon elle part de son début). */
data class SongBurst(val pins: List<SongPin>, val toEnd: Boolean)

/**
 * Les kills proposés d'un morceau écouté piste par piste ([SongPins.of]), ses drops, ce qui mène chaque partie, et de quoi
 * faire des vagues : [calms] et [bursts], la première rafale à remplir d'abord.
 */
data class SongPinMap(
    val pins: List<SongPin>,
    val drops: List<Duration>,
    val stretches: List<SongStretch>,
    val calms: List<SongCalm> = emptyList(),
    val bursts: List<SongBurst> = emptyList(),
    /** Chaque frappe de batterie, à son attaque : ce sur quoi l'éditeur cale un kill tapé ([DrumHits]). */
    val hits: List<DrumHit> = emptyList(),
)

/**
 * Où un kill a du sens dans un morceau, et combien il en faut. Règles jugées à l'écoute par l'utilisateur (30/12, réglées
 * sur six morceaux puis gelées et vérifiées sur deux autres) :
 * - chaque partie a son son : la batterie, les claps, la voix ou la mélodie, celui qu'on suit en l'écoutant ;
 * - une drop, c'est la basse qui revient avec la batterie, près de leur plus fort ; il peut y en avoir plusieurs ;
 * - [FAST] secondes après une drop, les kills s'enchaînent ; ailleurs ils s'espacent, en secondes et non en temps (un
 *   morceau rapide n'en demande pas plus) ;
 * - un morceau sans paroles n'a presque rien avant sa première drop ;
 * - jamais de kill proposé là où rien ne s'entend.
 *
 * S'y ajoutent les vagues ([SongCalm], [SongBurst]), tirées de ce que l'utilisateur a refait à la main (31/12).
 */
class SongPins private constructor(private val parts: SongParts, private val heard: SongMoments, private val music: MusicAnalysis) {
    companion object {
        private const val RATE = SongParts.RATE

        /** Durée du passage rapide après une drop. */
        private const val FAST = 15.0

        /** Force d'un repère d'avant les claps : possible, mais le premier à céder sa place quand les kills manquent. */
        const val OPTIONAL = 0.15

        /** Chute de la batterie, en dB face aux seize temps d'avant, qui ouvre un passage calme ; il finit à [BACK] dB de ce niveau. */
        private const val FALL = 6.0
        private const val BACK = 3.0

        /** La batterie porte une partie quand elle est à moins de tant de dB de la piste la plus forte. */
        private const val LEADS = 8.0

        /** Durée d'un passage calme : plus court, une coupure ; plus long, une vraie partie du morceau. */
        private val CALM = 4.0..20.0

        /** Une intro calme plus courte reste sans kill (« DRIP », 6 s) ; une longue a les siens (« Rome Is Burning », « Bleed It Out »). */
        private const val SHORT_INTRO = 10.0

        /** Temps d'une rafale : quatre mesures avant un calme, deux après la première drop. */
        private const val RISE_BEATS = 16
        private const val DROP_BEATS = 8

        /** Écart minimal entre deux kills d'une rafale, en secondes : un morceau rapide garde un kill par temps. */
        private const val BURST_GAP = 0.2

        fun of(parts: SongParts, music: MusicAnalysis, title: Set<String> = SongMoments.titleWords(music.file.fileName.toString().substringBeforeLast('.'))): SongPinMap =
            SongPins(parts, SongMoments.of(parts, music, title), music).place()
    }

    private class Hit(val at: Double, val strength: Double)
    private class Big(var at: Double, val kind: MomentKind, var strength: Double, val moment: SongMoment? = null)
    private class Part(var a: Double, var z: Double, var lead: SongLead, val intensity: Double, var optional: Boolean = false, var hits: List<Hit> = emptyList()) {
        fun copy(a: Double = this.a, z: Double = this.z, lead: SongLead = this.lead) = Part(a, z, lead, intensity, optional, hits)
    }

    private class Beat(val before: Double, val level: Double, val low: Double)

    private val b = DoubleArray(music.beats.size) { music.beats[it].inWholeMicroseconds / 1e6 }
    private val per = 60 / music.bpm
    private val energy = parts.tracks.mapValues { SongSignal.Energy(it.value) }
    private val drums = parts.tracks.getValue(SongPart.DRUMS)
    private val moments = heard.moments
    private val kicks = heard.kicks
    private val lyrics = heard.words.size > 40
    private val big = moments.filter { it.strength >= 0.55 && !it.kind.drum }.map { Big(it.at, it.kind, it.strength, it) }.toMutableList()
    private val kills = mutableListOf<SongPin>()
    private val taken = mutableListOf<Double>()

    private fun sample(t: Double) = (t * RATE).toInt()
    private fun level(p: SongPart, a: Double, z: Double) = energy.getValue(p).db(sample(a), sample(z))

    /** Place d'un instant sur la grille des temps, en temps. */
    private fun phase(t: Double): Double {
        if (t <= b.first()) return 0.0
        if (t >= b.last()) return b.lastIndex.toDouble()
        val i = b.binarySearch(t).let { if (it >= 0) it else -it - 2 }
        return i + (t - b[i]) / (b[i + 1] - b[i])
    }

    private fun off(t: Double) = phase(t).let { abs(it - Math.rint(it)) }

    private fun beat(t: Double, withLow: Boolean = false): Beat {
        val e = energy.getValue(SongPart.DRUMS)
        val before = e.db(sample(t - 0.2), sample(t - 0.08))
        val from = max(0, sample(t - 0.05))
        val to = min(drums.size, sample(t + 0.15))
        if (to - from < 100) return Beat(before, -100.0, 1.0)
        val level = (-3..3).maxOf { k -> e.db(sample(t + k * 0.03), sample(t + k * 0.03 + 0.03)) }
        return Beat(before, level, if (withLow) SongSignal.lowShare(drums, RATE, from, to, 200.0) else 1.0)
    }

    /** Attaques d'une piste entre [a] et [z], jugées face à ce passage et non au plus fort du morceau. */
    private fun onsets(p: SongPart, a: Double, z: Double, low: Double, high: Double): List<Hit> {
        val track = parts.tracks.getValue(p)
        val x = track.copyOfRange(sample(a).coerceIn(0, track.size), sample(z).coerceIn(sample(a).coerceIn(0, track.size), track.size))
        val size = if (high < 4000) 2048 else 1024
        val hop = 220
        val n = (x.size - size) / hop
        if (n < 50) return emptyList()
        // Le flux part de la quatrième trame : même décalage que l'instant rendu plus bas.
        val raw = SongSignal.flux(x, RATE, size, hop, n, 4, 3.0, listOf(SongSignal.Band(low, high))).single().copyOfRange(4, n)
        val flux = SongSignal.gaussian(raw, 1.5)
        val base = SongSignal.median(flux, 201)
        val top = SongSignal.quantile(flux, 0.98) + 1e-9
        val local = SongSignal.maximum(flux, 41)
        return flux.indices.filter { local[it] == flux[it] && flux[it] > base[it] + 0.3 * (top - base[it]) }
            .map { Hit(a + (it * hop + size / 2.0 + 2 * hop) / RATE, min(3.0, flux[it] / top)) }
    }

    private fun entries() = big.filter { it.kind.entry || it.kind == MomentKind.IMPACT || it.kind == MomentKind.SILENCE }

    /** Un kill à [at], sauf si un autre est à moins de [gap]. */
    private fun put(at: Double, reason: PinReason, strength: Double, gap: Double) {
        if (taken.any { abs(it - at) < max(gap, 0.38) - 0.02 }) return
        taken += (at * 1000).roundToInt() / 1000.0
        kills += SongPin((at * 1e6).toLong().microseconds, reason, strength)
    }

    /** 1, 2, 4 ou 8 temps : le plus court qui dure au moins [seconds]. */
    private fun step(seconds: Double): Int = listOf(1, 2, 4, 8).firstOrNull { it * per >= seconds - 0.02 } ?: 8

    private fun place(): SongPinMap {
        val sections = music.sections
        val dropSection = sections.firstOrNull { it.kind == SectionKind.DROP }?.startBeat
        var stretches = leads(sections)
        stretches = claps(stretches)
        for (p in stretches) p.hits = hitsOf(p)
        val bar = barStart(stretches)
        settleOnKicks(stretches)
        series()
        val (drops, returns) = drops(stretches, dropSection)
        fun fast(t: Double) = drops.any { t >= it - 0.05 && t < it + FAST }
        fun speed(p: Part, t: Double) = if (fast(t)) step(0.42) else if (p.intensity < 0.35) step(1.6) else step(0.7)

        for (t in drops) put(t, PinReason.DROP, 1.0, per)
        for (t in returns) put(t, PinReason.BEAT_IN, 0.9, per)
        // Sans paroles, presque rien avant la première drop (« BACK2BACK »).
        val quietEnd = if (drops.isNotEmpty() && !lyrics) drops.first() else 0.0
        for (p in stretches.drop(1)) {
            val at = big.firstOrNull { abs(it.at - p.a) < 0.02 } ?: continue
            if (p.a >= quietEnd) put(at.at, PinReason.MOMENT, 1.0, max(per, 0.42))
        }
        for (e in big) if (e.kind == MomentKind.SILENCE && e.at >= quietEnd) put(e.at, PinReason.MOMENT, e.strength, 0.9 * per)

        val settled = big.mapNotNull { e -> e.moment?.let { it to e.at } }.toMap()
        // Frappes de batterie, les dures et celles du temps d'abord.
        val drumHits = (moments.filter { it.kind.drum }.map { Hit(it.at, if (it.kind == MomentKind.DRUM_HARD) 1.0 else 0.4) } +
            // Un grand moment posé sur sa grosse caisse compte là où il est posé.
            moments.filter { !it.kind.drum && it.drumHit }.map { m -> Hit(settled[m] ?: m.at, if (m.hard) 1.0 else 0.4) }).map { h ->
            val onBeat = off(h.at) < 0.15
            Hit(h.at, h.strength + (if (onBeat) 0.5 else 0.0) + (if (onBeat && (Math.rint(phase(h.at)).toInt() - bar).mod(2) == 0) 0.25 else 0.0))
        }.sortedWith(compareBy({ it.at }, { it.strength }))

        /** Seulement des frappes entendues, environ une par pas. */
        fun onDrums(p: Part, from: Double, to: Double) {
            var t = from
            while (t < to) {
                val pace = per * speed(p, t)
                val next = drumHits.filter { it.at >= t + 0.75 * pace && it.at < min(to, t + 1.4 * pace) }
                    .ifEmpty { listOfNotNull(drumHits.firstOrNull { it.at >= t + 1.4 * pace && it.at < to }) }
                val best = next.maxByOrNull { it.strength - 0.4 * abs(it.at - t - pace) / pace } ?: break
                put(best.at, PinReason.DRUMS, 0.5, 0.75 * pace)
                t = best.at
            }
        }
        for (p in stretches) {
            val a = p.a
            val z = p.z
            val every = speed(p, a + FAST + 1)
            if (p.lead == SongLead.NONE) continue
            if (a < quietEnd) {
                big.filter { it.at >= a - 0.01 && it.at < min(z, quietEnd) - 4 * per && it.kind.entry && it.strength >= 0.7 }
                    .sortedByDescending { it.strength }.forEach { put(it.at, PinReason.MOMENT, it.strength, 4 * per) }
                continue
            }
            if (p.lead == SongLead.CLAPS) {
                val pace = step(0.42)
                b.forEachIndexed { i, t ->
                    if (t < a - 0.1 || t >= z - 0.05 || (i - bar).mod(pace) != 0) return@forEachIndexed
                    p.hits.filter { abs(it.at - t) < 0.11 }.maxByOrNull { it.strength }?.let { put(it.at, PinReason.CLAP, 0.6, 0.8 * per * pace) }
                }
                continue
            }
            big.filter { it.at >= a - 0.01 && it.at < z - 0.05 }.sortedByDescending { it.strength }
                .forEach { put(it.at, PinReason.MOMENT, it.strength, if (fast(it.at)) 0.75 * per else max(1.5 * per, 0.7)) }
            if (p.lead == SongLead.DRUMS) {
                onDrums(p, a - 0.05, z - 0.05)
                continue
            }
            for (u in drops) if (u < z && u + FAST > a) onDrums(p, max(a, u) - 0.05, min(z, u + FAST))
            if (p.lead == SongLead.MELODY) {
                val top = if (p.hits.isEmpty()) 1.0 else SongSignal.quantile(p.hits.map { it.strength }.toDoubleArray(), 0.9)
                p.hits.sortedByDescending { it.strength }.filter { it.strength >= 0.4 * top && off(it.at) < 0.2 }
                    .forEach { put(it.at, PinReason.MELODY, if (p.optional) OPTIONAL else 0.5, max(1.5 * per, 0.7)) }
                continue
            }
            b.forEachIndexed { i, t ->
                if (t < a || t >= z - 0.05 || (i - bar).mod(every) != 0) return@forEachIndexed
                p.hits.filter { abs(it.at - t) < 0.11 }.maxByOrNull { it.strength }?.let { put(it.at, PinReason.VOICE, if (p.optional) OPTIONAL else 0.5, 0.75 * per * every) }
            }
        }
        val breaks = breaks(drops)
        val calms = listOfNotNull(quietIntro(drops)) + breaks
        // La rafale qui monte vers un calme d'abord, celle de la première drop avec ce qui reste.
        val bursts = breaks.map { burst(it.start - RISE_BEATS * per, it.start, toEnd = true) } +
            listOfNotNull(drops.firstOrNull()?.let { burst(it, it + DROP_BEATS * per, toEnd = false) })
        val result = SongPinMap(
            kills.sortedBy { it.at }, drops.map { it.seconds }, stretches.map { SongStretch(it.a.seconds, it.z.seconds, it.lead) },
            calms.map { SongCalm(it.start.seconds, it.endInclusive.seconds) }, bursts.filter { it.pins.isNotEmpty() },
            DrumHits.of(parts, heard),
        )
        log.info { "Repères de ${music.file.fileName} : ${result.pins.size}, drops ${result.drops}, ${result.stretches.joinToString(" ") { "${it.lead.name.lowercase()}@${it.start}" }}" }
        log.info { "Vagues : calmes ${result.calms.joinToString(" ") { "${it.start}..${it.end}" }}, rafales ${result.bursts.joinToString(" ") { "${it.pins.first().at}..${it.pins.last().at} (${it.pins.size})" }}" }
        return result
    }

    /**
     * Les moments où la batterie se tait après une partie pleine, jusqu'à son retour (« DRIP » 0:41 à 0:56, d'où l'utilisateur
     * a retiré tous les kills le 31/12). Jugés face à ce qui précède et non au plus fort du morceau, et seulement si la batterie
     * portait cette partie : celle de « Bleed It Out » est basse partout, et il y garde ses kills quand elle baisse encore. Un calme qui ne revient pas est une fin, pas une pause.
     */
    private fun breaks(drops: List<Double>): List<ClosedFloatingPointRange<Double>> {
        val drum = DoubleArray(b.size) { level(SongPart.DRUMS, b[it], b[it] + per) }
        fun middle(from: Int, to: Int) = SongSignal.quantile(drum.copyOfRange(from, min(to, drum.size)), 0.5)
        val out = mutableListOf<ClosedFloatingPointRange<Double>>()
        var i = 16
        while (i < b.size - 8) {
            val full = middle(i - 16, i)
            val leads = full >= SongPart.entries.filter { it != SongPart.DRUMS }.maxOf { level(it, b[i - 16], b[i]) } - LEADS
            if (!leads || drum[i] > full - FALL || middle(i, i + 8) > full - FALL) {
                i++
                continue
            }
            val back = (i + 4 until b.size - 8).firstOrNull { drum[it] >= full - BACK && middle(it, it + 8) >= full - BACK } ?: break
            val end = drops.firstOrNull { abs(it - b[back]) < 1.5 * per } ?: b[back]
            if (end - b[i] in CALM) out += b[i]..end
            i = max(back, i + 16)
        }
        return out
    }

    /** L'intro courte d'avant la première drop, si la batterie n'y est pas encore. */
    private fun quietIntro(drops: List<Double>): ClosedFloatingPointRange<Double>? {
        val drop = drops.firstOrNull()?.takeIf { it in 2.0..SHORT_INTRO } ?: return null
        return (0.0..drop).takeIf { level(SongPart.DRUMS, 0.0, drop - per) <= level(SongPart.DRUMS, drop, drop + 8 * per) - FALL }
    }

    /**
     * Un repère par demi-temps entre [a] et [z], posé sur l'attaque la plus proche, quelle que soit la piste ; sans attaque, le
     * temps lui-même mais pas le contretemps. Vu sur les deux rafales posées à la main (« Bleed It Out » le 29/12, « DRIP » le
     * 31/12) : un kill par demi-temps pendant sept secondes.
     */
    private fun burst(a: Double, z: Double, toEnd: Boolean): SongBurst {
        val heard = SongPart.entries.flatMap { onsets(it, max(0.0, a - 1), z + 1, if (it == SongPart.BASS) 30.0 else 80.0, 8000.0) }.map { it.at }.sorted()
        val half = per / 2 >= BURST_GAP
        val gap = if (half) per / 2 else per
        val pins = mutableListOf<SongPin>()
        for (i in 0 until b.lastIndex) {
            for (t in listOfNotNull(b[i], ((b[i] + b[i + 1]) / 2).takeIf { half })) {
                if (t < a - 0.05 || t >= z - 0.05) continue
                val near = heard.minByOrNull { abs(it - t) }?.takeIf { abs(it - t) <= 0.06 }
                val at = near ?: t.takeIf { t == b[i] } ?: continue
                val last = pins.lastOrNull()?.let { it.at / 1.seconds } ?: -1.0
                if (at - last < 0.7 * gap || taken.any { abs(it - at) < 0.7 * gap }) continue
                pins += SongPin((at * 1e6).toLong().microseconds, PinReason.BURST, 0.45)
            }
        }
        return SongBurst(pins, toEnd)
    }

    /** Le son qui mène chaque section, dont le début se pose sur l'entrée ou l'impact tout proche. */
    private fun leads(sections: List<MusicSection>): List<Part> {
        val entries = entries()
        fun start(i: Int): Double {
            if (i == 0) return 0.0
            val a = b[min(i, b.lastIndex)]
            return entries.filter { abs(it.at - a) < 5 * per }.minByOrNull { abs(it.at - a) }?.at ?: a
        }
        val starts = sections.map { start(it.startBeat) } + heard.duration
        return sections.mapIndexedNotNull { j, s ->
            val a = starts[j]
            val z = starts[j + 1]
            if (z - a < 1) return@mapIndexedNotNull null
            val lv = SongPart.entries.associateWith { level(it, a, z) }
            val drum = lv.getValue(SongPart.DRUMS)
            val voice = lv.getValue(SongPart.VOCALS)
            val other = lv.getValue(SongPart.OTHER)
            val lead = when {
                lv.values.max() < -45 -> SongLead.NONE
                drum > max(voice, other) - 8 && moments.count { it.kind == MomentKind.DRUM_HARD && it.at >= a && it.at < z } > 0.4 * (z - a) / per / 2 -> SongLead.DRUMS
                // Sans paroles lues, une voix bien au-dessus de la mélodie mène quand même (« MONTAGEM PEGADORA » 0:45).
                parts.lines.isEmpty() && voice > other + 10 -> SongLead.VOICE
                lyrics && heard.words.count { it >= a && it < z } / (z - a) > 0.7 && voice > other - 5 -> SongLead.VOICE
                else -> SongLead.MELODY
            }
            Part(a, z, lead, s.intensity)
        }
    }

    /** Claps (ou claquements de doigts) : un coup sec à chaque temps, sans grave, après un passage sans batterie. */
    private fun claps(parts: List<Part>): List<Part> {
        val grid = b.map { beat(it, withLow = true) }
        val clap = grid.map { it.level > -30 && it.level - it.before >= 12 && it.low < 0.1 }
        val runs = mutableListOf<Pair<Double, Double>>()
        var i = 0
        while (i < b.size) {
            var j = i
            while (j < b.size && (clap[j] || j + 1 < b.size && j > i && clap[j + 1])) j++
            if (j - i >= 8) {
                val kicked = kicks.count { it >= b[i] - 0.1 && it < b[j - 1] + 0.1 }
                val before = (max(0, i - 9) until max(1, i - 1)).map { grid[it].level }.average()
                if (kicked < 0.15 * (j - i) && before < -45) runs += b[i] to b[j - 1] + per / 2
            }
            i = max(j, i + 1)
        }
        var out = parts
        for ((a, z) in runs) {
            out = out.flatMap { p ->
                if (p.z <= a || p.a >= z) listOf(p)
                else listOfNotNull(
                    p.copy(z = a).takeIf { p.a < a - 1 },
                    p.copy(a = if (p.a < a + 1) a else p.a, z = min(p.z, z), lead = SongLead.CLAPS),
                    p.copy(a = z).takeIf { p.z > z + 1 },
                )
            }.sortedBy { it.a }
            // Avant les claps : possible, mais les kills commencent vraiment avec eux (« Bleed It Out »).
            if (lyrics) out.filter { it.z <= a + 0.01 }.forEach { it.optional = true }
        }
        return out
    }

    private fun hitsOf(p: Part): List<Hit> = when (p.lead) {
        SongLead.MELODY -> onsets(SongPart.OTHER, p.a, p.z, 80.0, 2500.0)
        SongLead.VOICE -> onsets(SongPart.OTHER, p.a, p.z, 1500.0, 10000.0).map { Hit(it.at, it.strength * 0.6) } +
            (if (this.parts.lines.isEmpty()) onsets(SongPart.VOCALS, p.a, p.z, 150.0, 6000.0) else heard.words.filter { it >= p.a && it < p.z }.map { Hit(it, 0.6) })
        SongLead.CLAPS -> onsets(SongPart.DRUMS, max(0.0, p.a - 0.5), p.z, 1000.0, 10000.0)
        SongLead.DRUMS -> moments.filter { it.kind == MomentKind.DRUM_HARD && it.at >= p.a && it.at < p.z }.map { Hit(it.at, 1.0) }
        SongLead.NONE -> emptyList()
    }.sortedWith(compareBy({ it.at }, { it.strength }))

    /** Vrai premier temps de mesure : là où tombent les entrées et les notes les plus fortes de la mélodie. */
    private fun barStart(parts: List<Part>): Int {
        val weight = DoubleArray(4)
        for (e in entries()) if (off(e.at) < 0.2) weight[Math.rint(phase(e.at)).toInt().mod(4)] += 2.5 * e.strength
        for (p in parts) if (p.lead == SongLead.MELODY) for (h in p.hits) {
            if (off(h.at) < 0.15) weight[Math.rint(phase(h.at)).toInt().mod(4)] += h.strength / max(4, p.hits.size) * 4
        }
        return weight.indices.maxBy { weight[it] }
    }

    /**
     * La frappe qu'on entend près de [first] parmi [hits] : celle-là, sauf si une autre est nettement plus forte. Un petit
     * coup d'élan précède souvent la grosse caisse (« MONTAGEM PEGADORA » 0:57,23 au lieu de 0:57,39).
     */
    private fun struck(first: Double, hits: List<Double>): Double {
        fun force(t: Double) = level(SongPart.DRUMS, t, t + 0.09)
        return hits.maxByOrNull(::force)?.takeIf { force(it) >= force(first) + 3 } ?: first
    }

    /**
     * Un impact ou une entrée de basse se pose sur la grosse caisse d'à côté : c'est elle qu'on entend frapper. Un impact
     * où la batterie se tait encore l'attend jusqu'à un temps (« Lose Yourself » : le mot chanté 0,5 s avant le premier coup).
     */
    private fun settleOnKicks(parts: List<Part>) {
        for (e in big) {
            if (e.kind != MomentKind.BASS_IN && e.kind != MomentKind.IMPACT) continue
            val waits = e.kind == MomentKind.IMPACT && level(SongPart.DRUMS, e.at - 0.1, e.at + 0.15) < -45
            val near = kicks.filter { abs(it - e.at) <= 0.45 * per || waits && it > e.at && it <= e.at + per }
            val kick = struck(near.minByOrNull { abs(it - e.at) } ?: continue, near)
            for (p in parts) {
                if (abs(p.a - e.at) < 0.02) p.a = kick
                if (abs(p.z - e.at) < 0.02) p.z = kick
            }
            e.at = kick
        }
    }

    /** Une série de gros coups à un temps d'écart : le premier peut avoir encore de la musique juste avant lui. */
    private fun series() {
        val quiet = big.filter { it.kind == MomentKind.SILENCE }.map { it.at }.sorted()
        val hard = moments.filter { it.kind == MomentKind.DRUM_HARD || !it.kind.drum && it.drumHit && it.hard }.map { it.at }
        val extra = quiet.mapNotNull { t ->
            if (quiet.any { abs(t - per - it) < 0.08 } || quiet.none { abs(t + per - it) < 0.08 }) return@mapNotNull null
            val first = beat(t - per)
            if (first.level - first.before < 12 || abs(first.level - beat(t).level) >= 3) return@mapNotNull null
            Big((hard + (t - per)).minBy { abs(it - (t - per)) }, MomentKind.SILENCE, 0.9)
        }
        for (e in big) if (e.kind == MomentKind.SILENCE && quiet.any { abs(abs(e.at - it) - per) < 0.08 }) e.strength = 0.9
        big += extra
    }

    /** Vraies drops (la basse revient, avec la batterie, près de leur plus fort) et retours de la batterie seule. */
    private fun drops(parts: List<Part>, detected: Int?): Pair<List<Double>, List<Double>> {
        val n = b.size
        fun perBeat(p: SongPart) = DoubleArray(n) { level(p, b[it], if (it + 1 < n) b[it + 1] else b[it] + per) }
        val bass = perBeat(SongPart.BASS)
        val drum = perBeat(SongPart.DRUMS)
        fun DoubleArray.part(from: Int, to: Int) = copyOfRange(from.coerceIn(0, n), to.coerceIn(0, n))
        fun DoubleArray.mean(from: Int, to: Int) = part(from, to).average()
        val whole = DoubleArray(n) { i -> 10 * log10(SongPart.entries.sumOf { p -> 10.0.pow(level(p, b[i], if (i + 1 < n) b[i + 1] else b[i] + per) / 10) }) }
        val topBass = SongSignal.quantile(bass, 0.9)
        val topDrum = SongSignal.quantile(drum, 0.9)
        val hits = (kicks + heard.snares).sortedArray()
        val drops = mutableListOf<Double>()
        val returns = mutableListOf<Double>()
        for (i in 4 until n - 8) {
            val post = SongSignal.quantile(bass.part(i, i + 16), 0.75)
            // Coupure de deux temps seulement : une drop si tout sonne nettement plus fort qu'avant elle (« Spitfire » 0:23,7).
            val rises = i >= 10 && SongSignal.quantile(whole.part(i, i + 16), 0.5) >= SongSignal.quantile(whole.part(i - 18, i - 2), 0.5) + 3
            val pre = SongSignal.quantile(bass.part(i - 4, i), 0.6).let { if (rises) min(it, SongSignal.quantile(bass.part(i - 2, i), 0.6)) else it }
            if (bass[i] - pre >= 8 && post - pre >= 12 && post >= topBass - 4 && SongSignal.quantile(drum.part(i, i + 16), 0.75) >= topDrum - 6 &&
                // Une brève coupure pendant le passage rapide ne le relance pas : c'est la même drop qui continue.
                (drops.isEmpty() || b[i] - drops.last() > max(16 * per, FAST))
            ) {
                // La basse peut revenir peu à peu pendant la montée, ou par un trait suivi d'un silence : la drop est là
                // où elle monte le plus, batterie présente.
                val near = (i until min(i + 7, n - 4)).toList()
                val q = near.filter { j -> bass.mean(j, j + 2) >= post - 6 && bass.mean(max(0, j - 2), j) <= post - 12 }.ifEmpty { near }
                    .maxByOrNull { j -> bass.mean(j, j + 2) - bass.mean(max(0, j - 2), j) + 0.1 * (i - j) }
                if (q != null && SongSignal.quantile(drum.part(q, q + 4), 0.5) >= topDrum - 10) drops += b[q]
            }
            val before = SongSignal.quantile(drum.part(i - 3, i), 0.8)
            val after = SongSignal.quantile(drum.part(i, i + 8), 0.6)
            if (after - before >= 18 && after >= topDrum - 8 && drum[i] - before >= 12 && (returns.isEmpty() || b[i] - returns.last() > 6 * per)) returns += b[i]
        }
        fun settle(t: Double): Double {
            val near = big.filter { (it.kind == MomentKind.IMPACT || it.kind == MomentKind.BASS_IN || it.kind == MomentKind.SILENCE || it.kind == MomentKind.DRUMS_IN) && abs(it.at - t) < 1.1 * per }.map { it.at }
            near.minByOrNull { abs(it - t) }?.let { return struck(it, near) }
            val first = hits.firstOrNull { it >= t - 0.35 * per && it < t + 1.2 * per } ?: return t
            return struck(first, hits.filter { it > first && it <= first + 0.45 * per })
        }
        val real = drops.map(::settle).ifEmpty {
            // Aucune : la drop de l'analyse du morceau entier.
            detected?.let { d -> listOf(parts.minByOrNull { abs(it.a - b[min(d, b.lastIndex)]) }?.a?.takeIf { abs(it - b[min(d, b.lastIndex)]) < 5 * per } ?: b[min(d, b.lastIndex)]) }.orEmpty()
        }
        // Posée à la main, une drop en est toujours une, là où l'utilisateur l'a mise.
        val hand = music.dropByHand?.let { it.inWholeMicroseconds / 1e6 }
        if (hand != null) return (real.filter { abs(it - hand) > 2 * per } + hand).sorted() to returns.filter { t -> (real + hand).all { abs(t - it) > 2 * per } }.map(::settle)
        return real to returns.filter { t -> real.all { abs(t - it) > 2 * per } }.map(::settle)
    }
}
