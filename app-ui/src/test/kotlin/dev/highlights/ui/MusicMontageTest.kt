package dev.highlights.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import dev.highlights.core.i18n.I18n
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.VideoStream
import dev.highlights.montage.DrumHit
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.ExtraMarks
import dev.highlights.montage.IntentRange
import dev.highlights.montage.IntentMark
import dev.highlights.montage.IntentKind
import dev.highlights.montage.MusicPcm
import dev.highlights.montage.SectionKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalComposeUiApi::class)
class MusicMontageTest : FunSpec({
    val media = MediaInfo(Path("D:/Vidéo/WARDOGS_1/WARDOGS_partie1.mp4"), 1, 40.minutes, video = VideoStream(0, "h264", 3440, 1440, 60.0))
    val noop = java.lang.reflect.Proxy.newProxyInstance(UiActions::class.java.classLoader, arrayOf(UiActions::class.java)) { _, m, _ -> if (m.returnType == java.lang.Boolean.TYPE) false else null } as UiActions
    fun group(vararg kills: Double) = PlanGroup(media, kills.map { it.seconds }, 1.0)
    val period = 0.476
    // Morceau : 126 BPM, 3 min 54 ; passage du montage de 0:24.8 à 0:52.9, un plan par kill.
    val beats = (0 until 490).map { (0.046 + it * period).seconds }
    val musicStart = 24.81.seconds
    val placed = listOf(1000.0, 1100.0, 1200.0, 1300.0, 1400.0, 1500.0).map { group(it) }
    val clips = placed.mapIndexed { i, g ->
        val start = (i * 8 * period).seconds
        PlanClip(g, start, start + (8 * period).seconds, listOf(PlanKill(start + (2 * period).seconds, g.refs.last())), i == 1)
    }
    val left = listOf(group(1700.0), group(1800.0))
    // Proposition de l'étape 1 : un repère par kill, un ralenti sur la drop, une transition, pas de vitrine.
    val proposal = MusicIntents(
        (placed.indices.map { i -> IntentMark(i + 1, IntentKind.KILL, musicStart + ((i * 8 + 2) * period).seconds) } +
            listOf(IntentMark(10, IntentKind.SLOW, musicStart + (10 * period).seconds), IntentMark(11, IntentKind.TRANSITION, musicStart + (16 * period).seconds))).sortedBy { it.at },
    )
    val view = PlanView(
        music = "Rome Is Burning.mp3", bpm = 126.07, musicStart = musicStart, duration = (6 * 8 * period).seconds,
        beats = (0 until 48).map { (it * period).seconds }, energy = List(48) { 0.6 },
        sections = listOf(PlanSection(0.seconds, 5.7.seconds, SectionKind.BUILD_UP, 0.3), PlanSection(5.7.seconds, 22.8.seconds, SectionKind.DROP, 1.0)),
        dropAt = 5.713.seconds, clips = clips, left = left, musicPath = Path("D:/Musique/Rome Is Burning.mp3"), proposal = proposal,
    )
    val rate = dev.highlights.montage.SongWave.PER_SECOND
    val low = FloatArray(234 * rate) { i -> val t = i.toDouble() / rate; val since = ((t - 0.046) % period) / period; ((if (t < 30.5) 0.3 else 0.95) * kotlin.math.exp(-since * 5)).toFloat() }
    val wave = dev.highlights.montage.SongWave(rate, low, FloatArray(low.size) { i -> (0.35 + 0.2 * sin(i * 0.05)).toFloat() * (if (i < 30.5 * rate) 0.4f else 1f) })
    val editor = MusicEditorUi(
        beatPeriod = period.seconds,
        loading = false, duration = 234.seconds, wave = wave, beats = beats, notes = beats.map { it + 11.milliseconds },
        sections = listOf(SongSection(0.seconds, 8.6.seconds, SectionKind.INTRO, 0.1), SongSection(8.6.seconds, 30.522.seconds, SectionKind.BUILD_UP, 0.3), SongSection(30.522.seconds, 92.4.seconds, SectionKind.DROP, 1.0), SongSection(92.4.seconds, 234.seconds, SectionKind.BODY, 0.5)),
    )

    fun controller(initial: MontageConstraints = MontageConstraints.NONE, step: EditorStep = EditorStep.KILLS, sound: FakeSound? = null): Pair<MusicEditorController, MutableStateFlow<UiState>> {
        val state = MutableStateFlow(UiState(montage = MontageUiState(constraints = initial, plan = MontagePlanState(loading = false, view = view), editor = editor.copy(step = step))))
        val c = MusicEditorController(
            CoroutineScope(Dispatchers.Unconfined), state, { null },
            { change -> state.value = state.value.copy(montage = state.value.montage?.let(change)) }, {}, sinks = { sound },
        )
        c.planned(view)
        return c to state
    }
    fun ed(state: MutableStateFlow<UiState>) = state.value.montage!!.editor!!

    fun sec(d: Duration) = d.inWholeMicroseconds / 1e6

    test("3a : les repères proposés, tous les groupes comptés, la tête de lecture au début du passage") {
        val (_, state) = controller()
        val e = ed(state)
        e.intents shouldBe proposal
        e.proposal shouldBe proposal
        e.groups.size shouldBe placed.size + left.size
        e.extraMarks() shouldBe emptyList()
        e.playhead shouldBe musicStart
        e.canUndo shouldBe false
    }

    test("calage : temps, moitié, quart, libre ; la frappe entendue au trait l'emporte ; Alt : tel quel") {
        val b = beats[100]
        val quarter = (beats[101] - b) / 4
        val bare = editor.copy(notes = emptyList())
        bare.snapped(b + 150.milliseconds) shouldBe b
        bare.copy(snap = EditorSnap.HALF).snapped(b + 200.milliseconds) shouldBe b + quarter * 2
        bare.copy(snap = EditorSnap.QUARTER).snapped(b + 110.milliseconds) shouldBe b + quarter
        bare.copy(snap = EditorSnap.FREE).snapped(b + 110.milliseconds) shouldBe b + 110.milliseconds
        bare.snapped(b + 110.milliseconds, free = true) shouldBe b + 110.milliseconds
        editor.snapped(b + 150.milliseconds) shouldBe b + 11.milliseconds
        // Coupes et plages : libres, avec un léger aimant près d'un trait ; Alt et « Libre » : tel quel.
        editor.loose(b + 150.milliseconds) shouldBe b + 150.milliseconds
        editor.loose(b + 30.milliseconds) shouldBe b
        editor.loose(b + 30.milliseconds, free = true) shouldBe b + 30.milliseconds
        editor.copy(snap = EditorSnap.FREE).loose(b + 30.milliseconds) shouldBe b + 30.milliseconds
        editor.copy(span = 2.seconds).loose(b + 30.milliseconds) shouldBe b + 30.milliseconds
        // Loin du dernier temps détecté : tel quel.
        bare.snapped(beats.last() + 3.seconds) shouldBe beats.last() + 3.seconds
        // Une frappe trop loin du trait n'est pas ce temps-là.
        editor.copy(notes = listOf(b + 60.milliseconds)).snapped(b) shouldBe b
    }

    test("calage sur la batterie, par défaut : la frappe, sinon l'instant tel quel ; les flèches vont d'une frappe à l'autre") {
        val b = beats[100]
        val hits = listOf(0, 375, 750, 1000).map { DrumHit(b + it.milliseconds, true) }
        val on = editor.copy(hits = hits)
        on.snap shouldBe EditorSnap.DRUMS
        on.snapped(b + 405.milliseconds, tapped = true) shouldBe b + 375.milliseconds
        on.snapped(b + 340.milliseconds) shouldBe b + 375.milliseconds
        on.snapped(b + 200.milliseconds) shouldBe b + 200.milliseconds
        on.snapped(b + 405.milliseconds, free = true) shouldBe b + 405.milliseconds
        val (c, state) = controller()
        state.value = state.value.copy(montage = state.value.montage!!.copy(editor = ed(state).copy(hits = hits)))
        c.addMark(IntentKind.KILL, sec(b + 390.milliseconds))
        val id = ed(state).selected
        c.nudge(1)
        ed(state).intents!!.killMarks.any { it.at == b + 750.milliseconds && it.byHand } shouldBe true
        ed(state).selected shouldBe id
    }

    test("3a : un kill déplacé emmène son ralenti, une coupe sa transition ; annuler et rétablir") {
        val (c, state) = controller()
        // Le ralenti (10) est sur le kill 2, la transition (11) seule.
        c.move(EditorMove.MARK, "2", 70.0, free = true)
        ed(state).intents!!.marks.filter { it.id == 2 || it.id == 10 }.map { it.at }.toSet() shouldBe setOf(70.seconds)
        ed(state).intents!!.marks.single { it.id == 2 }.byHand shouldBe true
        state.value.montage!!.constraints.isEmpty shouldBe true
        ed(state).canUndo shouldBe true
        c.undo()
        ed(state).intents shouldBe proposal
        ed(state).canUndo shouldBe false
        c.redo()
        ed(state).intents!!.marks.single { it.id == 10 }.at shouldBe 70.seconds
        // Une nouvelle modification efface ce qu'on pouvait rétablir.
        c.undo()
        c.remove(MusicEditorController.markKey(2))
        ed(state).intents!!.marks.none { it.id == 2 || it.id == 10 } shouldBe true
        ed(state).canRedo shouldBe false
        // Kills de la partie : ils ne se déplacent qu'en 3b.
        val before = ed(state).intents
        c.move(EditorMove.KILL, placed[0].key, 70.0, free = true)
        ed(state).intents shouldBe before
    }

    test("3a : poser un kill et une coupe, changer la coupe en transition et retour, ralenti d'un kill") {
        val (c, state) = controller()
        c.addMark(IntentKind.CUT, 100.0, free = true)
        val key = ed(state).selected!!
        // Au même endroit : la coupe déjà là est choisie, pas doublée.
        c.addMark(IntentKind.CUT, 100.0, free = true)
        ed(state).intents!!.of(IntentKind.CUT).size shouldBe 1
        c.toggleOption(key)
        fun item() = MusicEditorController.cutItems(ed(state).intents!!).single { it.at == 100.seconds }
        item().transition shouldBe true
        // La coupe reste : une transition seule irait à la coupe la plus proche.
        ed(state).intents!!.of(IntentKind.CUT).size shouldBe 1
        c.toggleOption(ed(state).selected!!)
        item().transition shouldBe false
        c.remove(ed(state).selected!!)
        ed(state).intents!!.of(IntentKind.CUT) shouldBe emptyList()
        // La transition proposée, sans coupe : changée en coupe, elle devient un repère « coupe ».
        c.toggleOption(MusicEditorController.markKey(11))
        ed(state).intents!!.of(IntentKind.TRANSITION) shouldBe emptyList()
        ed(state).intents!!.of(IntentKind.CUT).size shouldBe 1
        c.addMark(IntentKind.KILL, 120.0, free = true)
        val kill = ed(state).selected!!
        c.toggleOption(kill)
        ed(state).intents!!.of(IntentKind.SLOW).any { it.at == 120.seconds } shouldBe true
        c.toggleOption(kill)
        ed(state).intents!!.of(IntentKind.SLOW).none { it.at == 120.seconds } shouldBe true
    }

    test("3a : plusieurs plages sans kill, réunies quand elles se touchent, d'un temps au moins ; tout remettre en auto s'annule") {
        val (c, state) = controller()
        fun ranges() = ed(state).intents!!.showcases
        c.addShowcase(sec(beats[10]), sec(beats[14]))
        c.addShowcase(sec(beats[30]), sec(beats[20]))
        ranges().map { it.start to it.end } shouldBe listOf(beats[10] to beats[14], beats[20] to beats[30])
        ed(state).selected shouldBe MusicEditorController.showcaseKey(1)
        c.move(EditorMove.SHOWCASE_START, "1", sec(beats[13]), free = false)
        ranges().map { it.start to it.end } shouldBe listOf(beats[10] to beats[30])
        // Un simple clic : quatre temps.
        c.addShowcase(sec(beats[50]), sec(beats[50]))
        (ranges()[1].end - ranges()[1].start).inWholeMilliseconds.toDouble() shouldBe (4 * period * 1000 plusOrMinus 2.0)
        c.move(EditorMove.SHOWCASE_END, "1", sec(beats[40]), free = false)
        (ranges()[1].end - ranges()[1].start).inWholeMilliseconds.toDouble() shouldBe (2 * period * 1000 plusOrMinus 2.0)
        c.move(EditorMove.SHOWCASE, "1", sec(beats[60]), free = false)
        ranges()[1].start shouldBe beats[60]
        c.remove(MusicEditorController.showcaseKey(0))
        ranges().size shouldBe 1
        val mine = ed(state).intents
        c.resetAuto()
        ed(state).intents shouldBe proposal
        c.undo()
        ed(state).intents shouldBe mine
    }

    test("3a : une plage trop près des kills est signalée, une plage qui les recouvre garde ses morceaux ; jamais moins de deux temps") {
        val (c, state) = controller()
        val kills = proposal.killMarks
        // Juste après un kill : rien ne restera, comme le planificateur le décide.
        c.addShowcase(sec(kills[1].at) + 0.1, sec(kills[1].at) + 1.4)
        ed(state).lostShowcases().single().start shouldBe ed(state).intents!!.showcases.single().start
        // Retirer ce kill la fait revenir.
        c.remove(MusicEditorController.markKey(kills[1].id))
        ed(state).lostShowcases() shouldBe emptyList()
        c.undo()
        c.undo()
        // Loin de tout, à peine tracée : deux temps, gardée.
        c.addShowcase(150.0, 150.4)
        ed(state).lostShowcases() shouldBe emptyList()
        c.undo()
        // Par-dessus un kill : coupée en deux autour de lui.
        c.addShowcase(sec(kills.last().at) - 1.5, sec(kills.last().at) + 6)
        ed(state).intents!!.showcases.single().let { r ->
            val pieces = ed(state).shownPieces(r)
            pieces.isEmpty() shouldBe false
            pieces.none { (a, b) -> kills.last().at in a..b } shouldBe true
        }
    }

    test("3a : repères « kill » en trop, le plus faible signalé") {
        val (c, state) = controller()
        listOf(120.0, 130.0, 140.0).forEach { c.addMark(IntentKind.KILL, it, free = true) }
        ed(state).intents!!.killMarks.size shouldBe 9
        ed(state).extraMarks().size shouldBe 1
        c.setExtras(ExtraMarks.EMPTY)
        ed(state).intents!!.extras shouldBe ExtraMarks.EMPTY
    }

    test("3a : flèches : le repère choisi avance d'un trait de la grille, sinon la tête de lecture d'un temps") {
        val (c, state) = controller()
        c.addMark(IntentKind.CUT, sec(beats[200]))
        c.nudge(1)
        ed(state).intents!!.of(IntentKind.CUT).single().at shouldBe beats[201]
        c.setSnap(EditorSnap.HALF)
        c.nudge(-1)
        (ed(state).intents!!.of(IntentKind.CUT).single().at - (beats[200] + beats[201]) / 2).absoluteValue shouldBeLessThan 1.milliseconds
        c.select(null)
        c.seek(sec(beats[300]) + 0.05)
        c.nudge(1)
        ed(state).playhead shouldBe beats[301]
        c.stepBeats(-4)
        ed(state).playhead shouldBe beats[297]
        c.zoom(100.0)
        ed(state).span shouldBe 234.seconds
        c.zoom(0.0001)
        ed(state).span shouldBe MusicEditorUi.MIN_SPAN
    }

    test("« Kill ici » à l'arrêt : un kill sous la tête de lecture, à la place de celui qui y est") {
        val (c, state) = controller()
        c.seek(sec(beats[250]) + 0.03)
        c.tap()
        val added = ed(state).intents!!.killMarks.single { it.at == beats[250] + 11.milliseconds }
        added.byHand shouldBe true
        ed(state).take shouldBe null
        val count = ed(state).intents!!.killMarks.size
        c.tap()
        ed(state).intents!!.killMarks.size shouldBe count
    }

    test("« Kill ici » à l'écoute : les kills s'ajoutent sans rien retirer, et s'annulent d'un coup") {
        val sound = FakeSound()
        val (c, state) = controller(sound = sound)
        // Un kill proposé tous les 8 temps : 1 à 6, de 54 à 94.
        val marks = proposal.killMarks
        c.load(MusicPcm(1000, ShortArray(234_000)))
        c.seek(sec(marks[1].at) - 1.0)
        c.toggle()
        ed(state).playing shouldBe true
        fun tapAt(at: Duration) { sound.at(at, from = marks[1].at - 1.seconds); c.tap() }
        val first = marks[1].at - (2 * period).seconds
        val taps = listOf(first, first + (4 * period).seconds, first + (8 * period).seconds)
        taps.forEach(::tapAt)
        val now = ed(state).intents!!.killMarks
        // Le 2 est entre les frappes : il reste, avec son ralenti, comme les autres.
        marks.all { it in now } shouldBe true
        now.size shouldBe marks.size + 3
        ed(state).intents!!.of(IntentKind.SLOW) shouldBe proposal.of(IntentKind.SLOW)
        now.filter { it.byHand }.size shouldBe 3
        ed(state).take!!.let { (it.to - it.from).inWholeMilliseconds.toDouble() shouldBe (8 * period * 1000 plusOrMinus 3.0) }
        // Une longue pause sans frappe finit la prise : les kills laissés passer restent.
        tapAt(marks[4].at + (2 * period).seconds)
        ed(state).intents!!.killMarks.let { l -> (marks[2] in l && marks[3] in l && marks[4] in l) shouldBe true }
        c.undo()
        ed(state).intents!!.killMarks.filter { it.byHand }.size shouldBe 3
        c.undo()
        ed(state).intents shouldBe proposal
        c.stopPlayback()
        ed(state).playing shouldBe false
    }

    test("« Kill ici » sur un kill déjà là : le même kill, gardé avec son ralenti et compté comme posé à la main") {
        val (c, state) = controller()
        val there = proposal.killMarks[1]
        c.seek(sec(there.at))
        c.tap()
        val now = ed(state).intents!!
        now.killMarks.map { it.id to it.at } shouldBe proposal.killMarks.map { it.id to it.at }
        now.killMarks[1].byHand shouldBe true
        now.of(IntentKind.SLOW) shouldBe proposal.of(IntentKind.SLOW)
        c.undo()
        ed(state).intents shouldBe proposal
    }

    test("« Kill ici » tout près d'un kill calé sur la frappe : pas de doublon ; à un demi-temps, un kill de plus") {
        val (c, state) = controller()
        val there = proposal.killMarks[1]
        c.move(EditorMove.MARK, there.id.toString(), sec(there.at) - 0.08, free = true)
        val moved = ed(state).intents!!.killMarks
        moved.none { it.at == there.at } shouldBe true
        c.seek(sec(there.at))
        c.tap()
        ed(state).intents!!.killMarks shouldBe moved
        c.setSnap(EditorSnap.HALF)
        c.seek(sec(there.at) + period / 2)
        c.tap()
        ed(state).intents!!.killMarks.size shouldBe moved.size + 1
    }

    test("« Coupe ici » à l'écoute : ne remplace que les coupes, calées sur le temps, et se mêle aux kills tapés") {
        val sound = FakeSound()
        val (c, state) = controller(sound = sound)
        val marks = proposal.killMarks
        c.load(MusicPcm(1000, ShortArray(234_000)))
        c.seek(sec(marks[1].at) - 1.0)
        val start = marks[1].at - (2 * period).seconds
        c.addMark(IntentKind.CUT, sec(start + (2 * period).seconds))
        val old = ed(state).intents!!.of(IntentKind.CUT).single()
        val before = ed(state).intents
        c.toggle()
        fun tapAt(at: Duration, kind: IntentKind) { sound.at(at, from = start - (2 * period).seconds); c.tap(kind) }
        c.seek(sec(start - (2 * period).seconds))
        tapAt(start + 30.milliseconds, IntentKind.CUT)
        ed(state).cutTake!!.from shouldBe ed(state).intents!!.of(IntentKind.CUT).first().at
        ed(state).take shouldBe null
        ed(state).intents!!.killMarks shouldBe marks
        tapAt(start + (1 * period).seconds, IntentKind.KILL)
        tapAt(start + (4 * period).seconds, IntentKind.CUT)
        val now = ed(state).intents!!
        // La coupe qui était sous la prise est partie ; un kill tapé entre les deux n'a pas arrêté la prise des coupes.
        now.of(IntentKind.CUT).none { it.id == old.id } shouldBe true
        now.of(IntentKind.CUT).size shouldBe 2
        now.killMarks.size shouldBe marks.size + 1
        // Tapée 30 ms à côté : sur le même calage qu'un kill.
        now.of(IntentKind.CUT).all { it.at == ed(state).snapped(it.at) } shouldBe true
        c.undo()
        c.undo()
        ed(state).intents shouldBe before
        c.stopPlayback()
        ed(state).cutTake shouldBe null
    }

    test("« Placer les plans » ; 3b : échanger deux kills, un autre kill, retirer un plan ; annuler s'arrête à l'entrée en 3b") {
        val (c, state) = controller()
        fun constraints() = state.value.montage!!.constraints
        c.move(EditorMove.MARK, "4", 60.0, free = true)
        c.placeClips()
        constraints().intents shouldBe ed(state).intents
        constraints().layout shouldBe null
        ed(state).step shouldBe EditorStep.CLIPS
        // Ce qui a été fait en 3a ne s'annule pas depuis 3b.
        ed(state).canUndo shouldBe false
        c.undo()
        ed(state).intents!!.marks.single { it.id == 4 }.at shouldBe 60.seconds
        c.move(EditorMove.MARK, "4", 70.0, free = true)
        ed(state).intents!!.marks.single { it.id == 4 }.at shouldBe 60.seconds
        // Le kill du repère 1 glissé sur le plan du repère 3 : échange.
        val marks = proposal.killMarks
        c.move(EditorMove.KILL, placed[0].key, sec(marks[2].at), free = true)
        constraints().intents!!.fixed[marks[2].id] shouldBe placed[0].refs.last()
        constraints().intents!!.fixed[marks[0].id] shouldBe placed[2].refs.last()
        constraints().forced.contains(placed[0].refs.last()) shouldBe true
        c.undo()
        constraints().intents!!.fixed shouldBe emptyMap()
        constraints().forced shouldBe emptySet()
        c.redo()
        constraints().intents!!.fixed.size shouldBe 2
        // Un autre kill ici : celui-ci est exclu, plus fixé nulle part.
        c.remove(placed[0].key)
        constraints().excluded.contains(placed[0].refs.last()) shouldBe true
        constraints().intents!!.fixed.values.none { it == placed[0].refs.last() } shouldBe true
        // Une correction faite dans un autre panneau s'annule aussi.
        val before = constraints()
        state.value = state.value.copy(montage = state.value.montage!!.copy(constraints = before.exclude(placed[4].refs.last())))
        c.planned(view)
        c.undo()
        constraints() shouldBe before
        c.removeClip(placed[1].key)
        constraints().intents!!.marks.none { it.id == marks[1].id } shouldBe true
        c.addShowcase(sec(beats[100]), sec(beats[100]))
        constraints().intents!!.showcases.size shouldBe 1
        // De retour en 3a, tout redevient annulable, jusqu'au premier déplacement.
        c.backToKills()
        ed(state).step shouldBe EditorStep.KILLS
        repeat(20) { c.undo() }
        ed(state).intents shouldBe proposal
    }

    test("captures : 3a (vue proche, éloignée, prise, repère et coupe choisis, trop de repères) et 3b (build/ui-snapshots/music_editor*.png)") {
        val out = Path("build", "ui-snapshots").createDirectories()
        val (_, st) = controller()
        val laid = ed(st)
        val base = MontageUiState(music = Path("D:/Musique/Rome Is Burning.mp3"), plan = MontagePlanState(loading = false, view = view), editor = laid.copy(playhead = 30.523.seconds, dropAt = 30.523.seconds))
        val marks = proposal.killMarks
        val edited = proposal.copy(
            marks = (proposal.marks.map { if (it.id == marks[2].id) it.copy(at = 44.335.seconds, byHand = true) else it } + listOf(
                IntentMark(20, IntentKind.KILL, 55.60.seconds, true), IntentMark(21, IntentKind.KILL, 55.84.seconds, true), IntentMark(22, IntentKind.KILL, 56.08.seconds, true),
                IntentMark(23, IntentKind.CUT, 41.95.seconds, true), IntentMark(24, IntentKind.SLOW, 44.335.seconds, true), IntentMark(26, IntentKind.KILL, 47.5.seconds, true),
            )).sortedBy { it.at },
            showcases = listOf(IntentRange(37.9.seconds, 41.0.seconds, true), IntentRange(49.0.seconds, 53.0.seconds)),
        )
        val zoom = base.editor!!.copy(intents = edited, playhead = 44.335.seconds, span = 18.seconds, canUndo = true)
        val states = listOf(
            "music_editor_planning" to base.copy(plan = MontagePlanState(fraction = 0.42, stage = "Visée · groupe 61/143", eta = 38.seconds, since = System.currentTimeMillis() - 27_000)),
            "music_editor_ready" to base.copy(plan = base.plan!!.copy(took = 72.seconds)),
            "music_editor_kills" to base,
            "music_editor_kills_far" to base.copy(editor = base.editor!!.copy(span = 60.seconds)),
            "music_editor_kills_take" to base.copy(editor = zoom.copy(take = EditorTake(38.86.seconds, 43.8.seconds), cutTake = EditorTake(40.1.seconds, 43.2.seconds))),
            "music_editor_kills_selected" to base.copy(editor = zoom.copy(selected = MusicEditorController.markKey(marks[2].id))),
            "music_editor_kills_cut" to base.copy(editor = zoom.copy(selected = MusicEditorController.markKey(23))),
            "music_editor_kills_over" to base.copy(editor = zoom.copy(intents = edited.copy(marks = edited.marks + IntentMark(25, IntentKind.KILL, 50.0.seconds, true)))),
            "music_editor_kills_lost" to base.copy(editor = zoom.copy(selected = MusicEditorController.showcaseKey(0), intents = edited.copy(showcases = listOf(IntentRange(45.0.seconds, 46.6.seconds, true), IntentRange(48.0.seconds, 53.0.seconds, true))))),
            "music_editor_clips" to base.copy(
                constraints = MontageConstraints(intents = proposal),
                editor = base.editor!!.copy(step = EditorStep.CLIPS, selected = placed[2].key),
            ),
        )
        for ((name, s) in states) {
            for ((tag, folder) in listOf("fr" to "", "en" to "en/", I18n.PSEUDO_TAG to "long/", "ja" to "ja/")) {
                I18n.withLanguage(tag) {
                    val image = SceneRendering.image(1600, 940) { HighlightsTheme { MusicMontageContent(s, s.editor!!, noop, androidx.compose.ui.Modifier) } }
                    val file: Path = out.resolve("$folder$name.png")
                    file.parent.createDirectories()
                    file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
            }
        }
    }

    test("capture : ce qui est appris des placements, dans « Goûts appris » (build/ui-snapshots/taste_layout.png)") {
        val out = Path("build", "ui-snapshots").createDirectories()
        val learned = dev.highlights.montage.LearnedLayout(
            montages = 4, chosen = 41, offset = 25.milliseconds, offsetSpread = 4.milliseconds, offsetActive = true,
            accentGain = 0.26, accentActive = true, density = 1.21, densityActive = true,
            offbeatShare = 0.12, autoOffbeatShare = 0.05, afterDropShare = 0.6, autoAfterDropShare = 0.55,
        )
        val states = listOf("taste_layout" to learned, "taste_layout_pending" to learned.copy(montages = 2, offsetActive = false, accentActive = false, densityActive = false), "taste_layout_none" to dev.highlights.montage.LearnedLayout.NONE)
        for ((name, l) in states) {
            for ((tag, folder) in listOf("fr" to "", "en" to "en/", I18n.PSEUDO_TAG to "long/", "ja" to "ja/")) {
                I18n.withLanguage(tag) {
                    val image = SceneRendering.image(760, 300) { HighlightsTheme { LayoutTasteCard(dev.highlights.pipeline.TasteState(Path("taste-history.json"), 0, 0, dev.highlights.montage.TasteLearner.learn(emptyList()), emptyList(), null, null, null, layout = l), noop) } }
                    val file: Path = out.resolve("$folder$name.png")
                    file.parent.createDirectories()
                    file.writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
                }
            }
        }
    }
})

/** Sortie son dont le test choisit l'instant joué ; [write] attend, comme une vraie sortie au tampon plein. */
internal class FakeSound : dev.highlights.ui.player.AudioSink {
    override val rate = 1_000_000
    @Volatile override var playedFrames = 0L
        private set
    private val closed = java.util.concurrent.CountDownLatch(1)

    fun at(t: Duration, from: Duration) { playedFrames = (t - from).inWholeMicroseconds }
    override fun write(bytes: ByteArray, length: Int) = closed.await()
    override fun pause() {}
    override fun resume() {}
    override fun drain() {}
    override fun close() = closed.countDown()
}
