package dev.highlights.montage

import dev.highlights.core.model.EffectDensity
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageOrder
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.model.SpeedRampEffect
import dev.highlights.core.model.TimeRange
import dev.highlights.core.model.TimelineEvent
import dev.highlights.core.model.TimelineSegment
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.session.Session
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class MontagePlannerTest : FunSpec({
    val media = MediaInfo(Path("partie.mp4"), 1, 30.minutes, video = VideoStream(0, "h264", 3440, 1440, 60.0))

    fun session(kills: List<Int>, speech: List<TimeRange> = emptyList(), scores: (Int) -> Double = { 0.5 }): Session {
        val grid = WindowGrid(1.seconds, 1.seconds, media.duration)
        return Session(
            createdAt = Instant.EPOCH,
            media = media,
            profileId = "wardogs",
            timeline = ScoredTimeline(
                grid, List(grid.count, scores), emptyMap(),
                events = kills.map { TimelineEvent(it.seconds, "kill", 1.0, "n") },
                segments = speech.map { TimelineSegment(it, "speech", 1.0, "voice") },
            ),
            highlights = emptyList(),
        )
    }

    /** Musique régulière à [bpm] : intro calme, montée, puis drop (section intense) jusqu'à la fin ; accent sur les premiers temps. */
    fun music(bpm: Double = 120.0, seconds: Int = 120, intro: Int = 32, build: Int = 32): MusicAnalysis {
        val n = (seconds * bpm / 60).toInt()
        val sections = listOf(
            MusicSection(0, intro, -20.0, 0.1),
            MusicSection(intro, intro + build, -14.0, 0.5),
            MusicSection(intro + build, n, -8.0, 1.0),
        )
        return MusicAnalysis(
            Path("musique.mp3"), seconds.seconds, bpm, List(n) { (it * 60.0 / bpm).seconds }, downbeatPhase = 0,
            beatEnergy = DoubleArray(n) { 1.0 }, beatAccent = DoubleArray(n) { if (it % 4 == 0) 1.0 else 0.5 }, sections = sections, dropBeat = intro + build,
        )
    }

    val settings = MontageSettings(killOffset = Duration.ZERO, maxDuration = 60.seconds).earlierDefaults()
    /** Ancien comportement : la durée maximale occupée quoi qu'il arrive. */
    val filling = settings.copy(length = settings.length.copy(fitKills = false))
    fun seconds(d: Duration) = d.inWholeMicroseconds / 1e6
    fun plan(kills: List<Int>, m: MusicAnalysis = music(), s: MontageSettings = settings, speech: List<TimeRange> = emptyList()) =
        MontagePlanner.plan(KillGrouping.groups(listOf(session(kills, speech)), s), m, s)

    val manyKills = listOf(60, 180, 183, 186, 300, 420, 540, 660, 780, 900, 1020, 1140, 1260)

    /** Invariants de tout plan : slots contigus, clips à la taille du slot, kill d'ancrage sur son temps, ralenti qui tient. */
    fun check(p: MontagePlan) {
        val m = p.music
        p.clips.zipWithNext().forEach { (a, b) -> a.slot.endBeat shouldBe b.slot.startBeat }
        (seconds(p.duration) <= seconds(p.settings.maxDuration) + 1e-6) shouldBe true
        p.clips.zip(p.clipOffsets()).forEach { (c, offset) ->
            withClue("clip ${c.slot}") {
                seconds(c.outputLength) shouldBe (seconds(m.beatTime(c.slot.endBeat) - m.beatTime(c.slot.startBeat)) plusOrMinus 1e-6)
                seconds(offset) shouldBe (seconds(m.beatTime(c.slot.startBeat) - p.musicStart) plusOrMinus 1e-6)
                // Le dernier kill tombe sur son temps, ralenti et gel compris.
                seconds(c.toOutput(c.anchor)) shouldBe (seconds(c.anchorOutput(m)) plusOrMinus 1e-6)
                // Source + étirement du ralenti + gels = durée du slot.
                val speedExtra = c.speeds.sumOf { seconds(it.range.length) * (1 / it.factor - 1) }
                seconds(c.sourceLength) + speedExtra + seconds(c.padBefore + c.padAfter) shouldBe (seconds(c.outputLength) plusOrMinus 1e-6)
                (c.beatsPre >= 1 && c.beatsPost >= 1) shouldBe true
                c.kills.isNotEmpty() shouldBe true
                c.speeds.zipWithNext().forEach { (a, b) -> (a.range.end <= b.range.start) shouldBe true }
                c.speeds.forEach { (it.range.start >= c.start && it.range.end <= c.end) shouldBe true }
                c.ramps.forEach { kotlin.math.abs(it.factor - 1) shouldBe (0.0 plusOrMinus p.settings.speedRamp.maxChange + 1e-9) }
                // Un plan fini juste avant la mort du joueur reste ralenti jusqu'à sa coupe : il n'a rien d'autre à montrer.
                c.slow?.takeIf { c.group.alive == null || it.range.end < c.end }?.let { slow ->
                    val tail = seconds(m.beatTime(c.slot.endBeat) - m.beatTime(c.slot.startBeat) - c.anchorOutput(m))
                    (tail >= seconds(slow.range.end - c.anchor) / slow.factor + seconds(p.settings.cuts.minTail) - 1e-6) shouldBe true
                }
            }
        }
    }

    test("les clips remplissent exactement leur slot : coupes et kill d'ancrage sur les temps réels de la musique") {
        val p = plan(manyKills)
        check(p)
        // 11 groupes (un triple kill), tous montés : le triple kill s'étend sur un plan de réserve.
        p.clips shouldHaveSize 11
        // Durée tirée des kills : jamais plus longue que le montage qui remplit la minute, et au moins autant de kills.
        val full = plan(manyKills, s = filling)
        (p.duration <= full.duration) shouldBe true
        (p.clips.sumOf { it.kills.size } >= full.clips.sumOf { it.kills.size }) shouldBe true
    }

    test("montée en puissance : le multi-kill tombe sur la drop, tous ses kills visibles, plans courts dans la partie intense") {
        val p = plan(manyKills)
        val drop = p.clips.single { it.slot.dropBeat != null }
        drop.kills shouldHaveSize 3
        drop.anchorBeat shouldBe p.music.dropBeat
        seconds(p.dropAt!!) shouldBe (seconds(p.clipOffsets()[p.clips.indexOf(drop)] + drop.toOutput(drop.anchor)) plusOrMinus 1e-6)
        // Le slot a été étendu vers l'arrière pour contenir les 6 s de kills.
        (drop.beats > p.clips.filter { it.slot.dropBeat == null }.minOf { it.beats }) shouldBe true
        val high = p.clips.filter { it.slot.dropBeat == null && p.music.sectionAt(it.slot.startBeat).level == Intensity.HIGH }
        val mid = p.clips.filter { p.music.sectionAt(it.slot.startBeat).level == Intensity.MID }
        high.isNotEmpty() shouldBe true
        mid.isNotEmpty() shouldBe true
        withClue(p.clips.joinToString(" ") { "${it.slot.startBeat}-${it.slot.endBeat}:${it.kills.size}:${p.music.sectionAt(it.slot.startBeat).level}" }) {
            (mid.minOf { it.beats } >= high.maxOf { it.beats }) shouldBe true
        }
    }

    test("doublé hors drop : il prend sur le plan voisin les temps qui lui manquent, pas le plan entier") {
        // Trois doublés d'une seconde : le premier va sur la drop, les deux autres dans la partie intense.
        val kills = listOf(60, 180, 181, 300, 301, 420, 421, 540, 660, 780, 900, 1020, 1140, 1260)
        val p = plan(kills)
        check(p)
        val high = p.clips.filter { it.slot.dropBeat == null && p.music.sectionAt(it.slot.startBeat).level == Intensity.HIGH }
        val cadence = high.filter { it.kills.size == 1 }.maxOf { it.beats }
        val doubles = high.filter { it.kills.size == 2 }
        withClue(p.clips.joinToString(" ") { "${it.beats}:${it.kills.size}${if (it.slot.dropBeat != null) "*" else ""}" }) {
            doubles.isNotEmpty() shouldBe true
            // Avant : deux plans de la grille fusionnés (8 temps), là où un doublé d'une seconde en demande 5 ou 6.
            doubles.forEach { (it.beats < 2 * cadence) shouldBe true }
            // Le plan qui a cédé des temps garde au moins la moitié de sa longueur.
            (high.minOf { it.beats } * 2 >= cadence) shouldBe true
        }
    }

    test("musique syncopée : le kill tombe sur le contretemps qui frappe plus fort que ses temps, les coupes sur les temps") {
        // Temps tous égaux (0,5) ; le contretemps d'après chaque temps pair frappe à 0,9, plus fort que ses voisins.
        val base = music()
        val m = base.copy(beatAccent = DoubleArray(base.beats.size) { 0.5 }, halfAccent = DoubleArray(base.beats.size) { if (it % 2 == 0) 0.9 else 0.0 })
        (m.isSyncopated(0) && !m.isSyncopated(1)) shouldBe true
        val p = plan(manyKills, m)
        check(p)
        val offbeat = p.clips.filter { it.anchorHalf }
        withClue(p.clips.joinToString(" ") { "${it.anchorBeat}${if (it.anchorHalf) ",5" else ""}" }) { offbeat.isNotEmpty() shouldBe true }
        offbeat.forEach { c ->
            c.slot.dropBeat shouldBe null
            m.isSyncopated(c.anchorBeat) shouldBe true
        }
        // Le scoreur compte ces kills sur leur frappe : synchro intacte.
        MontageScorer.score(p).sync shouldBe 1.0
        // Désactivé : tous les kills sur les temps.
        val off = settings.copy(cuts = settings.cuts.copy(offbeatKills = false))
        plan(manyKills, m, off).clips.none { it.anchorHalf } shouldBe true
    }

    test("plans longs : l'attente coupée sur un temps, sa première partie prise plus tôt, kills et longueurs intacts") {
        // Peu de clips sur toute la durée : des plans de 8 temps et plus.
        val p = plan(listOf(100, 400, 700), s = filling)
        val cut = JumpCuts.jumpCuts(p)
        check(cut)
        val jumped = cut.clips.filter { it.jumps.isNotEmpty() }
        jumped.isNotEmpty() shouldBe true
        cut.clips.zip(p.clips).forEach { (a, b) ->
            seconds(a.toOutput(a.anchor)) shouldBe (seconds(b.toOutput(b.anchor)) plusOrMinus 1e-6)
            a.kills shouldBe b.kills
        }
        jumped.forEach { c ->
            val jump = c.jumps.single()
            // 4 s de source sautés, la coupe sur un temps, à deux temps au moins du début et du premier kill.
            seconds(jump.range.length) shouldBe (4.0 plusOrMinus 1e-6)
            val at = c.toOutput(jump.range.start)
            val beat = (seconds(at + p.music.beatTime(c.slot.startBeat)) / 0.5)
            beat shouldBe (Math.rint(beat) plusOrMinus 1e-6)
            (at >= 1.seconds && c.toOutput(c.kills.first()) - at >= 1.seconds) shouldBe true
            // Au rendu, la portion sautée n'est pas lue : deux portions, de la longueur de sortie du plan.
            val parts = MontageRenderBuilder.speedParts(c)
            seconds(parts.fold(Duration.ZERO) { acc, part -> acc + part.outputLength }) shouldBe (seconds(c.outputLength) plusOrMinus 1e-6)
        }
        // Désactivé, ou drop : plans d'un seul tenant.
        JumpCuts.jumpCuts(p.copy(settings = p.settings.copy(cuts = p.settings.cuts.copy(jumpCuts = false)))).clips.none { it.jumps.isNotEmpty() } shouldBe true
        cut.clips.filter { it.slot.dropBeat != null }.none { it.jumps.isNotEmpty() } shouldBe true
    }

    test("ouverture vitrine : passages calmes sans kill avant le premier plan, sur les temps qui le précèdent") {
        val s = settings.copy(showcase = settings.showcase.copy(enabled = true))
        val p = plan(manyKills, s = s)
        val opened = JumpCuts.showcase(p)
        val intro = opened.clips.takeWhile { it.showcase }
        intro.isNotEmpty() shouldBe true
        opened.clips.drop(intro.size) shouldBe p.clips
        // Avant le premier plan, sur des temps de la musique, deux temps chacun ; aucun kill montré.
        intro.last().slot.endBeat shouldBe p.startBeat
        intro.forEach { c ->
            c.slot.beats shouldBe 2
            c.kills shouldBe emptyList()
            seconds(c.outputLength) shouldBe (seconds(p.music.beatTime(c.slot.endBeat) - p.music.beatTime(c.slot.startBeat)) plusOrMinus 1e-6)
            seconds(c.sourceLength) shouldBe (seconds(c.outputLength) plusOrMinus 1e-6)
        }
        (opened.duration <= s.maxDuration) shouldBe true
        // Le premier kill arrive plus tard : l'ouverture le dit ; le reste de la note ne voit pas ces plans.
        val before = MontageScorer.score(p)
        val after = MontageScorer.score(opened)
        (after.opening!! <= before.opening!!) shouldBe true
        after.sync shouldBe before.sync
        after.accent shouldBe before.accent
        // Le rendu passe : ni zoom ni texte sur ces plans.
        MontageRenderBuilder.build(
            MontageRenderRequest(opened, dev.highlights.core.model.OutputFormat.SOURCE, dev.highlights.core.model.EditSettings(), dev.highlights.core.ffmpeg.EncoderProfile("libx264", listOf("-c:v", "libx264"), false), kotlin.io.path.Path("o.mp4"), kotlin.io.path.Path("f.txt")),
        ).filterGraph.isNotEmpty() shouldBe true
        // Désactivée : rien ne change.
        plan(manyKills).let { JumpCuts.showcase(it) shouldBe it }
    }

    test("tempo variable : les coupes suivent les temps détectés, pas une période moyenne") {
        // Temps qui ralentissent progressivement (musique jouée live).
        val n = 240
        var t = 0.0
        val beats = List(n) { i -> t.also { t += 0.5 + 0.0005 * i } }.map { it.seconds }
        val m = music().copy(beats = beats, sections = listOf(MusicSection(0, 64, -14.0, 0.5), MusicSection(64, n, -8.0, 1.0)), dropBeat = 64)
        val p = plan(manyKills, m)
        check(p)
        p.clipOffsets().drop(1).zip(p.clips.drop(1)).forEach { (offset, c) ->
            seconds(offset) shouldBe (seconds(beats[c.slot.startBeat] - p.musicStart) plusOrMinus 1e-6)
        }
    }

    test("peu de clips, durée maximale à remplir : tous utilisés, plans plus longs") {
        val p = plan(listOf(100, 400, 700), s = filling)
        check(p)
        p.clips shouldHaveSize 3
        p.clips.forEach { it.beats shouldBeGreaterThanOrEqual 8 }
    }

    test("peu de clips : montage court, sans rien perdre de ce que montrerait le montage plein") {
        val kills = listOf(100, 400, 700, 1000)
        val p = plan(kills)
        val full = plan(kills, s = filling)
        check(p)
        p.clips shouldHaveSize 4
        withClue("${p.duration} contre ${full.duration}") { (p.duration < full.duration) shouldBe true }
        p.clips.sumOf { it.kills.size } shouldBe full.clips.sumOf { it.kills.size }
        // La drop garde son ralenti.
        (p.clips.single { it.slot.dropBeat != null }.slow != null) shouldBe true
        // 4 clips à 2,5 s et le ralenti des deux meilleurs (0,8 s chacun) : 11,6 s, relevés au minimum de 12 s.
        seconds(p.target!!) shouldBe (12.0 plusOrMinus 1e-6)
    }

    test("durée visée : clips, kills en plus, réaction gardée, bornée par le minimum et le maximum") {
        val s = settings.copy(slowMotion = settings.slowMotion.copy(enabled = false))
        fun target(groups: List<KillGroup>, st: MontageSettings = s) = seconds(MontagePlanner.targetDuration(groups, st))
        val many = KillGrouping.groups(listOf(session((1..8).map { it * 100 })), s)
        target(many) shouldBe (20.0 plusOrMinus 1e-6)
        val triple = KillGrouping.groups(listOf(session((1..7).map { it * 100 } + listOf(701, 702))), s)
        target(triple) shouldBe (6 * 2.5 + 2.5 + 2 * 1.0 plusOrMinus 1e-6)
        // Trop peu : le minimum ; beaucoup : la durée maximale.
        target(many.take(2)) shouldBe (12.0 plusOrMinus 1e-6)
        target(KillGrouping.groups(listOf(session((1..40).map { it * 100 })), s)) shouldBe (60.0 plusOrMinus 1e-6)
        target(many, s.copy(length = s.length.copy(fitKills = false))) shouldBe (60.0 plusOrMinus 1e-6)
        // La phrase qui suit un kill compte, quand les réactions sont mises en avant.
        val talk = s.copy(reactions = true)
        val withSpeech = KillGrouping.groups(listOf(session((1..8).map { it * 100 }, listOf(TimeRange(800.5.seconds, 804.seconds)))), talk)
        target(withSpeech, talk) shouldBe (20.0 + 4.0 plusOrMinus 1e-6)
    }

    test("beaucoup de clips : budget respecté, les mieux classés gardés") {
        val kills = (1..80).map { it * 20 } + listOf(1700, 1702)
        val p = plan(kills)
        check(p)
        (p.clips.size < kills.size) shouldBe true
        p.clips.single { it.slot.dropBeat != null }.kills shouldHaveSize 2
    }

    test("ordre chronologique : clips dans l'ordre de la partie") {
        val chrono = settings.copy(order = MontageOrder.CHRONOLOGICAL)
        val p = plan(listOf(900, 100, 500), s = chrono)
        check(p)
        p.clips.map { it.kills.first().inWholeSeconds } shouldBe listOf(100L, 500L, 900L)
    }

    test("ordre chronologique : le meilleur groupe tombe sur la drop sans changer l'ordre") {
        val chrono = settings.copy(order = MontageOrder.CHRONOLOGICAL)
        // Le triple kill (le meilleur) est joué en 3e : deux groupes avant lui, deux après.
        val kills = listOf(100, 200, 300, 302, 304, 400, 500)
        val p = plan(kills, s = chrono)
        check(p)
        p.clips.map { it.group.kills.first().inWholeSeconds } shouldBe listOf(100L, 200L, 300L, 400L, 500L)
        val drop = p.clips.single { it.slot.dropBeat != null }
        drop.group.kills shouldHaveSize 3
        drop.anchorBeat shouldBe p.music.dropBeat
    }

    test("ordre chronologique : sans place pour aligner, aucun groupe n'est sacrifié à la drop") {
        val chrono = settings.copy(order = MontageOrder.CHRONOLOGICAL)
        // Quatre groupes avant le meilleur, quatre après : trop pour la grille de cette musique autour de la drop.
        val kills = listOf(100, 200, 300, 400, 500, 502, 504, 600, 700, 800, 900)
        val p = plan(kills, s = chrono)
        check(p)
        p.clips.map { it.group.kills.first().inWholeSeconds } shouldBe listOf(100L, 200L, 300L, 400L, 500L, 600L, 700L, 800L, 900L)
    }

    test("montée avant la drop : un passage qui s'ouvre sur la drop n'est pris qu'à défaut") {
        // Comme « life kinda sucks » à 187,5 BPM : longue intro calme, puis la drop. Variante qui la veut tôt (25 %).
        val n = 360
        val m = music().copy(
            beats = List(n) { (it * 0.32).seconds }, bpm = 187.5, duration = (n * 0.32).seconds,
            sections = listOf(
                MusicSection(0, 84, -17.0, 0.14, kind = SectionKind.INTRO),
                MusicSection(84, 148, -10.0, 0.81, kind = SectionKind.DROP),
                MusicSection(148, n, -8.0, 0.79),
            ),
            dropBeat = 84,
        )
        fun lead(s: MontageSettings): Double {
            val slots = CutGrid.build(m, s.cuts, 4, 2.0)
            val w = CutGrid.window(slots, m, 30.seconds, 12, 0.25, 25.seconds, dropLead = s.cuts.dropLead)
            return seconds(m.beatTime(m.dropBeat) - m.beatTime(w.first().startBeat))
        }
        // Le réglage garantit la montée, quelle que soit la fenêtre que le reste de la note préférerait.
        val none = settings.copy(cuts = settings.cuts.copy(dropLead = Duration.ZERO))
        withClue("avec : ${lead(settings)} s, sans : ${lead(none)} s") { (lead(settings) >= 5.0 && lead(settings) >= lead(none) - 1e-9) shouldBe true }
        // Une montée exigée plus longue que tout passage possible ne bloque rien : la meilleure fenêtre reste.
        val tooLong = settings.copy(cuts = settings.cuts.copy(dropLead = 60.seconds))
        (lead(tooLong) >= 0.0) shouldBe true
    }

    test("musique depuis le début : le montage commence au premier temps, même loin de la drop") {
        // Longue intro calme (4 minutes à 120 BPM) : sans l'option, le montage part autour de la drop.
        val m = music(seconds = 300, intro = 480, build = 32)
        val kills = (1..8).map { it * 100 }
        plan(kills, m).startBeat shouldNotBe 0
        val fromStart = settings.copy(cuts = settings.cuts.copy(fromStart = true))
        plan(kills, m, fromStart).startBeat shouldBe 0
    }

    test("aucun kill : erreur explicite") {
        shouldThrow<dev.highlights.core.HighlightsException> { MontagePlanner.plan(emptyList(), music(), settings) }
    }

    test("début de vidéo : image gelée plutôt que kill décalé") {
        val p = plan(listOf(1))
        check(p)
        val clip = p.clips.single()
        clip.padBefore.isPositive() shouldBe true
        clip.start shouldBe Duration.ZERO
    }

    test("fin de vidéo : image gelée après le kill") {
        val p = plan(listOf(media.duration.inWholeSeconds.toInt() - 1))
        check(p)
        val clip = p.clips.single()
        clip.padAfter.isPositive() shouldBe true
        clip.end shouldBe media.duration
    }

    test("réactions mises en avant : le clip dure jusqu'à la fin de la phrase") {
        val p = plan(listOf(100, 400, 700), s = settings.copy(reactions = true), speech = listOf(TimeRange(700.5.seconds, 705.seconds)))
        check(p)
        val talk = p.clips.single { it.kills.first() == 700.seconds }
        (seconds(talk.end) >= 705.0) shouldBe true
    }

    test("par défaut la voix ne décide de rien : plans et son comme sans micro") {
        val speech = listOf(TimeRange(700.5.seconds, 705.seconds))
        val groups = KillGrouping.groups(listOf(session(listOf(100, 400, 700), speech)), settings)
        groups.all { it.voiceSegments.isEmpty() && it.protectedSegments.isEmpty() } shouldBe true
        plan(listOf(100, 400, 700), speech = speech).clips.map { it.end } shouldBe plan(listOf(100, 400, 700)).clips.map { it.end }
    }

    /** Écart (s) entre un instant du montage et le temps musical le plus proche. */
    fun offBeat(p: MontagePlan, clip: MontageClip, t: Duration): Double {
        val abs = seconds(p.musicStart + p.clipOffsets()[p.clips.indexOf(clip)] + t)
        return p.music.beats.minOf { kotlin.math.abs(seconds(it) - abs) }
    }

    test("rampe de vitesse : chaque kill d'un multi-kill tombe sur un temps, vitesse dans la limite") {
        val kills = listOf(60, 300, 420, 540, 660, 780, 900) + listOf(180.0, 183.4, 186.0).map { it }
        val session = session(emptyList()).let { s ->
            s.copy(timeline = s.timeline.copy(events = kills.map { TimelineEvent((it.toDouble() * 1000).toLong().let { ms -> Duration.parse("${ms}ms") }, "kill", 1.0, "n") }))
        }
        val p = MontagePlanner.plan(KillGrouping.groups(listOf(session), settings), music(), settings)
        check(p)
        val triple = p.clips.single { it.group.kills.size == 3 }
        triple.kills shouldHaveSize 3
        triple.ramps.isNotEmpty() shouldBe true
        triple.outputKills().forEach { k -> offBeat(p, triple, k) shouldBe (0.0 plusOrMinus 1e-3) }
        // Sans rampe : seul le dernier kill est sur un temps.
        val off = settings.copy(speedRamp = SpeedRampEffect(enabled = false))
        val q = MontagePlanner.plan(KillGrouping.groups(listOf(session), off), music(), off)
        val plain = q.clips.single { it.group.kills.size == 3 }
        plain.ramps shouldHaveSize 0
        offBeat(q, plain, plain.toOutput(plain.anchor)) shouldBe (0.0 plusOrMinus 1e-3)
        (offBeat(q, plain, plain.toOutput(183.4.seconds)) > 0.05) shouldBe true
    }

    test("rampe impossible dans la limite : vitesse inchangée") {
        val session = session(emptyList()).let { s ->
            s.copy(timeline = s.timeline.copy(events = listOf(100.seconds, 100.9.seconds, 500.seconds).map { TimelineEvent(it, "kill", 1.0, "n") }))
        }
        // Ramener le premier kill sur un temps demanderait bien plus de 1 % de vitesse : on le laisse où il est.
        val tight = settings.copy(speedRamp = SpeedRampEffect(maxChange = 0.01))
        val p = MontagePlanner.plan(KillGrouping.groups(listOf(session), tight), music(), tight)
        check(p)
        p.clips.single { it.group.kills.size == 2 }.ramps shouldHaveSize 0
    }

    test("accroche : le meilleur groupe hors drop ouvre le montage") {
        // Scores croissants : les derniers kills sont les mieux notés, donc placés en fin de montage sans accroche.
        val s = session(manyKills, scores = { it / 2000.0 })
        val on = MontagePlanner.plan(KillGrouping.groups(listOf(s), settings), music(), settings)
        check(on)
        on.clips.first().rank shouldBe on.clips.filter { it.slot.dropBeat == null }.maxOf { it.rank }

        val without = settings.copy(hook = false)
        val off = MontagePlanner.plan(KillGrouping.groups(listOf(s), without), music(), without)
        check(off)
        (off.clips.first().rank < on.clips.first().rank) shouldBe true
    }

    test("drop et accroche : deux kills nets plutôt qu'un triplé et un doublé lointains, mieux classés") {
        val all = KillGrouping.groups(listOf(session(manyKills + listOf(1320, 1321))), settings)
        val clear = all.filter { it.kills.size == 1 }.take(2).map { it.kills }
        fun seen(view: (KillGroup) -> Double?) = all.map { g -> KillGrouping.withTraits(g, g.kills, g.kills.map { g.traitsOf(it).copy(view = view(g)) }, settings.killStyle) }
        fun keyShots(p: MontagePlan) = listOf(p.clips.single { it.slot.dropBeat != null }, p.clips.first()).map { it.group.kills }

        val p = MontagePlanner.plan(seen { if (it.kills in clear) 1.0 else 0.6 }, music(), settings)
        check(p)
        keyShots(p).toSet() shouldBe clear.toSet()
        // Rien de mesuré : le triplé sur la drop, le doublé en ouverture, comme avant.
        keyShots(MontagePlanner.plan(seen { null }, music(), settings)).map { it.size } shouldBe listOf(3, 2)
        // Aucun kill assez net : les plus lisibles.
        keyShots(MontagePlanner.plan(seen { if (it.kills in clear) 0.7 else 0.3 }, music(), settings)).toSet() shouldBe clear.toSet()
    }

    test("plan tenu avant la drop : le plus beau kill qui reste, pas une rafale mieux classée") {
        val all = KillGrouping.groups(listOf(session(manyKills)), settings)
        val singles = all.filter { it.kills.size == 1 }
        // Trois tirs à la tête seulement, notés plus bas que les rafales : la drop, l'ouverture, et le plan tenu.
        val heads = singles.sortedBy { it.rank }.take(3).map { it.kills }
        val groups = all.map { g ->
            KillGrouping.withTraits(g, g.kills, g.kills.map { KillTraits(headshot = g.kills in heads, shots = if (g.kills in heads) 2 else 10) }, settings.killStyle)
        }
        val window = listOf(CutSlot(0, 4, 0), CutSlot(4, 8, 0), CutSlot(8, 12, 0), CutSlot(12, 20, 0), CutSlot(20, 24, 1, dropBeat = 20), CutSlot(24, 28, 1), CutSlot(28, 32, 1))
        val placed = KillPlacement.assign(window, groups.filter { it.kills.size == 1 }, music(), settings, 1, 1)
        listOf(placed.first(), placed.single { it.first.startBeat == 12 }, placed.single { it.first.dropBeat != null }).map { it.second.kills }.toSet() shouldBe heads.toSet()
    }

    test("ordre chronologique : la drop va au plus beau kill qui peut y tomber, même devant un doublé") {
        val chrono = settings.copy(order = MontageOrder.CHRONOLOGICAL)
        fun drop(head: Int): List<Long> {
            val groups = KillGrouping.groups(listOf(session(listOf(100, 200, 300, 400, 401, 500))), chrono).map { g ->
                KillGrouping.withTraits(g, g.kills, g.kills.map { KillTraits(headshot = it == head.seconds, shots = if (it == head.seconds) 2 else 10) }, chrono.killStyle)
            }
            val p = MontagePlanner.plan(groups, music(), chrono)
            check(p)
            p.clips.map { it.group.kills.first() } shouldBe p.clips.map { it.group.kills.first() }.sorted()
            return p.clips.single { it.slot.dropBeat != null }.group.kills.map { it.inWholeSeconds }
        }
        drop(300) shouldBe listOf(300L)
    }

    test("le montage finit sur le meilleur groupe restant, sans règle dédiée") {
        // L'importance d'un slot croît avec sa position dans la section : les meilleurs atterrissent déjà à la fin.
        val p = MontagePlanner.plan(KillGrouping.groups(listOf(session(manyKills, scores = { it / 2000.0 })), settings), music(), settings)
        check(p)
        val ordinary = p.clips.drop(1).filter { it.slot.dropBeat == null }
        ordinary.last().rank shouldBe ordinary.maxOf { it.rank }
    }

    test("plancher de qualité : les groupes faibles sont écartés, jamais tous") {
        // Scores croissants : les kills du début de partie sont les plus faibles.
        val weakFirst = session(manyKills, scores = { it / 2000.0 })
        val floor = settings.copy(minScore = 0.3)
        val p = MontagePlanner.plan(KillGrouping.groups(listOf(weakFirst), floor), music(), floor)
        check(p)
        p.clips.forEach { (it.group.score >= 0.3) shouldBe true }
        (p.clips.size < manyKills.size) shouldBe true

        // Plancher inatteignable : le montage n'est pas vide pour autant.
        val impossible = settings.copy(minScore = 1.0)
        val q = MontagePlanner.plan(KillGrouping.groups(listOf(weakFirst), impossible), music(), impossible)
        check(q)
        q.clips.isNotEmpty() shouldBe true
    }

    test("variété : deux clips voisins ne viennent pas du même moment de la partie") {
        val kills = listOf(60, 90, 120, 150, 600, 900, 1200, 1500)
        fun neighbours(gap: Duration): List<Long> {
            val s = settings.copy(varietyGap = gap, mergeGap = 5.seconds)
            val p = MontagePlanner.plan(KillGrouping.groups(listOf(session(kills)), s), music(), s)
            check(p)
            return p.clips.map { it.group.kills.first().inWholeSeconds }
        }
        fun tooClose(order: List<Long>, gap: Long) = order.zipWithNext().count { (a, b) -> kotlin.math.abs(a - b) < gap }

        // Sans la règle, des kills séparés de 30 s finissent côte à côte ; avec, moins, et au plus un voisinage : quand il
        // y a autant de plans que de groupes, le dernier placé prend la seule place libre, à côté de l'accroche.
        val without = tooClose(neighbours(Duration.ZERO), 45)
        val with = tooClose(neighbours(45.seconds), 45)
        (without > 0) shouldBe true
        (with < without && with <= 1) shouldBe true
    }

    test("montée : les plans raccourcissent en approchant de la drop") {
        // Même musique, mais la section avant la drop est reconnue comme une montée.
        val m = music()
        val rising = m.copy(sections = m.sections.mapIndexed { i, s -> if (i == 1) s.copy(kind = SectionKind.BUILD_UP) else s })
        fun lengths(a: MusicAnalysis, s: MontageSettings = settings): List<Int> {
            val period = a.beatPeriod
            val minBeats = maxOf(2, Math.ceil(s.cuts.minLead / period).toInt() + Math.ceil(s.cuts.minTail / period).toInt())
            return CutGrid.build(a, s.cuts, minBeats).filter { it.section == 1 && it.dropBeat == null }.map { it.beats }
        }

        val flat = lengths(m)
        val ramp = lengths(rising)
        flat.toSet() shouldHaveSize 1
        // La montée part de plans plus longs que la normale et redescend jusqu'à elle.
        (ramp.first() > flat.first()) shouldBe true
        (ramp.last() < ramp.first()) shouldBe true
        ramp.last() shouldBe flat.first()
        // Réglage désactivé : la montée retrouve des plans réguliers.
        lengths(rising, settings.copy(cuts = settings.cuts.copy(accelerateBuildUp = false))) shouldBe flat
    }

    test("densité d'effets : le ralenti va aux plans forts, pas à tous") {
        val p = plan(manyKills)
        check(p)
        // Un plan ordinaire (ni drop, ni multi-kill, ni accroche) n'est pas ralenti : son emphase sera le zoom.
        p.clips.forEachIndexed { i, c ->
            withClue("clip $i") {
                if (!ClipBuilder.isStrong(i, c.slot, c.kills.size)) (c.slow == null) shouldBe true
            }
        }
        val strong = p.clips.count { it.slow != null }
        (strong < p.clips.size) shouldBe true

        // Tout activé : le ralenti revient partout où il tient.
        val heavy = plan(manyKills, s = settings.copy(effectDensity = EffectDensity.HEAVY))
        check(heavy)
        (heavy.clips.count { it.slow != null } > strong) shouldBe true

        // Au minimum : seul le plan de la drop le garde.
        val sober = plan(manyKills, s = settings.copy(effectDensity = EffectDensity.SOBER))
        check(sober)
        sober.clips.filter { it.slow != null }.map { it.slot.dropBeat != null } shouldBe listOf(true)
    }

    test("un multi-kill dont le début serait coupé ne vaut pas un ralenti") {
        // Slots courts : le groupe de deux kills n'en montre qu'un, le plan n'a donc rien d'un moment fort.
        val tight = settings.copy(cuts = settings.cuts.copy(maxBeats = 4, minLead = 250.milliseconds))
        val p = plan(listOf(100, 104, 300, 500, 700, 900, 1100), s = tight)
        check(p)
        val trimmed = p.clips.single { it.group.kills.size > 1 }
        trimmed.kills shouldHaveSize 1
        // Ni la drop, ni l'accroche : sans multi-kill visible, pas de ralenti.
        if (trimmed.slot.dropBeat == null && p.clips.indexOf(trimmed) != 0) (trimmed.slow == null) shouldBe true
    }

    test("ralenti : décélération par paliers et plein régime retrouvé sur un temps") {
        val p = plan(listOf(100, 300, 500))
        check(p)
        val clip = p.clips.first { it.slow != null }
        val steps = clip.slowSteps
        // Vitesse décroissante jusqu'au ralenti plein, au lieu d'un seul changement net.
        steps.size shouldBeGreaterThanOrEqual 2
        steps.map { it.factor } shouldBe steps.map { it.factor }.sortedDescending()
        steps.last().factor shouldBe p.settings.slowMotion.factor
        // La relance tombe sur un temps de la musique.
        offBeat(p, clip, clip.toOutput(steps.last().range.end)) shouldBe (0.0 plusOrMinus 1e-3)
    }

    test("ralenti : un seul palier et sans calage redonnent le changement de vitesse net") {
        val blunt = settings.copy(slowMotion = settings.slowMotion.copy(rampSteps = 1, snapToBeat = false))
        val p = MontagePlanner.plan(KillGrouping.groups(listOf(session(listOf(100, 300, 500))), blunt), music(), blunt)
        check(p)
        val clip = p.clips.first { it.slow != null }
        clip.slowSteps shouldHaveSize 1
        // Budget complet consommé après le kill, sans recherche de temps.
        seconds(clip.slow!!.range.end - clip.anchor) shouldBe (seconds(blunt.slowMotion.after) plusOrMinus 1e-6)
    }

    test("suite de plans de même longueur : kill toujours au même endroit du plan") {
        val p = plan((1..20).map { it * 60 })
        check(p)
        p.clips.filter { it.slot.dropBeat == null }.groupBy { it.slot.section to it.beats }.values.forEach { same ->
            same.map { it.beatsPre }.toSet() shouldHaveSize 1
        }
    }

    test("multi-kill trop long pour tout slot : les premiers kills sont coupés, le dernier reste sur son temps") {
        val tight = settings.copy(cuts = settings.cuts.copy(maxBeats = 4, minLead = 250.seconds / 1000))
        val p = plan(listOf(100, 104, 108, 500), s = tight)
        check(p)
        val multi = p.clips.single { it.group.kills.size == 3 }
        (multi.kills.size < 3) shouldBe true
        multi.kills.last() shouldBe 108.seconds
    }

    test("tirs à la tête : repérés par leur événement et comptés dans le rang") {
        val s = session(listOf(100, 400)).let {
            it.copy(timeline = it.timeline.copy(events = it.timeline.events + TimelineEvent(400.1.seconds, "headshot", 1.0, "n")))
        }
        val groups = KillGrouping.groups(listOf(s), settings)
        groups.map { it.traits.single().headshot } shouldBe listOf(false, true)
        groups[1].style shouldBe (settings.killStyle.headshotBonus plusOrMinus 1e-9)
        (groups[1].rank > groups[0].rank) shouldBe true
    }

    test("one taps : balles du compteur de munitions, préférées aux tirs entendus") {
        fun event(at: Double, kind: String) = TimelineEvent(at.seconds, kind, 1.0, "n")
        // 100 : une balle 0,5 s avant l'annonce (Outplayed en retard), puis plus rien ; 200 : rafale qui continue après
        // le kill ; 300 : aucune balle (capacité) ; 400 et 400,4 : deux one taps enchaînés ; 500 : deux balles à 0,3 s.
        val hud = listOf(99.5, 199.9, 200.0, 200.1, 200.2, 399.95, 400.35, 499.6, 499.9).map { event(it, "hud-shot") }
        // Tirs entendus qui diraient l'inverse : ignorés dès que la partie a des balles du compteur.
        val heard = listOf(99.9, 100.0, 200.0).map { event(it, "shot") }
        val s = session(listOf(100, 200, 300, 400, 500)).let {
            it.copy(timeline = it.timeline.copy(events = (it.timeline.events + event(400.4, settings.killEvent) + hud + heard).sortedBy { e -> e.at }))
        }
        val traits = KillGrouping.groups(listOf(s), settings.copy(mergeGap = Duration.ZERO)).flatMap { g -> g.kills.map { g.traitsOf(it) } }
        traits.map { it.shots } shouldBe listOf(1, 4, 0, 1, 1, 2)
        // La balle qui tue, où le montage calera le kill.
        traits.map { it.fatal?.inWholeMilliseconds } shouldBe listOf(99_500L, 200_200L, null, 399_950L, 400_350L, 499_900L)
    }

    test("cadence de la section, coupes calées sur les notes qui ressortent, le kill sur la note") {
        val n = 40
        // Notes entre deux coupes régulières (temps 7, 15, 23) : la coupe recule pour les précéder de deux temps.
        val salience = DoubleArray(n) { if (it in listOf(7, 15, 23)) 0.9 else 0.0 }
        val music = MusicAnalysis(
            Path("piano.wav"), 20.seconds, 120.0, List(n) { (it * 0.5).seconds }, 0, DoubleArray(n) { 0.1 }, DoubleArray(n) { 0.3 },
            listOf(MusicSection(0, n, -20.0, 0.2)), 0, salience = salience,
        )
        val slots = mutableListOf<CutSlot>()
        CutGrid.tileOnNotes(slots, music, 0, 32, length = 4, section = 0, minBeats = 3, lead = 2) shouldBe true
        slots.map { it.startBeat to it.endBeat } shouldBe listOf(0 to 5, 5 to 9, 9 to 13, 13 to 17, 17 to 21, 21 to 25, 25 to 29, 29 to 32)
        // Les plans qui commencent avant une note la portent à leur temps de contexte : c'est leur temps le plus marquant.
        slots.filter { it.startBeat in listOf(5, 13, 21) }.forEach { s ->
            (s.startBeat + 2) shouldBe (s.startBeat until s.endBeat).maxBy { music.strength(it) }
        }
        // Sans notes marquantes, rien n'est posé : le découpage régulier s'applique.
        CutGrid.tileOnNotes(mutableListOf(), music.copy(salience = DoubleArray(n)), 0, 32, 4, 0, 3, 2) shouldBe false
    }

    test("multi-kill étalé : un plan par kill au montage, le groupe entier pour le classement et le clutch") {
        // Trois kills à 100, 102,5 et 103 s : les deux derniers enchaînés restent ensemble, le premier part seul.
        val g = KillGroup(media, listOf(100.seconds, 102.5.seconds, 103.seconds), 0.8, emptyList(), emptyList(),
            outcome = RoundOutcome(clutch = true), style = 0.4)
        val parts = KillGrouping.split(listOf(g), settings)
        parts.map { it.kills } shouldBe listOf(listOf(100.seconds), listOf(102.5.seconds, 103.seconds))
        parts.forEach { it.rank shouldBe (g.rank plusOrMinus 1e-9) }
        parts.map { it.outcome.clutch } shouldBe listOf(false, true)
        // Désactivé, ou kills enchaînés : rien ne change.
        KillGrouping.split(listOf(g), settings.copy(splitGap = Duration.ZERO)) shouldBe listOf(g)
        val tight = g.copy(kills = listOf(100.seconds, 100.8.seconds, 101.5.seconds))
        KillGrouping.split(listOf(tight), settings) shouldBe listOf(tight)
    }

    test("cadence continue : de la section la plus calme à la plus intense, sans paliers") {
        val cuts = settings.cuts
        CutGrid.cadence(0.0, cuts) shouldBe cuts.low
        CutGrid.cadence(0.5, cuts) shouldBe cuts.mid
        CutGrid.cadence(1.0, cuts) shouldBe cuts.high
        val a = CutGrid.cadence(0.6, cuts)
        val b = CutGrid.cadence(0.9, cuts)
        (a < cuts.mid && b < a && b > cuts.high) shouldBe true
    }

    test("une confirmation par kill, dans l'ordre : le second kill d'un doublé rapide garde la sienne") {
        // Partie du 29/12, 59 min 54 : la plus proche du second kill est celle du premier.
        val kills = listOf(3594.565.seconds, 3594.765.seconds, 3595.565.seconds)
        val seen = listOf(3594.748.seconds, 3595.015.seconds, 3595.748.seconds)
        KillGrouping.confirmations(kills, seen) shouldBe kills.zip(seen).toMap()
        // Une seule confirmation pour deux kills : au plus proche ; hors de portée : aucune.
        KillGrouping.confirmations(kills.take(2), seen.take(1)) shouldBe mapOf(kills[1] to seen[0])
        KillGrouping.confirmations(kills.take(1), listOf(3596.seconds)) shouldBe emptyMap()
        KillGrouping.confirmations(kills, emptyList()) shouldBe emptyMap()
        KillGrouping.confirmations(listOf(kills[0], kills[0]), seen.take(2)) shouldBe mapOf(kills[0] to seen[0])
    }

    test("kill confirmé par le killfeed : la balle qui tue est juste avant lui, pas dans la rafale qui continue") {
        fun event(at: Double, kind: String) = TimelineEvent(at.seconds, kind, 1.0, "n")
        // Kill annoncé à 200 (Outplayed), enregistré en réalité à 199,75 : le killfeed le voit à 199,8. La rafale
        // continue jusqu'à 200,25 : sans confirmation, la balle de 200,25 passait pour celle qui tue.
        val hud = listOf(199.55, 199.65, 199.75, 199.85, 199.95, 200.05, 200.15, 200.25).map { event(it, "hud-shot") }
        // Kill à 300 sans aucune balle (capacité) mais confirmé à 300,3 : calé sur la confirmation, moins son retard.
        val confirm = listOf(event(199.8, "feed-kill"), event(300.3, "feed-kill"))
        val s = session(listOf(200, 300)).let {
            it.copy(timeline = it.timeline.copy(events = (it.timeline.events + hud + confirm).sortedBy { e -> e.at }))
        }
        val confirmed = settings.copy(killStyle = settings.killStyle.copy(confirmEvent = "feed-kill"))
        val fatal = KillGrouping.groups(listOf(s), confirmed).flatMap { g -> g.kills.map { g.traitsOf(it).fatal?.inWholeMilliseconds } }
        fatal shouldBe listOf(199_750L, 300_235L)
        // Sans confirmation : la dernière balle jusqu'à 0,3 s après l'annonce, prise dans la rafale.
        KillGrouping.groups(listOf(s), settings).first().traitsOf(200.seconds).fatal?.inWholeMilliseconds shouldBe 200_250L
    }

    test("compteur de munitions qui manque les dernières balles : le kill est à la confirmation, pas à la dernière balle lue") {
        // « DRIP » (31/12) : dernière balle lue 0,77 s avant le killfeed, l'ennemi ne mourait qu'après la fin du plan.
        val events = listOf(TimelineEvent(199.433.seconds, "hud-shot", 1.0, "n"), TimelineEvent(200.2.seconds, "feed-kill", 1.0, "n"))
        val s = session(listOf(200)).let { it.copy(timeline = it.timeline.copy(events = (it.timeline.events + events).sortedBy { e -> e.at })) }
        val confirmed = settings.copy(killStyle = settings.killStyle.copy(confirmEvent = "feed-kill"))
        val traits = KillGrouping.groups(listOf(s), confirmed).first().traitsOf(200.seconds)
        traits.fatal?.inWholeMilliseconds shouldBe 200_135L
        // Tué à l'arme (jamais écarté comme une capacité), mais des balles manquent : pas un one tap.
        traits.shots shouldBe 2
    }

    test("kill confirmé dès les premières images : jamais situé avant le début de la capture") {
        // Clip coupé au moment du kill : confirmation à 0 s, moins son retard, donnait −65 ms et le montage échouait.
        val s = session(listOf(0, 100)).let { it.copy(timeline = it.timeline.copy(events = it.timeline.events + TimelineEvent(0.seconds, "feed-kill", 1.0, "n"))) }
        val confirmed = settings.copy(killStyle = settings.killStyle.copy(confirmEvent = "feed-kill"))
        KillGrouping.groups(listOf(s), confirmed).first().traitsOf(0.seconds).fatal shouldBe Duration.ZERO
    }

    test("one taps : tirs entendus comptés jusqu'au tir qui tue, sans remonter au kill d'avant") {
        fun event(at: Double, kind: String) = TimelineEvent(at.seconds, kind, 1.0, "n")
        val shots = listOf(99.9, 100.45, 199.6, 199.7, 199.8, 199.9, 399.95).map { event(it, "shot") }
        val headshots = listOf(100.0, 100.5, 199.9).map { event(it, "headshot") }
        val s = session(listOf(100, 200, 300, 400)).let {
            it.copy(timeline = it.timeline.copy(events = (it.timeline.events + event(100.5, settings.killEvent) + shots + headshots).sortedBy { e -> e.at }))
        }
        val traits = KillGrouping.groups(listOf(s), settings).flatMap { g -> g.kills.map { g.traitsOf(it) } }
        // Double kill d'une balle chacun, rafale finie à la tête, kill sans tir entendu, one-shot au corps.
        traits.map { it.shots } shouldBe listOf(1, 1, 4, null, 1)
        traits.map { it.oneTap } shouldBe listOf(true, true, false, false, false)
    }

    test("one taps : sans tir entendu dans la partie, le nombre de tirs reste inconnu") {
        val s = session(listOf(100)).let {
            it.copy(timeline = it.timeline.copy(events = it.timeline.events + TimelineEvent(100.seconds, "headshot", 1.0, "n")))
        }
        val traits = KillGrouping.groups(listOf(s), settings).single().traits.single()
        traits.shots shouldBe null
        traits.oneTap shouldBe false
    }

    fun withDeaths(s: Session, deaths: List<Double>) =
        s.copy(timeline = s.timeline.copy(events = (s.timeline.events + deaths.map { TimelineEvent(it.seconds, "death", 1.0, "n") }).sortedBy { it.at }))

    test("rounds : une mort clôt le sien, un long silence aussi") {
        val kills = listOf(100, 110, 200, 205, 400).map { it.seconds }
        val rounds = KillGrouping.rounds(kills, listOf(112.seconds, 600.seconds), 40.seconds)
        rounds.map { r -> r.kills.map { it.inWholeSeconds } to r.died } shouldBe listOf(
            listOf(100L, 110L) to true,
            listOf(200L, 205L) to false,
            listOf(400L) to false,
        )
    }

    test("rounds : un début de round lu à l'image coupe, cinq kills sur trois rounds ne font pas un ace") {
        // Mesuré sur « VALORANT 2026-12-13 22-07-00 » : aucun silence de 40 s entre ces kills, deux débuts de round.
        val s = withDeaths(session(listOf(140, 153, 170, 181, 211)), listOf(130.0, 300.0))
        KillGrouping.groups(listOf(s), settings).last().outcome.ace shouldBe true
        val read = s.copy(timeline = s.timeline.copy(events = (s.timeline.events + listOf(159.2, 189.8).map { TimelineEvent(it.seconds, "round-start", 1.0, "teams") }).sortedBy { it.at }))
        KillGrouping.groups(listOf(read), settings).none { it.outcome.ace } shouldBe true
    }

    test("un kill seul n'est jamais tenu plus de 8 s, même avec peu de kills pour beaucoup de musique") {
        for (count in listOf(3, 6, 12)) {
            val groups = KillGrouping.groups(listOf(session((1..count).map { it * 60 })), settings)
            for (scale in MontagePlanner.SCALES) {
                val p = runCatching { MontagePlanner.plan(groups, music(), settings, PlanVariant(scale, 0.0)) }.getOrNull() ?: continue
                p.clips.filter { it.slot.dropBeat == null && it.kills.size == 1 }.all { it.outputLength <= 8.seconds } shouldBe true
            }
        }
    }

    test("un kill aussitôt suivi de sa propre mort recule") {
        val groups = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 400)), listOf(101.5))), settings)
        groups.map { it.outcome.traded } shouldBe listOf(true, false)
        groups[0].style shouldBe (-settings.killStyle.deathPenalty plusOrMinus 1e-9)
        (groups[0].rank < groups[1].rank) shouldBe true
    }

    test("mort juste après un kill : aucun plan ne la montre, kills sur les temps et longueurs inchangées") {
        for (after in listOf(0.17, 0.2, 0.45, 0.9, 1.6)) {
            val s = withDeaths(session(manyKills), manyKills.map { it + after }.filter { d -> manyKills.none { k -> k > d - after && k <= d } })
            val p = MontagePlanner.plan(KillGrouping.groups(listOf(s), settings), music(), settings)
            check(p)
            p.clips.filter { !it.showcase && it.slot.dropBeat == null }.forEach { c ->
                withClue("mort $after s après, kill ${c.anchor}, plan de ${c.beats} temps, fin ${c.end}") {
                    c.group.diedAt?.let { (c.end < it) shouldBe true }
                    seconds(c.toOutput(c.end)) shouldBe (seconds(c.outputLength) plusOrMinus 1e-3)
                }
            }
        }
    }

    test("mort 0,2 s après le meilleur kill : la drop va à un autre, sauf s'il y est épinglé") {
        val s = withDeaths(session(manyKills), listOf(186.2))
        val groups = KillGrouping.groups(listOf(s), settings)
        val best = groups.maxBy { it.rank }
        best.diedAt shouldBe 186.2.seconds
        fun onDrop(g: List<KillGroup>) = MontagePlanner.plan(g, music(), settings).clips.first { it.slot.dropBeat != null }.group
        (onDrop(groups).kills == best.kills) shouldBe false
        onDrop(groups.map { if (it === best) it.copy(pin = MontagePin.Drop) else it }).kills shouldBe best.kills
    }

    test("mort après une coupe posée à la main : la fin choisie par l'utilisateur l'emporte") {
        KillGrouping.groups(listOf(withDeaths(session(listOf(100)), listOf(100.4))), settings).single().let { g ->
            g.alive shouldBe 350.milliseconds
            g.copy(cut = ClipCut(end = 101.seconds)).alive shouldBe null
        }
    }

    test("à terre : ignoré par défaut, compté comme une mort avec downedAsDeath") {
        val downed = session(listOf(100, 400)).let { s ->
            s.copy(timeline = s.timeline.copy(events = (s.timeline.events + TimelineEvent(101.5.seconds, "downed", 1.0, "n")).sortedBy { it.at }))
        }
        settings.killStyle.downedAsDeath shouldBe false
        KillGrouping.groups(listOf(downed), settings).map { it.outcome.traded } shouldBe listOf(false, false)
        val counted = settings.copy(killStyle = settings.killStyle.copy(downedAsDeath = true))
        counted.killStyle.deathKinds shouldBe setOf("death", "downed")
        KillGrouping.groups(listOf(downed), counted).map { it.outcome.traded } shouldBe listOf(true, false)
        // Sans rounds (deathEvent vide), à terre ne compte pas non plus.
        counted.killStyle.copy(deathEvent = "").deathKinds shouldBe emptySet()
    }

    test("une mort qui tombe bien plus tard ne coûte rien") {
        val group = KillGrouping.groups(listOf(withDeaths(session(listOf(100)), listOf(110.0))), settings).single()
        group.outcome shouldBe RoundOutcome.NONE
    }

    test("ace : le groupe qui finit un round de cinq kills monte devant les autres") {
        // Cinq kills espacés de 10 s : cinq groupes, un seul round (pas de mort, pas de silence de 40 s).
        val groups = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 110, 120, 130, 140, 400)), listOf(145.0))), settings)
        groups.map { it.outcome.ace } shouldBe listOf(false, false, false, false, true, false)
        groups.maxBy { it.rank } shouldBe groups[4]
        // Le joueur meurt au milieu : deux rounds, pas d'ace.
        val split = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 110, 120, 130, 140)), listOf(125.0))), settings)
        split.none { it.outcome.ace } shouldBe true
    }

    test("clutch : un round survécu fini sur un multi-kill monte, pas s'il meurt ensuite") {
        val survived = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 130, 132)), listOf(300.0))), settings)
        survived.map { it.outcome.clutch } shouldBe listOf(false, true)
        survived[1].style shouldBe (settings.killStyle.clutchBonus plusOrMinus 1e-9)
        val died = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 130, 132)), listOf(133.0))), settings)
        died.map { it.outcome } shouldBe listOf(RoundOutcome.NONE, RoundOutcome(traded = true))
    }

    test("clutch annoncé par le jeu : il revient au groupe qui finit le round, la déduction ne compte plus") {
        val announced = settings.copy(killStyle = settings.killStyle.copy(clutchEvent = "clutch"))
        fun withClutches(s: Session, at: List<Double>) =
            s.copy(timeline = s.timeline.copy(events = (s.timeline.events + at.map { TimelineEvent(it.seconds, "clutch", 1.0, "n") }).sortedBy { it.at }))
        val base = withDeaths(session(listOf(100, 130, 132, 200)), listOf(300.0))
        // Déduit : 130-132 serait un clutch (round survécu fini sur un doublé). Annoncé : seul ce que le jeu dit compte.
        KillGrouping.groups(listOf(base), settings).map { it.outcome.clutch } shouldBe listOf(false, true, false)
        KillGrouping.groups(listOf(base), announced).map { it.outcome.clutch } shouldBe listOf(false, false, false)
        // 20 ms après le kill qui conclut, ou au désamorçage du spike 10 s plus tard : même groupe.
        KillGrouping.groups(listOf(withClutches(base, listOf(200.02))), announced).map { it.outcome.clutch } shouldBe listOf(false, false, true)
        KillGrouping.groups(listOf(withClutches(base, listOf(210.0))), announced).map { it.outcome.clutch } shouldBe listOf(false, false, true)
        // Un kill entre le groupe et l'annonce : c'est le groupe suivant qui a conclu.
        KillGrouping.groups(listOf(withClutches(base, listOf(201.0))), announced).map { it.outcome.clutch } shouldBe listOf(false, false, true)
        // Une mort entre les deux, ou trop tard (au-delà de l'écart entre rounds) : pas ce groupe.
        KillGrouping.announcedClutch(listOf(100.seconds), listOf(120.seconds), listOf(100.seconds), listOf(110.seconds), 40.seconds) shouldBe false
        KillGrouping.announcedClutch(listOf(100.seconds), listOf(150.seconds), listOf(100.seconds), emptyList(), 40.seconds) shouldBe false
        // Sans mort détectée (pas de killfeed), le clutch annoncé compte quand même, et monte le groupe.
        val noDeaths = withClutches(session(listOf(100, 101)), listOf(101.02))
        KillGrouping.groups(listOf(noDeaths), announced).single().let {
            it.outcome.clutch shouldBe true
            // Bonus du clutch, plus celui des kills enchaînés (à 1 s d'écart).
            it.style shouldBe (announced.killStyle.clutchBonus + announced.killStyle.quickBonus plusOrMinus 1e-9)
        }
    }

    test("une mort sépare deux kills rapprochés en deux groupes") {
        val groups = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 103)), listOf(101.0))), settings)
        groups.map { g -> g.kills.map { it.inWholeSeconds } } shouldBe listOf(listOf(100L), listOf(103L))
    }

    test("clutch réel : seul après les quatre alliés tombés, le joueur finit le round ; la déduction ne compte plus") {
        val announced = settings.copy(killStyle = settings.killStyle.copy(clutchEvent = "clutch"))
        fun withTeams(s: Session, allies: List<Double>, enemies: List<Double>) = s.copy(
            timeline = s.timeline.copy(
                events = (s.timeline.events + allies.map { TimelineEvent(it.seconds, "ally-death", 1.0, "teams") } +
                    enemies.map { TimelineEvent(it.seconds, "enemy-death", 1.0, "teams") }).sortedBy { it.at },
            ),
        )
        // Kills du joueur : 100 (seul), puis 130-132 (doublé qui finit le round), 200 (round suivant).
        val base = withDeaths(session(listOf(100, 130, 132, 200)), listOf(300.0))
        // Deux adversaires tombent (100, 105), puis les quatre alliés (110-125) : seul contre trois. Les trois derniers
        // tombent à 129, 130 et 132 : le doublé conclut le round, c'est lui le clutch.
        val clutch = withTeams(base, listOf(110.0, 115.0, 120.0, 125.0), listOf(100.0, 105.0, 129.0, 130.0, 132.0))
        KillGrouping.groups(listOf(clutch), announced).map { it.outcome.clutch } shouldBe listOf(false, true, false)
        // Un allié encore en vie (trois lignes alliées seulement) : round gagné, mais pas un clutch.
        val notAlone = withTeams(base, listOf(110.0, 115.0, 120.0), listOf(100.0, 105.0, 129.0, 130.0, 132.0))
        KillGrouping.groups(listOf(notAlone), announced).map { it.outcome.clutch } shouldBe listOf(false, false, false)
    }

    test("bandeau « CLUTCH » : il revient au groupe du joueur qui finit le round, pas au clutch d'un coéquipier") {
        val announced = settings.copy(killStyle = settings.killStyle.copy(clutchEvent = "clutch"))
        fun withBanner(s: Session, at: Double) =
            s.copy(timeline = s.timeline.copy(events = (s.timeline.events + TimelineEvent(at.seconds, "clutch-banner", 1.0, "teams")).sortedBy { it.at }))
        // Spike désamorcé 12 s après le dernier kill du joueur : clutch.
        val spike = withBanner(withDeaths(session(listOf(100, 130, 132)), listOf(300.0)), 144.0)
        KillGrouping.groups(listOf(spike), announced).map { it.outcome.clutch } shouldBe listOf(false, true)
        // Le joueur meurt à 135 s, un coéquipier clutche à 150 s : pas le clutch du joueur.
        val mate = withBanner(withDeaths(session(listOf(100, 130, 132)), listOf(135.0)), 150.0)
        KillGrouping.groups(listOf(mate), announced).map { it.outcome.clutch } shouldBe listOf(false, false)
    }

    test("mort pendant l'ultime de Phoenix : le kill d'avant n'est pas « aussitôt payé »") {
        val revived = withDeaths(session(listOf(100)), listOf(101.0)).let { s ->
            s.copy(timeline = s.timeline.copy(events = (s.timeline.events + TimelineEvent(101.1.seconds, "ally-run-it-back", 1.0, "teams")).sortedBy { it.at }))
        }
        KillGrouping.groups(listOf(withDeaths(session(listOf(100)), listOf(101.0))), settings).single().outcome.traded shouldBe true
        KillGrouping.groups(listOf(revived), settings).single().outcome.traded shouldBe false
    }

    test("sans événement de mort : ni round, ni ace, ni clutch") {
        val off = settings.copy(killStyle = settings.killStyle.copy(deathEvent = ""))
        val groups = KillGrouping.groups(listOf(withDeaths(session(listOf(100, 110, 120, 130, 140)), listOf(141.0))), off)
        groups.all { it.outcome == RoundOutcome.NONE } shouldBe true
    }

    test("le bilan du round survit au recalage des kills") {
        val group = KillGrouping.groups(listOf(withDeaths(session(listOf(100)), listOf(101.0))), settings).single()
        val inspected = KillGrouping.withTraits(group, listOf(99.8.seconds), listOf(KillTraits(headshot = true)), settings.killStyle)
        inspected.outcome.traded shouldBe true
        inspected.style shouldBe (settings.killStyle.headshotBonus - settings.killStyle.deathPenalty plusOrMinus 1e-9)
    }

    test("kills enchaînés : bonus par kill qui suit le précédent de près") {
        val group = KillGrouping.groups(listOf(session(listOf(100))), settings).single()
        val quick = KillGrouping.withTraits(group, listOf(100.seconds, 100.6.seconds, 103.seconds), List(3) { KillTraits() }, settings.killStyle)
        quick.style shouldBe (settings.killStyle.quickBonus plusOrMinus 1e-9)
    }

    test("un one-tap en flick passe devant un double kill ordinaire et décroche la drop") {
        val m = music()
        val double = KillGrouping.groups(listOf(session(listOf(100, 102))), settings).single()
        val others = KillGrouping.groups(listOf(session(listOf(500, 800))), settings)
        val single = others.first()
        val flick = KillGrouping.withTraits(single, single.kills, listOf(KillTraits(headshot = true, flick = 1.0)), settings.killStyle)
        (flick.rank > double.rank) shouldBe true
        val p = MontagePlanner.plan(listOf(double, flick, others.last()), m, settings)
        check(p)
        p.clips.single { it.slot.dropBeat != null }.group shouldBe flick
    }

    test("flick : le plan a droit au ralenti même hors drop, accroche et multi-kill") {
        // Sans bonus, le flick ne change pas la place des groupes : seul le ralenti diffère.
        val s = settings.copy(killStyle = settings.killStyle.copy(flickBonus = 0.0))
        val groups = KillGrouping.groups(listOf(session(listOf(100, 400, 700))), s)
        val before = MontagePlanner.plan(groups, music(), s)
        val ordinary = before.clips.withIndex().first { (i, c) -> i > 0 && c.slot.dropBeat == null && c.kills.size == 1 }
        ordinary.value.slow shouldBe null
        val flicky = groups.map { g ->
            if (g == ordinary.value.group) KillGrouping.withTraits(g, g.kills, listOf(KillTraits(flick = 0.8)), s.killStyle) else g
        }
        val after = MontagePlanner.plan(flicky, music(), s)
        check(after)
        val clip = after.clips[ordinary.index]
        clip.flick shouldBe true
        (clip.slow != null) shouldBe true
    }

    test("frappes : un kill d'un multi-kill vise le contretemps marqué plutôt que le temps faible") {
        val n = 240
        val m = music().copy(halfAccent = DoubleArray(n) { 0.9 })
        // Kills à 1,3 s d'écart : le contretemps (2,5 temps avant la drop) ne demande que 4 % de vitesse, le temps le
        // plus proche (3 temps avant, un temps faible) 13 %.
        val s = settings.copy(slowMotion = settings.slowMotion.copy(enabled = false))
        val session = session(emptyList()).let {
            it.copy(timeline = it.timeline.copy(events = listOf(100.seconds, 101.3.seconds).map { t -> TimelineEvent(t, "kill", 1.0, "n") }))
        }
        fun beatPosition(p: MontagePlan): Double {
            val clip = p.clips.single()
            val at = seconds(p.musicStart + p.clipOffsets().single() + clip.toOutput(100.seconds))
            return at / 0.5
        }
        val onHits = MontagePlanner.plan(KillGrouping.groups(listOf(session), s), m, s)
        check(onHits)
        (beatPosition(onHits) % 1.0) shouldBe (0.5 plusOrMinus 1e-3)
        val beatsOnly = s.copy(speedRamp = SpeedRampEffect(onHits = false))
        val plain = MontagePlanner.plan(KillGrouping.groups(listOf(session), beatsOnly), m, beatsOnly)
        val position = beatPosition(plain)
        (position - Math.round(position)) shouldBe (0.0 plusOrMinus 1e-3)
    }

    test("variantes : le plan retenu est au moins aussi bien noté que le plan de base, sans perdre de clips") {
        val m = music()
        val groups = KillGrouping.groups(listOf(session(manyKills)), settings)
        val base = MontagePlanner.plan(groups, m, settings)
        val best = MontagePlanner.best(groups, m, settings)
        check(best)
        (MontageScorer.score(best).total >= MontageScorer.score(base).total) shouldBe true
        (best.clips.size >= kotlin.math.ceil(base.clips.size * 0.85)) shouldBe true
        val off = MontagePlanner.best(groups, m, settings.copy(variants = false))
        off.variant shouldBe PlanVariant.BASE
        off.clips shouldBe base.clips
    }

    test("220 kills qui se raccordent : le plan se trouve en secondes, pas en minutes, et dit où il en est") {
        val s = settings.copy(maxDuration = 420.seconds, matchCut = dev.highlights.core.model.MatchCut(enabled = true))
        val m = music(seconds = 500)
        val pose = Pose(DoubleArray(ScopeCuts.SIZE * ScopeCuts.SIZE) { ((it * 37) % 101).toDouble() }, BooleanArray(ScopeCuts.SIZE * ScopeCuts.SIZE) { true })
        val groups = KillGrouping.groups(listOf(session(List(220) { 20 + it * 8 })), s)
            // Un sur cinq avec une pose : des raccords à gagner, et des dizaines de milliers d'échanges possibles.
            .mapIndexed { i, g -> if (i % 5 != 0) g else g.copy(aim = Aim(dev.highlights.core.model.TimeRange(g.kills.first() - 1.seconds, g.kills.first()), dev.highlights.core.model.TimeRange(g.kills.last(), g.kills.last() + 1.seconds), pose, pose)) }
        val seen = mutableListOf<Double>()
        val began = System.nanoTime()
        val best = MontagePlanner.best(groups, m, s) { seen += it }
        check(best)
        // Avant : 7 minutes (30/12). Marge large, un serveur de compilation chargé reste loin de la limite.
        ((System.nanoTime() - began) / 1e9 < 30) shouldBe true
        seen shouldBe seen.sorted()
        seen.last() shouldBe (1.0 plusOrMinus 1e-9)
        seen.size shouldBe 13
    }

    test("recherche annulée : elle s'arrête au plan en cours, au lieu de finir en fond") {
        val groups = KillGrouping.groups(listOf(session(manyKills)), settings)
        var calls = 0
        io.kotest.assertions.throwables.shouldThrow<java.util.concurrent.CancellationException> {
            MontageVariants.distinct(groups, music(), settings, 3) { if (++calls == 3) throw java.util.concurrent.CancellationException("annulé") }
        }
        calls shouldBe 3
    }

    test("variante imposée : échelle de grille et place de la drop") {
        val m = music()
        val groups = KillGrouping.groups(listOf(session(manyKills)), settings)
        val coarse = MontagePlanner.plan(groups, m, settings, PlanVariant(scale = 4.0))
        check(coarse)
        coarse.variant.scale shouldBe 4.0
        // Grille ×4 : des plans plus longs qu'avec la grille ×1.
        val fine = MontagePlanner.plan(groups, m, settings, PlanVariant(scale = 1.0))
        (coarse.clips.map { it.beats }.average() > fine.clips.map { it.beats }.average()) shouldBe true
        // La drop avancée dans le montage : elle tombe plus tôt, en part de sa durée.
        val early = MontagePlanner.plan(groups, m, settings, PlanVariant(dropShift = -0.3))
        val late = MontagePlanner.plan(groups, m, settings, PlanVariant(dropShift = 0.3))
        (early.dropAt!! / early.duration < late.dropAt!! / late.duration) shouldBe true
    }

    test("groupes plaçables : tout groupe mis à l'écran en fait partie, quels que soient l'ordre, le rythme et la variante") {
        // 160 kills seuls et une vingtaine de multi-kills, de notes variées : bien plus que de plans dans 30 s.
        val kills = (0 until 160).map { 20 + it * 10 } + (0 until 20).flatMap { listOf(1700 + it * 6, 1701 + it * 6) }
        val scores = { w: Int -> 0.2 + (w * 37 % 100) / 125.0 }
        val music = music(bpm = 155.0, seconds = 180)
        val base = settings.copy(maxDuration = 30.seconds)
        for (s in listOf(base, base.forFast(), base.copy(order = MontageOrder.CHRONOLOGICAL), base.copy(length = base.length.copy(fitKills = false)))) {
            val groups = KillGrouping.groups(listOf(session(kills, scores = scores)), s)
            val placeable = MontagePlanner.placeable(groups, listOf(music), s).toSet()
            (placeable.size < groups.size) shouldBe true
            var planned = 0
            for (variant in listOf(PlanVariant.BASE, PlanVariant(2.0, 0.0), PlanVariant(dropShift = 0.3))) {
                val shown = runCatching { MontagePlanner.plan(groups, music, s, variant) }.getOrNull() ?: continue
                planned++
                withClue("${s.order} ${s.cuts.singleBeat} $variant") { shown.clips.all { it.group in placeable } shouldBe true }
            }
            planned shouldBeGreaterThanOrEqual 2
        }
    }

    // ------------------------------------------------------------ corrections de l'utilisateur (MontageConstraints)

    fun edited(kills: List<Int>, constraints: MontageConstraints, s: MontageSettings = settings, m: MusicAnalysis = music()) =
        MontagePlanner.plan(MontageEdits.apply(KillGrouping.groups(listOf(session(kills)), s), constraints, s.killStyle), m, s)
    fun ref(second: Int) = KillRef("partie.mp4", second.seconds)
    fun MontagePlan.shows(second: Int) = clips.any { c -> c.kills.any { (it - second.seconds).absoluteValue < 1.seconds } }

    test("désignation d'un kill : « capture@instant » lu et écrit, à une seconde près, sans tenir compte de la casse") {
        KillRef.parse("partie.mp4@3:12.4") shouldBe KillRef("partie.mp4", 192.4.seconds)
        KillRef.parse("D:/x@y/partie.mp4@192.4") shouldBe KillRef("D:/x@y/partie.mp4", 192.4.seconds)
        KillRef("partie.mp4", 192.44.seconds).toString() shouldBe "partie.mp4@3:12.440"
        KillRef.parse("partie.mp4@3:12.440") shouldBe KillRef("partie.mp4", 192.44.seconds)
        KillRef("PARTIE.MP4", 192.seconds).matches(media, 192.8.seconds) shouldBe true
        KillRef("partie.mp4", 192.seconds).matches(media, 193.5.seconds) shouldBe false
        shouldThrow<dev.highlights.core.InputException> { KillRef.parse("partie.mp4") }
        MontagePin.parse("drop") shouldBe MontagePin.Drop
        MontagePin.parse("0:40") shouldBe MontagePin.At(40.seconds)
    }

    test("une désignation vise un seul kill : deux kills recalés à 0,1 s ne sont jamais écartés ensemble") {
        // QA finale : un doublé à 0,4 s, recalé à 0,1 s d'écart ; en rythme rapide, deux plans presque identiques.
        val a = 1504.45.seconds
        val b = 1504.55.seconds
        val together = listOf(KillGroup(media, listOf(a, b), 1.0, emptyList(), emptyList()))
        val apart = listOf(KillGroup(media, listOf(a), 1.0, emptyList(), emptyList()), KillGroup(media, listOf(b), 1.0, emptyList(), emptyList()))
        for (groups in listOf(together, apart)) {
            withClue(groups.size) {
                // Désignation exacte (celle de la frise et de --plan) : ce kill-là seulement.
                MontageEdits.apply(groups, MontageConstraints(excluded = setOf(KillRef.of(media, b))), settings.killStyle).flatMap { it.kills } shouldBe listOf(a)
                MontageEdits.apply(groups, MontageConstraints(excluded = setOf(KillRef.of(media, a))), settings.killStyle).flatMap { it.kills } shouldBe listOf(b)
                // Désignation tapée à la main, approximative : le plus proche seulement.
                MontageEdits.apply(groups, MontageConstraints(excluded = setOf(KillRef("partie.mp4", 1504.6.seconds))), settings.killStyle).flatMap { it.kills } shouldBe listOf(a)
                // Relue depuis son texte (pont, action de la frise), elle vise toujours le même kill.
                MontageEdits.apply(groups, MontageConstraints(excluded = setOf(KillRef.parse(KillRef.of(media, a).toString()))), settings.killStyle).flatMap { it.kills } shouldBe listOf(b)
            }
        }
    }

    test("kill exclu : retiré de son multi-kill, absent du montage, les autres kills toujours placés") {
        val auto = plan(manyKills)
        auto.shows(183) shouldBe true
        val p = edited(manyKills, MontageConstraints(excluded = setOf(ref(183), ref(540))))
        check(p)
        p.shows(183) shouldBe false
        p.shows(540) shouldBe false
        // Le triple kill devient un doublé, toujours monté.
        p.clips.single { c -> c.group.kills.any { it == 180.seconds } }.group.kills shouldBe listOf(180.seconds, 186.seconds)
        p.shows(60) shouldBe true
    }

    test("groupe forcé : monté alors que le plan l'écartait faute de place, la drop garde le meilleur") {
        val short = settings.copy(maxDuration = 12.seconds)
        val auto = plan(manyKills, s = short)
        val dropped = manyKills.filter { k -> k !in 180..186 && !auto.shows(k) }
        dropped.isNotEmpty() shouldBe true
        val forced = dropped.first()
        val p = edited(manyKills, MontageConstraints(forced = setOf(ref(forced))), short)
        check(p)
        withClue("forcé $forced, écartés $dropped, auto ${auto.clips.map { it.group.kills }}, édité ${p.clips.map { it.group.kills to it.kills }}") { p.shows(forced) shouldBe true }
        p.clips.single { it.slot.dropBeat != null }.group.kills shouldHaveSize 3
    }

    test("épinglé sur la drop : un kill seul y tombe à la place du triple kill, qui reste monté") {
        for (order in MontageOrder.entries) {
            withClue(order) {
                val s = settings.copy(order = order)
                val p = edited(manyKills, MontageConstraints(pins = mapOf(ref(900) to MontagePin.Drop)), s)
                check(p)
                val drop = p.clips.single { it.slot.dropBeat != null }
                drop.group.kills shouldBe listOf(900.seconds)
                drop.anchorBeat shouldBe p.music.dropBeat
                p.shows(183) shouldBe true
            }
        }
    }

    test("épinglé sur un temps : le kill tombe sur le temps le plus proche de l'instant du morceau") {
        val m = music()
        // 120 BPM : le temps 70 tombe à 35 s, dans la montée, avant la drop (temps 64 = 32 s : après).
        val p = edited(manyKills, MontageConstraints(pins = mapOf(ref(420) to MontagePin.At(35.1.seconds))), m = m)
        check(p)
        val clip = p.clips.single { c -> c.group.kills == listOf(420.seconds) }
        clip.anchorBeat shouldBe 70
        clip.anchorHalf shouldBe false
    }

    test("contrainte impossible : une erreur qui nomme le kill, jamais un montage qui l'ignore") {
        // Kill inconnu.
        shouldThrow<dev.highlights.core.InputException> { edited(manyKills, MontageConstraints(excluded = setOf(ref(5)))) }
            .text.key shouldBe "error.montage.edit.notFound"
        // Le même kill exclu et épinglé.
        shouldThrow<dev.highlights.core.InputException> {
            edited(manyKills, MontageConstraints(excluded = setOf(ref(60)), pins = mapOf(ref(60) to MontagePin.Drop)))
        }.text.key shouldBe "error.montage.edit.conflict"
        // Tous forcés dans 4 s : ils ne tiennent pas.
        val e = shouldThrow<dev.highlights.core.HighlightsException> {
            edited(manyKills, MontageConstraints(forced = manyKills.map(::ref).toSet()), settings.copy(maxDuration = 4.seconds))
        }
        e.text.key shouldBe "error.montage.edit.notPlaced"
        // Une musique sans drop dans le passage retenu : pas de drop où épingler.
        val calm = music().let { it.copy(sections = listOf(MusicSection(0, it.beats.size, -20.0, 0.1)), dropBeat = it.beats.size + 10) }
        shouldThrow<dev.highlights.core.HighlightsException> {
            edited(manyKills, MontageConstraints(pins = mapOf(ref(900) to MontagePin.Drop)), m = calm)
        }.text.key shouldBe "error.montage.edit.noDrop"
    }

    test("corrections à poser une par une : une seule drop, une contrainte par kill") {
        val c = MontageConstraints.NONE.pin(ref(60), MontagePin.Drop).pin(ref(300), MontagePin.Drop).exclude(ref(420)).force(ref(420))
        c.pins shouldBe mapOf(ref(300) to MontagePin.Drop)
        c.excluded shouldBe emptySet()
        c.forced shouldBe setOf(ref(420))
        c.clear(ref(420)).forced shouldBe emptySet()
    }
})
