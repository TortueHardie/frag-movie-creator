package dev.highlights.montage

import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.MontageSettings
import dev.highlights.core.model.ScoredTimeline
import dev.highlights.core.model.TimelineEvent
import dev.highlights.core.model.VideoStream
import dev.highlights.core.model.WindowGrid
import dev.highlights.core.session.Session
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.writeText
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Morceau fabriqué à 120 BPM : une mélodie seule 16 s, puis la drop (grosse caisse à chaque temps et basse) 32 s. */
class SongPinsTest : FunSpec({
    val rate = SongParts.RATE
    val length = 48
    val drop = 16.0
    fun track(add: (FloatArray) -> Unit) = FloatArray(rate * length).also(add)
    fun FloatArray.note(at: Double, seconds: Double, hz: Double, level: Double, decay: Double) {
        val from = (at * rate).toInt()
        for (i in 0 until (seconds * rate).toInt()) if (from + i < size) this[from + i] += (level * sin(2 * PI * hz * i / rate) * exp(-decay * i / rate)).toFloat()
    }
    val noise = Random(1)
    val drums = track { x ->
        var t = drop
        while (t < length) {
            x.note(t, 0.2, 60.0, 0.9, 20.0)
            val from = (t * rate).toInt()
            for (i in 0 until 600) if (from + i < x.size) x[from + i] += (0.3 * (noise.nextDouble() * 2 - 1) * exp(-i / 150.0)).toFloat()
            t += 0.5
        }
    }
    val bass = track { x -> x.note(drop, length - drop, 80.0, 0.5, 0.0) }
    val other = track { x -> for (k in 0 until length) x.note(k.toDouble(), 0.9, 440.0, 0.25, 3.0) }
    val parts = SongParts(mapOf(SongPart.DRUMS to drums, SongPart.BASS to bass, SongPart.OTHER to other, SongPart.VOCALS to FloatArray(rate * length)))
    val beats = List(length * 2) { (it * 500).milliseconds }
    val music = MusicAnalysis(
        Path.of("morceau.mp3"), length.seconds, 120.0, beats, 0, DoubleArray(beats.size) { 0.5 }, DoubleArray(beats.size) { 0.5 },
        listOf(MusicSection(0, 32, -20.0, 0.3), MusicSection(32, beats.size, -8.0, 1.0, kind = SectionKind.DROP)), 32,
    )
    val map = SongPins.of(parts, music)
    val media = MediaInfo(Path.of("partie.mp4"), 1, 30.minutes, video = VideoStream(0, "h264", 1920, 1080, 60.0))
    /** Des kills seuls, toutes les 40 s, de score croissant avec leur place dans [scores]. */
    fun groups(scores: List<Double>): List<KillGroup> {
        val grid = WindowGrid(1.seconds, 1.seconds, media.duration)
        val session = Session(
            createdAt = Instant.EPOCH, media = media, profileId = "wardogs",
            timeline = ScoredTimeline(grid, List(grid.count) { 0.5 }, emptyMap(), events = scores.indices.map { TimelineEvent((40 * (it + 1)).seconds, "kill", 1.0, "game-events") }),
            highlights = emptyList(),
        )
        return KillGrouping.groups(listOf(session), MontageSettings()).sortedBy { it.kills.last() }.mapIndexed { i, g -> g.copy(score = scores[i]) }
    }
    fun at(p: SongPin) = p.at.inWholeMicroseconds / 1e6

    test("la drop est là où la basse revient avec la batterie, et porte le repère le plus fort") {
        map.drops shouldHaveSize 1
        (abs(map.drops.single().inWholeMilliseconds / 1000.0 - drop) < 0.05) shouldBe true
        val pin = map.pins.minBy { abs(at(it) - drop) }
        pin.reason shouldBe PinReason.DROP
        pin.strength shouldBe 1.0
    }

    test("sans paroles, presque rien avant la drop ; après, un kill par temps sur la batterie puis plus espacé") {
        map.pins.count { at(it) < drop - 0.1 } shouldBe map.pins.count { at(it) < drop - 0.1 && it.reason == PinReason.MOMENT }
        val fast = map.pins.map(::at).filter { it in drop - 0.1..drop + 14 }.zipWithNext { a, b -> b - a }
        val slow = map.pins.map(::at).filter { it > drop + 17 }.zipWithNext { a, b -> b - a }
        withClue("$fast puis $slow") {
            (fast.average() < 0.7) shouldBe true
            (slow.average() > 0.9) shouldBe true
        }
    }

    test("aucun repère de batterie là où aucune frappe ne s'entend") {
        val silent = map.pins.filter { it.reason == PinReason.DRUMS && abs(at(it) * 2 - Math.rint(at(it) * 2)) > 0.1 }
        silent.shouldBeEmpty()
    }

    test("une drop posée à la main en est une, à son instant") {
        SongPins.of(parts, music.copy(dropByHand = 24.seconds)).drops shouldContain 24.seconds
    }

    /** Le même morceau, ses pistes refaites : [drumsOf] et [bassOf] ajoutent leurs sons à une piste vide. */
    fun song(vocals: FloatArray = FloatArray(rate * length), otherLevel: Float = 1f, bassOf: (FloatArray) -> Unit, drumsOf: (FloatArray) -> Unit) = SongParts(
        mapOf(SongPart.DRUMS to track(drumsOf), SongPart.BASS to track(bassOf), SongPart.OTHER to FloatArray(other.size) { other[it] * otherLevel }, SongPart.VOCALS to vocals),
    )
    fun FloatArray.kick(at: Double, level: Double = 0.9) {
        note(at, 0.09, 60.0, level, 20.0)
        val from = (at * rate).toInt()
        for (i in 0 until 600) if (from + i < size) this[from + i] += (level / 3 * (noise.nextDouble() * 2 - 1) * exp(-i / 150.0)).toFloat()
    }

    test("un petit coup d'élan juste avant la grosse caisse ne prend pas la drop") {
        val pickup = song(bassOf = { it.note(drop - 0.12, length - drop, 80.0, 0.5, 0.0) }) { x ->
            x.kick(drop - 0.12, 0.3)
            for (k in 0 until 64) x.kick(drop + k * 0.5)
        }
        val found = SongPins.of(pickup, music).drops.single().inWholeMilliseconds / 1000.0
        withClue("$found") { (abs(found - drop) < 0.05) shouldBe true }
    }

    test("un roulement garde ses frappes : un repère faible ne glisse pas de l'une à l'autre") {
        val roll = song(bassOf = { it.note(drop, length - drop, 80.0, 0.5, 0.0) }) { x ->
            for (k in 0 until 64) if (drop + k * 0.5 !in 36.0..<42.0) x.kick(drop + k * 0.5)
            // Plus serré puis un peu moins : le roulement est repéré en son milieu, il reste des frappes après lui.
            for (k in 0 until 20) x.kick(36 + k * 0.1)
            for (k in 0 until 32) x.kick(38 + k * 0.125)
        }
        val heard = SongMoments.of(roll, music, emptySet()).moments.map { it.at }.filter { it in 35.0..43.0 }
        withClue("$heard") { (heard.zipWithNext { a, b -> b - a }.max() < 0.7) shouldBe true }
    }

    test("une brève coupure pendant le passage rapide n'est pas une nouvelle drop") {
        val cut = song(bassOf = { x ->
            x.note(drop, 8.0, 80.0, 0.5, 0.0)
            x.note(26.0, length - 26.0, 80.0, 0.5, 0.0)
        }) { x -> for (k in 0 until 64) if (drop + k * 0.5 !in 24.0..<26.0) x.kick(drop + k * 0.5) }
        SongPins.of(cut, music).drops shouldHaveSize 1
    }

    test("sans paroles lues, une voix répétée comme un rythme porte les kills") {
        val from = 32.0
        val voice = track { x -> for (k in 0 until 16) x.note(from + k * 0.5, 0.5, 500.0, 0.8, 3.0) }
        val sample = song(voice, 0.05f, { it.note(drop, from - drop, 80.0, 0.5, 0.0) }) { x -> for (k in 0 until 32) x.kick(drop + k * 0.5) }
        val sung = music.copy(sections = listOf(MusicSection(0, 32, -20.0, 0.3), MusicSection(32, 64, -8.0, 1.0, kind = SectionKind.DROP), MusicSection(64, music.beats.size, -14.0, 0.6)))
        val map = SongPins.of(sample, sung)
        map.stretches.last().lead shouldBe SongLead.VOICE
        withClue("${map.pins.filter { at(it) > from }}") { (map.pins.count { it.reason == PinReason.VOICE && at(it) in from..from + 8 } >= 4) shouldBe true }
    }

    /** Le même morceau, batterie muette de 28 s à 36 s et contretemps marqués avant ; [level] : volume de la batterie. */
    fun broken(level: Double): SongPinMap {
        val hats = Random(2)
        val x = FloatArray(drums.size) { if (it / rate.toDouble() in 28.0 - 0.02..36.0 - 0.02) 0f else (drums[it] * level).toFloat() }
        for (k in 40 until 56) {
            val from = ((k * 0.5 + 0.25) * rate).toInt()
            for (i in 0 until 600) x[from + i] += (level * 0.4 * (hats.nextDouble() * 2 - 1) * exp(-i / 150.0)).toFloat()
        }
        return SongPins.of(SongParts(parts.tracks + (SongPart.DRUMS to x)), music)
    }

    test("la batterie se tait puis revient : un passage calme, et une rafale par demi-temps qui monte vers lui") {
        val m = broken(1.0)
        withClue("${m.calms} ${m.bursts}") {
            m.calms shouldHaveSize 1
            (abs(m.calms.single().start / 1.seconds - 28) < 0.3) shouldBe true
            (abs(m.calms.single().end / 1.seconds - 36) < 0.8) shouldBe true
            val rise = m.bursts.first()
            rise.toEnd shouldBe true
            rise.pins.all { at(it) in 19.9..28.0 } shouldBe true
            // Avec les repères de tous les jours, un kill par demi-temps.
            val all = (rise.pins + m.pins).map(::at).filter { it in 21.0..27.9 }.sorted().zipWithNext { a, b -> b - a }
            (all.average() < 0.35) shouldBe true
            (all.min() > 0.15) shouldBe true
        }
    }

    test("une batterie qui ne porte pas le morceau peut baisser sans faire un passage calme") {
        broken(0.05).calms.shouldBeEmpty()
    }

    test("vagues : le calme se vide, les kills en trop vont à la rafale, au plus près du calme") {
        fun pin(t: Double) = SongPin((t * 1000).toInt().milliseconds, PinReason.DRUMS, 0.5)
        val pins = (0 until 60).map { pin(it.toDouble()) }
        val burst = SongBurst((0 until 8).map { SongPin((22_500 + it * 1000).milliseconds, PinReason.BURST, 0.45) }, toEnd = true)
        val m = SongPinMap(pins, emptyList(), emptyList(), listOf(SongCalm(30.seconds, 40.seconds)), listOf(burst))
        fun waves(groups: Int, to: Int = 60) = SongIntents.waves(m, 0.seconds, to.seconds, groups)
        // 50 repères hors du calme, 5 kills de plus : les cinq derniers de la rafale.
        val five = waves(55)
        five shouldHaveSize 55
        five.none { at(it) in 30.0..39.8 } shouldBe true
        five.filter { it.reason == PinReason.BURST } shouldBe burst.pins.takeLast(5)
        // Pas assez de kills en trop : pas de rafale, et les repères de tous les jours seulement.
        waves(52).none { it.reason == PinReason.BURST } shouldBe true
        waves(20).none { it.reason == PinReason.BURST } shouldBe true
        // Dans un montage court, dix secondes sans kill seraient presque tout ce qu'on voit.
        waves(100, to = 41).any { at(it) in 31.0..39.0 } shouldBe true
    }

    test("trop de repères pour les kills : les plus forts restent, les autres restent répartis") {
        val pins = List(20) { SongPin((it * 500).milliseconds, PinReason.DRUMS, 0.5) } + SongPin(4250.milliseconds, PinReason.DROP, 1.0)
        val kept = SongIntents.thin(pins, 6)
        kept shouldHaveSize 6
        kept.map { it.reason } shouldContain PinReason.DROP
        kept.map { it.at.inWholeMilliseconds }.zipWithNext { a, b -> b - a }.max().let { (it <= 3500) shouldBe true }
        SongIntents.thin(pins, 50) shouldHaveSize 21
    }

    test("trop de repères pour les kills : le calme d'avant les claps cède les siens, sans rester vide") {
        val calm = List(8) { SongPin((it * 2).seconds, PinReason.VOICE, SongPins.OPTIONAL) }
        val claps = List(30) { SongPin(16.seconds + (it * 430).milliseconds, PinReason.CLAP, 0.6) }
        val kept = SongIntents.thin(calm + claps, 24, 0.seconds)
        val before = kept.count { it.reason == PinReason.VOICE }
        withClue("$before kill(s) dans le calme") { (before in 1..2) shouldBe true }
        // Assez de kills : rien ne bouge.
        SongIntents.thin(calm + claps, 38) shouldHaveSize 38
    }

    test("les meilleurs kills vont aux repères les plus forts, avant la force des temps") {
        val marks = MusicIntents(
            listOf(IntentMark(1, IntentKind.KILL, 18.seconds, strength = 0.5), IntentMark(2, IntentKind.KILL, 22.seconds, strength = 1.0), IntentMark(3, IntentKind.KILL, 26.seconds, strength = 0.15)),
        )
        val a = IntentLayout.assign(groups(listOf(0.2, 0.9, 0.5)), music, marks)
        a.byMark.mapValues { it.value.score } shouldBe mapOf(1 to 0.5, 2 to 0.9, 3 to 0.2)
    }

    test("proposition : chaque kill est sur un repère du passage, un long vide devient des plans de partie") {
        val groups = groups(List(30) { 0.5 + it / 100.0 })
        val auto = MontagePlanner.plan(groups, music, MontageSettings(maxDuration = 40.seconds))
        val intents = SongIntents.propose(auto, map, groups.size)!!
        intents.killMarks.shouldNotBeEmpty()
        intents.killMarks.forEach { m -> map.pins.map { it.at } shouldContain m.at }
        val plan = IntentLayout.plan(groups, music, auto.settings, intents)
        plan.byIntents shouldBe true
        (plan.duration <= 40.seconds) shouldBe true
        plan.clips.filter { !it.showcase }.map { plan.music.beatTime(it.slot.startBeat) + it.anchorOutput(plan.music) }.forEach { t ->
            withClue("$t") { map.pins.any { (it.at - t).absoluteValue < 5.milliseconds } shouldBe true }
        }
        SongIntents.propose(auto, map.copy(pins = emptyList()), groups.size) shouldBe null
        // Moitié moins de repères que de kills montrés : le plan automatique reste, sans perdre de kills.
        val shown = auto.clips.count { !it.showcase }
        SongIntents.propose(auto, map.copy(pins = intents.killMarks.take(shown / 2).map { SongPin(it.at, PinReason.DRUMS, 0.5) }), groups.size) shouldBe null
    }

    test("un double kill qui prend deux repères laisse sa place à l'autre kill, et le montage ne rétrécit pas") {
        val pins = map.pins.filter { it.at > drop.seconds }.map { it.copy(strength = 0.5) }
        val gap = pins[1].at - pins[0].at
        val singles = groups(List(6) { 0.5 + it / 100.0 })
        val double = singles.first().let { g -> g.copy(kills = listOf(g.kills.last() - gap, g.kills.last()), score = 0.9) }
        val all = listOf(double) + singles.drop(1)
        val auto = MontagePlanner.plan(all, music, MontageSettings(maxDuration = 40.seconds))
        val plan = SongIntents.plan(auto, map.copy(pins = pins), all)!!.first
        plan.clips.count { !it.showcase } shouldBe all.size
        (plan.duration >= minOf(auto.settings.length.min, auto.duration)) shouldBe true
    }

    test("un repère par temps : les kills peu lisibles qui n'ont pas de plan plus long sortent, un par un") {
        val pins = map.pins.filter { it.at > drop.seconds }.map { it.copy(strength = 0.5) }
        val all = groups(List(20) { 0.5 + it / 100.0 }).mapIndexed { i, g -> g.copy(traits = g.kills.map { KillTraits(view = if (i % 4 == 1) 0.6 else 0.9) }) }
        val auto = MontagePlanner.plan(all, music, MontageSettings(maxDuration = 40.seconds))
        val dense = map.copy(pins = pins)
        val (plan, intents) = SongIntents.plan(auto, dense, all)!!
        val shown = plan.clips.filter { !it.showcase }.map { it.group }
        // Aucun kill bien visible n'est perdu, et plus aucun autre n'est sur un plan d'un temps.
        shown.count { KeyShots.clear(it) } shouldBe all.count { KeyShots.clear(it) }
        IntentLayout.assign(shown.map { g -> all.single { it.kills == g.kills } }, music, intents, auto.settings).hurried.shouldBeEmpty()
        // Un kill que l'utilisateur garde n'est jamais retiré.
        val forced = all.map { it.copy(forced = true) }
        SongIntents.plan(auto, dense, forced)!!.first.clips.count { !it.showcase } shouldBe all.size
    }

    test("un morceau n'est séparé que si ses quatre pistes sont là ; les mots se recollent") {
        val dir = Files.createTempDirectory("pistes")
        val song = dir.resolve("titre.mp3").also { it.writeText("abc") }
        val store = SongPartsStore(dir)
        store.folderOf(song) shouldBe dir.resolve("titre-3")
        Files.createDirectories(store.folderOf(song))
        SongPart.entries.dropLast(1).forEach { store.folderOf(song).resolve("${it.file}.flac").writeText("x") }
        store.has(song) shouldBe false
        store.folderOf(song).resolve("other.wav").writeText("x")
        store.has(song) shouldBe true
        val words = dir.resolve("words.json").also {
            it.writeText("""{"transcription":[{"tokens":[{"text":"[_BEG_]","offsets":{"from":0,"to":0}},{"text":" ble","offsets":{"from":100,"to":200},"p":0.9},{"text":"ed","offsets":{"from":200,"to":300},"p":0.5},{"text":" it","offsets":{"from":300,"to":400},"p":0.8}]}]}""")
        }
        SongPartsStore.words(words) shouldBe listOf(listOf(SungWord("bleed", 0.1, 0.3, 0.5), SungWord("it", 0.3, 0.4, 0.8)))
        SongPartsStore.words(dir.resolve("absent.json")).shouldBeEmpty()
    }
})
