package dev.highlights.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.MouseInjectionScope
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import dev.highlights.core.model.MediaInfo
import dev.highlights.core.model.VideoStream
import dev.highlights.montage.IntentKind
import dev.highlights.montage.IntentMark
import dev.highlights.montage.IntentRange
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.SectionKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.io.path.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Vrais gestes de souris et vraies touches sur la frise (3a et 3b), par les mêmes endroits que le dessin
 * ([TimelineGeometry]). Un glisser est donné en plusieurs mouvements séparés, l'écran se redessinant entre chacun,
 * comme avec une souris (22/11 : bords et repères qui lâchaient dès le premier mouvement).
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalTestApi::class)
class EditorDragTest : FunSpec({
    val media = MediaInfo(Path("D:/Vidéo/partie.mp4"), 1, 40.minutes, video = VideoStream(0, "h264", 1920, 1080, 60.0))
    val period = 0.32
    val beats = (0 until 700).map { (it * period).seconds }
    val marks = listOf(IntentMark(1, IntentKind.KILL, 40.seconds), IntentMark(2, IntentKind.KILL, 50.seconds))
    val intents = MusicIntents(marks, showcases = listOf(IntentRange(43.seconds, 45.seconds, true)))
    val view = PlanView(
        music = "x.mp3", bpm = 187.6, musicStart = 30.seconds, duration = 30.seconds,
        beats = (0 until 90).map { (it * period).seconds }, energy = List(90) { 0.6 },
        sections = listOf(PlanSection(0.seconds, 30.seconds, SectionKind.DROP, 1.0)),
        dropAt = 0.seconds, clips = emptyList(), left = listOf(PlanGroup(media, listOf(100.seconds), 1.0), PlanGroup(media, listOf(200.seconds), 1.0)),
        musicPath = Path("D:/Musique/x.mp3"), proposal = intents,
    )
    val editor = MusicEditorUi(
        loading = false, duration = 200.seconds, beats = beats, notes = emptyList(),
        sections = listOf(SongSection(0.seconds, 27.seconds, SectionKind.INTRO, 0.2), SongSection(27.seconds, 200.seconds, SectionKind.DROP, 1.0)),
        snap = EditorSnap.FREE, playhead = 44.seconds, span = 16.seconds,
    )

    val groups = listOf(PlanGroup(media, listOf(300.seconds), 1.0), PlanGroup(media, listOf(400.seconds), 1.0))
    val clips = groups.mapIndexed { i, g -> PlanClip(g, (10 + 5 * i).seconds, (15 + 5 * i).seconds, listOf(PlanKill((if (i == 0) 10 else 18).seconds, g.refs.last())), false) }

    /** L'écran 3 pour de vrai : son contrôleur, une fenêtre de test, et ce que [act] y fait. */
    fun scene(step: EditorStep = EditorStep.KILLS, snap: EditorSnap = EditorSnap.FREE, act: Stage.() -> Unit): MontageUiState {
        // 3b : les deux repères à 40 et 48 s, un plan pour chacun.
        val v = if (step == EditorStep.CLIPS) view.copy(clips = clips, proposal = intents.copy(marks = listOf(marks[0], marks[1].copy(at = 48.seconds)))) else view
        val c0 = if (step == EditorStep.CLIPS) MontageConstraints(intents = v.proposal) else MontageConstraints.NONE
        val state = MutableStateFlow(UiState(montage = MontageUiState(constraints = c0, plan = MontagePlanState(loading = false, view = v), editor = editor.copy(step = step, snap = snap))))
        val c = MusicEditorController(
            CoroutineScope(Dispatchers.Unconfined), state, { null },
            { change -> state.value = state.value.copy(montage = state.value.montage?.let(change)) }, {}, sinks = { null },
        )
        c.planned(v)
        val calls = mutableListOf<String>()
        val actions = java.lang.reflect.Proxy.newProxyInstance(UiActions::class.java.classLoader, arrayOf(UiActions::class.java)) { _, m, args ->
            calls += m.name
            when (m.name) {
                "moveEditor" -> c.move(EditorMove.valueOf(args[0] as String), args[1] as String?, args[2] as Double, args[3] as Boolean)
                "addEditorMark" -> c.addMark(IntentKind.valueOf(args[0] as String), args[1] as Double, args[2] as Boolean)
                "addEditorShowcase" -> c.addShowcase(args[0] as Double, args[1] as Double, args[2] as Boolean)
                "removeEditorMark" -> c.remove(args[0] as String)
                "removeEditorClip" -> c.removeClip(args[0] as String)
                "selectEditor" -> c.select(args[0] as String?)
                "seekEditor" -> c.seek(args[0] as Double)
                "stepEditorBeats" -> c.stepBeats(args[0] as Int)
                "zoomEditor" -> c.zoom(args[0] as Double)
                "nudgeEditor" -> c.nudge(args[0] as Int)
                "tapEditorKill" -> c.tap()
                "tapEditorCut" -> c.tap(IntentKind.CUT)
                "undoEditor" -> c.undo()
                "redoEditor" -> c.redo()
                else -> null
            }
            if (m.returnType == java.lang.Boolean.TYPE) false else null
        } as UiActions
        runDesktopComposeUiTest(1400, 760) {
            setContent {
                val s by state.collectAsState()
                HighlightsTheme { MusicMontageContent(s.montage!!, s.montage!!.editor!!, actions, Modifier.fillMaxSize()) }
            }
            waitForIdle()
            Stage(this, state, calls).act()
        }
        return state.value.montage!!
    }
    fun MontageUiState.at(id: Int) = this.editor!!.intents!!.marks.single { it.id == id }.at.inWholeMilliseconds / 1000.0

    test("un repère glissé suit la souris jusqu'au bout, même au-delà de son voisin") {
        val m = scene { drag(at(40.0, Lane.KILLS), at(47.0, Lane.KILLS)) }
        m.at(1) shouldBe (47.0 plusOrMinus 0.05)
        m.at(2) shouldBe 50.0
    }

    test("plage sans kill : tracée, déplacée par le milieu à longueur égale, allongée par un bord") {
        fun ranges(m: MontageUiState) = m.editor!!.intents!!.showcases.map { (it.end - it.start).inWholeMilliseconds / 1000.0 }
        val moved = scene { drag(at(44.0, Lane.SHOWCASE), at(47.0, Lane.SHOWCASE)) }
        ranges(moved).single() shouldBe (2.0 plusOrMinus 0.01)
        (moved.editor!!.intents!!.showcases.single().start - 46.seconds).absoluteValue.inWholeMilliseconds.toDouble() shouldBe (0.0 plusOrMinus 170.0)
        ranges(scene { drag(at(45.0, Lane.SHOWCASE), at(48.0, Lane.SHOWCASE)) }).single() shouldBe (5.0 plusOrMinus 0.2)
        ranges(scene { drag(at(47.0, Lane.SHOWCASE), at(50.0, Lane.SHOWCASE)) }).last() shouldBe (3.0 plusOrMinus 0.35)
    }

    test("coupe et plage sans kill : entre deux temps là où on les lâche, même calé sur le temps ; un kill, lui, va sur le temps") {
        val i = beats.indexOfFirst { it > 46.seconds }
        val off = (beats[i] + 150.milliseconds).inWholeMicroseconds / 1e6
        fun off(m: MontageUiState) = m.editor!!.intents!!
        val m = scene(snap = EditorSnap.BEAT) {
            click(at(off, Lane.CUTS))
            click(at(off, Lane.KILLS))
            drag(at(off, Lane.SHOWCASE), at(off + 2, Lane.SHOWCASE))
        }
        off(m).of(IntentKind.CUT).single().at.inWholeMilliseconds / 1000.0 shouldBe (off plusOrMinus 0.012)
        beats.contains(off(m).killMarks.single { it.byHand }.at) shouldBe true
        val r = off(m).showcases.last()
        r.start.inWholeMilliseconds / 1000.0 shouldBe (off plusOrMinus 0.012)
    }

    test("clic sur une ligne : ajoute ; clic sur un repère : choisit ; clic droit : retire") {
        val m = scene {
            click(at(45.0, Lane.KILLS))
            click(at(46.0, Lane.CUTS))
        }.editor!!.intents!!
        m.killMarks.size shouldBe 3
        m.of(IntentKind.CUT).single().at.inWholeMilliseconds / 1000.0 shouldBe (46.0 plusOrMinus 0.05)
        scene { click(at(40.0, Lane.KILLS)) }.editor!!.let {
            it.selected shouldBe MusicEditorController.markKey(1)
            it.intents!!.killMarks.size shouldBe 2
        }
        scene { mouse { rightClick(at(40.0, Lane.KILLS)) } }.editor!!.intents!!.killMarks.map { it.id } shouldBe listOf(2)
    }

    test("clic sur l'onde : la tête de lecture y va ; molette : un temps ; Ctrl + molette : zoom") {
        val there = scene { click(at(48.0, Lane.WAVE)) }.editor!!
        there.playhead!!.inWholeMilliseconds / 1000.0 shouldBe (48.0 plusOrMinus 0.05)
        val start = beats.minBy { (it - 44.seconds).absoluteValue }
        scene { mouse { moveTo(at(44.0, Lane.WAVE)); scroll(1f) } }.editor!!.playhead shouldBe beats[beats.indexOf(start) + 1]
        val zoomed = scene {
            click(at(44.0, Lane.WAVE))
            test.onRoot().performKeyInput { keyDown(Key.CtrlLeft) }
            mouse { scroll(1f) }
            test.onRoot().performKeyInput { keyUp(Key.CtrlLeft) }
        }.editor!!
        (zoomed.span > 16.seconds) shouldBe true
    }

    test("clavier : K pose un kill (une fois, même tenue), Suppr le retire, Ctrl+Z et Ctrl+Y, Espace écoute") {
        val m = scene {
            keys { keyDown(Key.K) }
            test.mainClock.advanceTimeBy(1500)
            keys { keyUp(Key.K) }
            state.value.montage!!.editor!!.intents!!.killMarks.size shouldBe 3
            keys { pressKey(Key.Delete) }
            state.value.montage!!.editor!!.intents!!.killMarks.size shouldBe 2
            keys { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
            state.value.montage!!.editor!!.intents!!.killMarks.size shouldBe 3
            keys { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
            keys { withKeyDown(Key.CtrlLeft) { pressKey(Key.Y) } }
            keys { pressKey(Key.Spacebar) }
            keys { pressKey(Key.C) }
            calls.count { it == "tapEditorCut" } shouldBe 1
            calls.count { it == "tapEditorKill" } shouldBe 1
            calls.count { it == "toggleEditorPlayback" } shouldBe 1
        }
        m.editor!!.intents!!.killMarks.size shouldBe 3
    }

    test("3b : un plan glissé sur l'autre les échange ; clic droit retire le plan ; « + » ajoute un passage sans kill") {
        val swapped = scene(EditorStep.CLIPS) { drag(at(42.0, Lane.CLIPS), at(47.0, Lane.CLIPS)) }.constraints.intents!!.fixed
        swapped shouldBe mapOf(2 to groups[0].refs.last(), 1 to groups[1].refs.last())
        scene(EditorStep.CLIPS) { mouse { rightClick(at(47.0, Lane.CLIPS)) } }.constraints.intents!!.marks.map { it.id } shouldBe listOf(1)
        val plus = scene(EditorStep.CLIPS) { click(at(45.0, Lane.CLIPS).copy(y = geometry().bounds(Lane.CLIPS).start + 15f)) }
        plus.constraints.intents!!.showcases.size shouldBe 1 // elle commence où finit celle du départ : réunies
        plus.constraints.intents!!.showcases.last().end shouldBeGreaterThan 45.seconds
    }

    test("3b : un kill de la liste glissé sur un plan prend sa place ; lâché hors de la frise : rien") {
        val m = scene(EditorStep.CLIPS) {
            val card = test.onNodeWithTag("tray-${view.left[0].key}")
            val from = card.fetchSemanticsNode().boundsInRoot
            val to = test.onNodeWithTag("timeline").fetchSemanticsNode().boundsInRoot.topLeft + at(42.0, Lane.CLIPS)
            card.performMouseInput {
                moveTo(center)
                press()
                for (i in 1..8) moveTo(center + (to - from.center) * (i / 8f))
                release()
            }
            test.waitForIdle()
        }
        m.constraints.intents!!.fixed shouldBe mapOf(1 to view.left[0].refs.last())
        scene(EditorStep.CLIPS) {
            test.onNodeWithTag("tray-${view.left[0].key}").performMouseInput { moveTo(center); press(); moveTo(center + Offset(60f, 0f)); release() }
            test.waitForIdle()
        }.constraints.intents!!.fixed shouldBe emptyMap()
    }
})

/** La fenêtre de test : gestes et touches, avec les endroits de la frise. */
@OptIn(ExperimentalTestApi::class)
internal class Stage(val test: ComposeUiTest, val state: MutableStateFlow<UiState>, val calls: List<String>) {
    private val node get() = test.onNodeWithTag("timeline")

    fun geometry(): TimelineGeometry {
        val size = node.fetchSemanticsNode().size
        val e = state.value.montage!!.editor!!
        return TimelineGeometry(size.width.toFloat(), size.height.toFloat(), e.playhead!!.inWholeMicroseconds / 1e6, e.span.inWholeMicroseconds / 1e6, e.step, 1f)
    }

    fun at(seconds: Double, lane: Lane) = geometry().let { Offset(it.x(seconds), it.middle(lane)) }

    fun mouse(block: MouseInjectionScope.() -> Unit) {
        node.performMouseInput(block)
        test.waitForIdle()
    }

    fun click(p: Offset) = mouse { moveTo(p); press(MouseButton.Primary); release(MouseButton.Primary) }

    fun drag(from: Offset, to: Offset, steps: Int = 10) {
        mouse { moveTo(from); press(MouseButton.Primary) }
        for (i in 1..steps) mouse { moveTo(from + (to - from) * (i / steps.toFloat())) }
        mouse { release(MouseButton.Primary) }
    }

    fun keys(block: androidx.compose.ui.test.KeyInjectionScope.() -> Unit) {
        test.onRoot().performKeyInput(block)
        test.waitForIdle()
    }
}
