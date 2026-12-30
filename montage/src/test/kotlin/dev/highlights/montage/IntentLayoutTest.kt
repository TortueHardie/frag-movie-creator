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
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.time.Instant
import kotlin.io.path.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Étape 1 = repères d'intention sur la musique (kill, multi-kill, coupe, ralenti, transition, vitrine), sans dire quel
 * kill ; étape 2 = quel kill va sur quel repère, et les plans construits autour (demande du 20/11).
 */
class IntentLayoutTest : FunSpec({
    val media = MediaInfo(Path("partie.mp4"), 1, 30.minutes, video = VideoStream(0, "h264", 1920, 1080, 60.0))
    // Kills seuls toutes les 2 minutes, et un double kill à 7:00 / 7:01.
    val kills = listOf(60.0, 180.0, 300.0, 420.0, 421.0, 540.0, 660.0, 780.0, 900.0)
    val session = run {
        val grid = WindowGrid(1.seconds, 1.seconds, media.duration)
        Session(
            createdAt = Instant.EPOCH, media = media, profileId = "wardogs",
            timeline = ScoredTimeline(grid, List(grid.count) { 0.5 }, emptyMap(), events = kills.map { TimelineEvent(it.seconds, "kill", 1.0, "game-events") }),
            highlights = emptyList(),
        )
    }
    val n = 240
    val music = MusicAnalysis(
        Path("musique.mp3"), 120.seconds, 120.0, List(n) { (it * 0.5).seconds }, downbeatPhase = 0,
        beatEnergy = DoubleArray(n) { 1.0 }, beatAccent = DoubleArray(n) { if (it % 4 == 0) 1.0 else 0.5 },
        sections = listOf(MusicSection(0, 32, -20.0, 0.1), MusicSection(32, 64, -14.0, 0.5), MusicSection(64, n, -8.0, 1.0)), dropBeat = 64,
    )
    val settings = MontageSettings(killOffset = Duration.ZERO, maxDuration = 60.seconds).earlierDefaults()
    // Les kills seuls rangés par score : 900 le meilleur, puis 780, 660…
    val groups = KillGrouping.groups(listOf(session), settings).map { g -> g.copy(score = g.kills.last().inWholeSeconds / 1000.0) }
    fun s(d: Duration) = d.inWholeMicroseconds / 1e6
    fun kill(id: Int, at: Double, kind: IntentKind = IntentKind.KILL) = IntentMark(id, kind, at.seconds, byHand = true)

    /** Chaque groupe placé tombe (son dernier kill) exactement sur son repère. */
    fun check(p: MontagePlan, a: IntentAssignment) {
        a.laid.forEach { (g, at) ->
            val c = p.clips.single { !it.showcase && it.group.kills.last() == g.kills.last() }
            withClue("kill ${g.kills.last()}") { s(p.music.beatTime(c.slot.startBeat) + c.toOutput(c.group.kills.last())) shouldBe (s(at) plusOrMinus 1e-3) }
        }
        p.clips.zipWithNext().all { (x, y) -> x.slot.endBeat == y.slot.startBeat } shouldBe true
    }

    // Les repères tapés sur « Bleed It Out » (140 bpm) : cinq au calme, puis vingt-huit au demi-temps.
    val tapped = listOf(
        15.243, 16.962, 18.68, 20.375, 22.082, 24.015, 24.23, 24.444, 24.659, 24.874, 25.089, 25.298, 25.507, 25.721, 25.936, 26.151, 26.366,
        26.581, 27.01, 27.225, 27.44, 27.654, 27.869, 28.084, 28.299, 28.734, 28.955, 29.164, 29.373, 29.582, 29.791, 30.005, 30.65,
    )
    val tappedBeats = 380
    val song = music.copy(
        bpm = 140.1, beats = List(tappedBeats) { (0.23 + it * 60 / 140.1).seconds }, beatEnergy = DoubleArray(tappedBeats) { 1.0 },
        beatAccent = DoubleArray(tappedBeats) { if (it % 4 == 3) 1.0 else 0.5 },
        sections = listOf(MusicSection(0, 55, -20.0, 0.1), MusicSection(55, tappedBeats, -8.0, 0.8)), dropBeat = 299,
    )

    /** Les kills vus à l'écran tombent exactement (2 ms) sur les instants [at] du morceau, ni plus ni moins. */
    fun heard(p: MontagePlan, at: List<Double>) = p.clips.filter { !it.showcase }.flatMap { c ->
        c.group.kills.filter { it >= c.start }.map { s(p.music.beatTime(c.slot.startBeat)) + s(c.toOutput(it)) }
    }.sorted().let { seen ->
        seen.size shouldBe at.size
        seen.zip(at).forEach { (x, y) -> x shouldBe (y plusOrMinus 2e-3) }
    }

    test("le meilleur kill va sur la drop, les suivants sur les repères les plus forts") {
        val intents = MusicIntents(listOf(kill(1, 26.0), kill(2, 32.0), kill(3, 37.0)))
        val a = IntentLayout.assign(groups, music, intents)
        // Le double kill de 7:00 est le meilleur groupe : sur la drop.
        a.byMark.getValue(2).kills.last() shouldBe 421.seconds
        // 26 s et 37 s : temps faibles égaux ; les deux suivants y vont, aucun repère vide.
        a.byMark.values.map { it.kills.last() }.toSet() shouldBe setOf(421.seconds, 900.seconds, 780.seconds)
        a.extras shouldBe emptyList()
        check(IntentLayout.plan(groups, music, settings, intents), a)
    }

    test("repères rapprochés ou « multi-kill » : le multi-kill y va, ses kills dans un seul plan") {
        val close = MusicIntents(listOf(kill(1, 30.0), kill(2, 30.5), kill(3, 31.0), kill(4, 36.0)))
        val a = IntentLayout.assign(groups, music, close)
        val multi = a.byMark.getValue(1)
        multi.kills shouldBe listOf(420.seconds, 421.seconds)
        a.byMark.getValue(2) shouldBe multi
        a.byMark.getValue(3) shouldBe multi
        // Le dernier kill du multi-kill tombe sur le dernier repère du groupe.
        a.laid.single { it.first == multi }.second shouldBe 31.0.seconds
        check(IntentLayout.plan(groups, music, settings, close), a)
        val marked = IntentLayout.assign(groups, music, MusicIntents(listOf(kill(1, 30.0), kill(2, 40.0, IntentKind.MULTI))))
        marked.byMark.getValue(2).kills.size shouldBe 2
    }

    test("longue rafale de repères : le doublé n'en prend que deux, chaque autre repère a son kill") {
        val a = IntentLayout.assign(groups, music, MusicIntents((0 until 7).map { kill(it + 1, 34.0 + it * 0.5) }))
        a.byMark.values.count { it.kills.size == 2 } shouldBe 2
        a.laid.size shouldBe 6
        a.extras shouldBe emptyList()
    }

    test("rafale : le doublé l'ouvre, ses deux kills à l'écran, et les kills seuls remplissent le reste") {
        // Deux doublés (1 s et 1,4 s entre leurs kills) et assez de kills seuls pour le reste.
        val times = listOf(20.0, 21.0, 60.0, 61.4) + (0 until 45).map { 100.0 + it * 30 }
        val many = session.copy(timeline = session.timeline.copy(events = times.map { TimelineEvent(it.seconds, "kill", 1.0, "game-events") }))
        val pool = KillGrouping.groups(listOf(many), settings)
        val intents = MusicIntents(tapped.mapIndexed { i, t -> kill(i + 1, t) })
        for (gap in listOf(Duration.ZERO, 45.seconds)) {
            val own = settings.copy(varietyGap = gap)
            val a = IntentLayout.assign(pool, song, intents, gap)
            a.byMark.size shouldBe tapped.size
            // Le premier repère de la rafale est le sixième.
            val head = a.byMark.getValue(6)
            head.kills.size shouldBe 2
            a.byMark.filterValues { it == head }.keys shouldBe setOf(6, 7)
            (8..tapped.size).forEach { a.byMark.getValue(it).kills.size shouldBe 1 }
            val p = IntentLayout.plan(pool, song, own, intents)
            p.clips.filter { it.group.kills.size == 2 && !it.showcase }.forEach { c ->
                withClue("doublé ${c.group.kills}, plan ${c.start}..${c.end}") { (c.start < c.group.kills.first()) shouldBe true }
            }
        }
    }

    test("deux repères au même écart que les kills d'un doublé : il y va, chaque kill exactement sur le sien") {
        // 1 s entre ses kills, 1,1 s entre les repères 2 et 3 : la rampe (±15 %) fait le reste. Le repère 5 est sur la drop.
        val intents = MusicIntents(listOf(kill(1, 20.0), kill(2, 24.0), kill(3, 25.1), kill(4, 28.0), kill(5, 32.0)))
        val a = IntentLayout.assign(groups, music, intents)
        val double = a.byMark.getValue(2)
        double.kills.size shouldBe 2
        a.byMark.filterValues { it == double }.keys shouldBe setOf(2, 3)
        a.extras shouldBe emptyList()
        val p = IntentLayout.plan(groups, music, settings, intents)
        check(p, a)
        heard(p, listOf(20.0, 24.0, 25.1, 28.0, 32.0))
        // Un repère entre les deux resterait sans kill : le doublé va ailleurs.
        val between = IntentLayout.assign(groups, music, MusicIntents(intents.marks + kill(6, 24.6)))
        between.byMark.values.count { it.earlierPins.isNotEmpty() } shouldBe 0
        // Sans rampe, 0,1 s d'écart ne tombe pas juste ; 0,03 s si.
        IntentLayout.fits(double, listOf(24.0.seconds, 25.1.seconds), 0.0) shouldBe false
        IntentLayout.fits(double, listOf(24.0.seconds, 25.03.seconds), 0.0) shouldBe true
        // Un repère « multi-kill » posé à la main passe avant.
        val marked = IntentLayout.assign(groups, music, MusicIntents(intents.marks + kill(6, 40.0, IntentKind.MULTI)))
        marked.byMark.getValue(6).kills.size shouldBe 2
    }

    test("doublé et triplé rapides dans la rafale tapée : chaque kill sur un repère, aucun repère muet") {
        // Doublé à 0,23 s, triplé à 0,2 puis 0,23 s : les écarts de la rafale (0,21 s), à la rampe près.
        val times = listOf(20.0, 20.23, 60.0, 60.2, 60.43) + (0 until 40).map { 100.0 + it * 30 }
        val many = session.copy(timeline = session.timeline.copy(events = times.map { TimelineEvent(it.seconds, "kill", 1.0, "game-events") }))
        val pool = KillGrouping.groups(listOf(many), settings)
        val intents = MusicIntents(tapped.mapIndexed { i, t -> kill(i + 1, t) })
        val a = IntentLayout.assign(pool, song, intents, settings.varietyGap)
        a.laid.map { it.first }.filter { it.earlierPins.isNotEmpty() }.map { it.kills.size }.sorted() shouldBe listOf(2, 3)
        a.laid.size shouldBe tapped.size - 3
        val p = IntentLayout.plan(pool, song, settings, intents)
        check(p, a)
        heard(p, tapped)
    }

    test("rafale juste après un kill : pas la place des deux kills du doublé, il va ailleurs") {
        // 0,75 s entre le kill d'avant et la rafale ; le doublé demande 1 s entre ses kills, plus un temps.
        val intents = MusicIntents(listOf(kill(1, 33.25)) + (0 until 6).map { kill(it + 2, 34.0 + it * 0.25) })
        val a = IntentLayout.assign(groups, music, intents)
        a.extras shouldBe emptyList()
        a.byMark.getValue(1).kills.size shouldBe 2
        (2..7).forEach { a.byMark.getValue(it).kills.size shouldBe 1 }
        // Seul en tête du montage : l'ouverture montre ses deux kills.
        val c = IntentLayout.plan(groups, music, settings, intents).clips.first()
        (c.start < c.group.kills.first()) shouldBe true
    }

    test("plus de repères que de kills : les repères en trop deviennent de la vitrine, ou restent vides") {
        val marks = (0 until 10).map { kill(it + 1, 20.0 + it * 3.0) }
        val a = IntentLayout.assign(groups, music, MusicIntents(marks))
        a.laid.size shouldBe 8
        a.extras.size shouldBe 2
        val showcase = IntentLayout.plan(groups, music, settings, MusicIntents(marks))
        showcase.clips.count { it.showcase } shouldBe 2
        check(showcase, a)
        val empty = IntentLayout.plan(groups, music, settings, MusicIntents(marks, extras = ExtraMarks.EMPTY))
        empty.clips.count { it.showcase } shouldBe 0
    }

    test("coupe ici : un plan commence exactement au repère ; vitrine sur sa plage") {
        val intents = MusicIntents(
            listOf(kill(1, 30.0), IntentMark(2, IntentKind.CUT, 33.0.seconds, true), kill(3, 36.0)),
            showcases = listOf(IntentRange(22.0.seconds, 25.0.seconds, true)),
        )
        val p = IntentLayout.plan(groups, music, settings, intents)
        p.clips.map { s(p.music.beatTime(it.slot.startBeat)) }.contains(33.0) shouldBe true
        // Vitrine de 22 s à 25 s, puis le premier kill ; aucun kill dedans.
        s(p.musicStart) shouldBe 22.0
        val shots = p.clips.takeWhile { it.showcase }
        s(p.music.beatTime(shots.last().slot.endBeat)) shouldBe 25.0
        check(p, IntentLayout.assign(groups, music, intents))
    }

    fun starts(p: MontagePlan) = p.clips.map { s(p.music.beatTime(it.slot.startBeat)) }

    fun cut(id: Int, at: Double) = IntentMark(id, IntentKind.CUT, at.seconds, byHand = true)

    test("coupes tapées dans une suite de kills à un temps d'écart : chacune à son instant, à la place de celle du planificateur") {
        val intents = MusicIntents(listOf(kill(1, 40.0), cut(2, 40.2), kill(3, 40.5), cut(4, 40.8), kill(5, 41.0), kill(6, 41.5)))
        val a = IntentLayout.assign(groups, music, intents)
        val p = IntentLayout.plan(groups, music, settings, intents)
        check(p, a)
        starts(p).let { (40.2 in it && 40.8 in it) shouldBe true }
        // Rien d'autre entre ces kills : le planificateur n'ajoute pas sa coupe à côté.
        starts(p).filter { it > 40.0 && it < 41.0 } shouldBe listOf(40.2, 40.8)
    }

    test("coupe juste après un kill posé entre deux temps : le kill ne prend pas son temps, la coupe reste") {
        val intents = MusicIntents(listOf(kill(1, 30.0), kill(2, 36.2), cut(3, 36.3), kill(4, 40.0)))
        val p = IntentLayout.plan(groups, music, settings, intents)
        check(p, IntentLayout.assign(groups, music, intents))
        (36.3 in starts(p)) shouldBe true
    }

    test("une coupe sur chaque temps, kills compris : aucun kill perdu, chaque coupe présente") {
        val marks = (0 until 7).map { kill(it + 1, 34.0 + it) } + (0 until 14).map { cut(it + 20, 33.5 + it * 0.5) }
        val p = IntentLayout.plan(groups, music, settings, MusicIntents(marks))
        check(p, IntentLayout.assign(groups, music, MusicIntents(marks)))
        (0 until 14).all { (33.5 + it * 0.5) in starts(p) } shouldBe true
    }

    test("coupe entre deux repères rapprochés : deux plans, pas un double kill d'un seul tenant") {
        val a = IntentLayout.assign(groups, music, MusicIntents(listOf(kill(1, 30.0), cut(2, 30.3), kill(3, 30.5))))
        (a.byMark.getValue(1) == a.byMark.getValue(3)) shouldBe false
    }

    test("coupe entre deux repères au même écart que les kills d'un doublé : il va ailleurs, la coupe reste") {
        val marks = listOf(kill(1, 30.0), kill(2, 31.0), kill(3, 40.0))
        IntentLayout.assign(groups, music, MusicIntents(marks)).byMark.getValue(1).earlierPins shouldBe listOf(30.seconds)
        // Au milieu, et à l'instant même du second kill.
        for (at in listOf(30.6, 31.0)) {
            val intents = MusicIntents(marks + cut(4, at))
            val a = IntentLayout.assign(groups, music, intents)
            (a.byMark.getValue(1) == a.byMark.getValue(2)) shouldBe false
            val p = IntentLayout.plan(groups, music, settings, intents)
            check(p, a)
            (at in starts(p)) shouldBe true
        }
    }

    test("coupe et vitrine entre deux temps : gardées à l'instant exact, les kills restent sur leurs repères") {
        val intents = MusicIntents(
            listOf(kill(1, 30.0), IntentMark(2, IntentKind.CUT, 33.17.seconds, true), kill(3, 36.0)),
            showcases = listOf(IntentRange(22.13.seconds, 25.31.seconds, true)),
        )
        val p = IntentLayout.plan(groups, music, settings, intents)
        s(p.musicStart) shouldBe 22.13
        s(p.music.beatTime(p.clips.takeWhile { it.showcase }.last().slot.endBeat)) shouldBe 25.31
        p.clips.map { s(p.music.beatTime(it.slot.startBeat)) }.contains(33.17) shouldBe true
        // Pas d'éclat de plan entre le bord et le temps voisin.
        p.clips.forEach { c -> (s(p.music.beatTime(c.slot.endBeat)) - s(p.music.beatTime(c.slot.startBeat)) >= 0.25) shouldBe true }
        check(p, IntentLayout.assign(groups, music, intents))
    }

    test("vitrine sur tout le début, qui recouvre les premiers kills : gardée jusqu'à l'approche du premier (22/11 : 4,8 s au lieu de 31)") {
        // Comme le montage de « life kinda sucks » : vitrine tirée du début jusqu'après la drop (32 s), kills un temps
        // sur deux à partir de la drop ; la vitrine en recouvrait deux, elle était abandonnée en entier.
        val intents = MusicIntents(
            (0 until 6).map { kill(it + 1, 32.0 + it) },
            showcases = listOf(IntentRange(0.seconds, 33.5.seconds, true)),
        )
        val p = IntentLayout.plan(groups, music, settings, intents)
        s(p.musicStart) shouldBe 0.0
        val shots = p.clips.takeWhile { it.showcase }
        (shots.size > 5) shouldBe true
        // Plus de plans de vitrine que de groupes : chaque plan reste un passage différent, jamais deux fois le même.
        (shots.size > groups.size) shouldBe true
        shots.map { it.group.media.path to it.start }.toSet().size shouldBe shots.size
        shots.zipWithNext().none { (a, b) -> a.group.media.path == b.group.media.path && a.start < b.end && b.start < a.end } shouldBe true
        // La vitrine s'arrête à l'approche du premier kill (deux temps avant lui).
        s(p.music.beatTime(shots.last().slot.endBeat)) shouldBe 31.0
        check(p, IntentLayout.assign(groups, music, intents))
    }

    test("morceaux de vitrine : coupés autour des kills, approche et fin laissées, morceaux trop courts écartés") {
        val period = 0.5.seconds
        KillLayout.fillerPieces(0.seconds, 20.seconds, listOf(10.seconds), period) shouldBe listOf(0.seconds to 9.seconds, 11.seconds to 20.seconds)
        KillLayout.fillerPieces(0.seconds, 20.seconds, emptyList(), period) shouldBe listOf(0.seconds to 20.seconds)
        // Un kill tout au début : le morceau d'avant (moins de deux temps) disparaît.
        KillLayout.fillerPieces(0.seconds, 5.seconds, listOf(0.5.seconds), period) shouldBe listOf(1.5.seconds to 5.seconds)
    }

    test("ralenti et transition seulement là où les repères les posent") {
        val intents = MusicIntents(
            listOf(kill(1, 26.0), kill(2, 32.0), IntentMark(3, IntentKind.SLOW, 32.0.seconds, true), kill(4, 38.0), IntentMark(5, IntentKind.TRANSITION, 35.2.seconds, true)),
        )
        val p = IntentLayout.plan(groups, music, settings, intents)
        p.byIntents shouldBe true
        val slowed = p.clips.filter { it.slow != null }
        slowed.size shouldBe 1
        slowed.single().slot.dropBeat shouldBe 64
        val whips = MontageRenderBuilder.whips(p)
        whips.count { it != null } shouldBe 1
        // Sur la coupe la plus proche de 35,2 s.
        val i = whips.indexOfFirst { it != null }
        val cutAt = s(p.music.beatTime(p.clips[i].slot.startBeat))
        p.clips.indices.drop(1).minBy { kotlin.math.abs(s(p.music.beatTime(p.clips[it].slot.startBeat)) - 35.2) } shouldBe i
        (cutAt > 32.0 && cutAt < 38.0) shouldBe true
        // Sans repère de ralenti ni de transition : aucun.
        val plain = IntentLayout.plan(groups, music, settings, MusicIntents(listOf(kill(1, 26.0), kill(2, 32.0), kill(4, 38.0))))
        plain.clips.count { it.slow != null } shouldBe 0
        MontageRenderBuilder.whips(plain).count { it != null } shouldBe 0
    }

    test("étape 2 : un kill mis à la main sur un repère y reste, les autres se répartissent") {
        val intents = MusicIntents(listOf(kill(1, 26.0), kill(2, 32.0), kill(3, 37.0)), fixed = mapOf(2 to KillRef("partie.mp4", 60.seconds)))
        val a = IntentLayout.assign(groups, music, intents)
        a.byMark.getValue(2).kills.last() shouldBe 60.seconds
        a.byMark.values.map { it.kills.last() }.toSet() shouldBe setOf(60.seconds, 421.seconds, 900.seconds)
        check(IntentLayout.plan(groups, music, settings, intents), a)
    }

    test("proposition de départ : un repère par kill du plan automatique, multi-kill compris") {
        val auto = MontagePlanner.best(groups, music, settings)
        val p = IntentLayout.propose(auto)
        val kills = auto.clips.filterNot { it.showcase }
        p.killMarks.size shouldBe kills.size
        p.killMarks.zip(kills).forEach { (m, c) ->
            s(m.at) shouldBe (s(auto.music.beatTime(c.slot.startBeat) + c.anchorOutput(auto.music)) plusOrMinus 1e-6)
            m.kind shouldBe (if (c.kills.size >= 2) IntentKind.MULTI else IntentKind.KILL)
        }
        p.marks.none { it.byHand } shouldBe true
    }

    test("repères à un temps d'écart : un kill peu lisible laisse sa place à un kill lisible d'un plan plus long") {
        // Trois repères serrés (un temps) : celui du milieu fait un plan d'un temps. Le reste a la place.
        val intents = MusicIntents(listOf(kill(1, 20.0), kill(2, 26.0), kill(3, 31.5), kill(4, 32.0), kill(5, 32.5), kill(6, 38.0)))
        fun seen(view: (KillGroup) -> Double) = groups.filter { it.kills.size == 1 }.map { g -> g.copy(traits = g.kills.map { KillTraits(view = view(g)) }) }
        val before = IntentLayout.assign(seen { 1.0 }, music, intents)
        val hidden = before.byMark.getValue(4).kills
        val a = IntentLayout.assign(seen { if (it.kills == hidden) 0.5 else 1.0 }, music, intents)
        KeyShots.clear(a.byMark.getValue(4)) shouldBe true
        // Il reste dans le montage, sur un repère qui a la place, et les autres ne bougent pas.
        a.byMark.entries.single { it.value.kills == hidden }.key shouldNotBe 4
        // L'ouverture garde son kill.
        a.byMark.getValue(1).kills shouldBe before.byMark.getValue(1).kills
        a.byMark.count { (id, g) -> g.kills != before.byMark.getValue(id).kills } shouldBe 2
        a.laid.map { it.second } shouldBe before.laid.map { it.second }
        // Mis là à la main : il y reste.
        val hand = intents.copy(fixed = mapOf(4 to KillRef("partie.mp4", hidden.last())))
        IntentLayout.assign(seen { if (it.kills == hidden) 0.5 else 1.0 }, music, hand).byMark.getValue(4).kills shouldBe hidden
    }

    test("durée du plan d'un kill entre ses voisins, coupes demandées comprises") {
        val marks = listOf(10.0, 10.5, 11.0, 14.0).map { it.seconds }
        s(ClearShots.length(10.5.seconds, marks, emptyList())!!) shouldBe (0.5 plusOrMinus 1e-6)
        s(ClearShots.length(11.seconds, marks, emptyList())!!) shouldBe (1.5 plusOrMinus 1e-6)
        s(ClearShots.length(11.seconds, marks, listOf(11.2.seconds))!!) shouldBe (0.5 plusOrMinus 1e-6)
        ClearShots.length(10.seconds, marks, emptyList()) shouldBe null
    }
})
