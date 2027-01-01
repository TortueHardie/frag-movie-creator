package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.montage.DropTime
import dev.highlights.montage.ExtraMarks
import dev.highlights.montage.IntentKind
import dev.highlights.montage.IntentMark
import dev.highlights.montage.IntentRange
import dev.highlights.montage.KillRef
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.SectionKind
import dev.highlights.montage.SongWave
import kotlinx.coroutines.launch
import java.awt.Cursor
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds

// Lues à chaque dessin : elles suivent le thème ([Palette]), plus sombres sur un thème clair.
private val SHOWCASE_COLOR get() = if (Palette.light) Color(0xFF7440CC) else Color(0xFFB98CFF)
private val WARN_COLOR get() = CHANGES
private val CUT_COLOR get() = Palette.text
private val TRANSITION_COLOR get() = if (Palette.light) Color(0xFFE0A100) else Color(0xFFFFD166)
private val WAVE_LOW get() = if (Palette.light) Color(0xFF7DB3C2) else Color(0xFF2B7F95)
private val WAVE_HIGH get() = if (Palette.light) Color(0xFF1B5F72) else Color(0xFFA5ECF7)
private val AUTO_FILL get() = lerp(Palette.surface, Palette.accent, 0.28f)
private val AUTO_TEXT get() = lerp(Palette.accent, Palette.text, 0.5f)
/** Texte sur un aplat clair dans tous les thèmes (transition). */
private val ON_LIGHT = Color(0xFF17110C)

private fun Duration.s(): Double = inWholeMicroseconds / 1e6

/** Lignes de la frise : règle et sections, forme d'onde, puis (3a) kills, coupes, plages sans kill ou (3b) plans. */
internal enum class Lane { RULER, WAVE, KILLS, CUTS, SHOWCASE, CLIPS }

/** Ce qui est sous le pointeur : [kind] ce qu'un glisser déplacerait, [key] sa clé, [at] son instant (secondes). */
internal data class TimelineHit(val kind: EditorMove?, val key: String?, val at: Double)

/**
 * Où tout se trouve sur la frise, en px : la tête de lecture à [HEAD] de la largeur, le morceau à [head] secondes
 * dessous. Sans Compose, pour que les tests visent les mêmes endroits que le dessin et la souris.
 */
internal class TimelineGeometry(val width: Float, val height: Float, val head: Double, val span: Double, val step: EditorStep, val dp: Float) {
    val ruler = 24 * dp
    val top = 46 * dp
    private val body = (height - top).coerceAtLeast(1f)

    fun x(seconds: Double): Float = (width * HEAD + (seconds - head) / span * width).toFloat()
    fun x(t: Duration): Float = x(t.s())
    fun time(x: Float): Double = head + (x - width * HEAD) / width * span

    /** Haut et bas de [lane] ; vide si l'étape ne la montre pas. */
    fun bounds(lane: Lane): ClosedFloatingPointRange<Float> {
        fun part(a: Float, b: Float) = (top + body * a)..(top + body * b)
        return if (step == EditorStep.KILLS) when (lane) {
            Lane.RULER -> 0f..top
            Lane.WAVE -> part(0f, 0.45f)
            Lane.KILLS -> part(0.45f, 0.70f)
            Lane.CUTS -> part(0.70f, 0.85f)
            Lane.SHOWCASE -> part(0.85f, 1f)
            Lane.CLIPS -> 0f..0f
        } else when (lane) {
            Lane.RULER -> 0f..top
            Lane.WAVE -> part(0f, 0.36f)
            Lane.CLIPS -> part(0.36f, 1f)
            else -> 0f..0f
        }
    }

    fun lane(y: Float): Lane? = Lane.entries.firstOrNull { l -> bounds(l).let { y >= it.start && y < it.endInclusive } }
    fun middle(lane: Lane): Float = bounds(lane).let { (it.start + it.endInclusive) / 2 }

    /** Le plan sous l'abscisse [x] (3b). */
    fun clipAt(x: Float, v: PlanView): PlanClip? = v.clips.firstOrNull { c -> x >= x(v.musicStart + c.start) && x < x(v.musicStart + c.end) }

    /** Le « + » d'une coupe entre deux kills sous [p] (3b) : son instant. */
    fun plusAt(p: Offset, v: PlanView): Duration? {
        if (step != EditorStep.CLIPS || p.y !in bounds(Lane.CLIPS).start..(bounds(Lane.CLIPS).start + 30 * dp)) return null
        return v.clips.zipWithNext().filter { (a, b) -> a.group != null && b.group != null }.map { (_, b) -> v.musicStart + b.start }
            .firstOrNull { abs(x(it) - p.x) <= 11 * dp }
    }

    /** Ce qu'il y a sous [p]. */
    fun hit(p: Offset, e: MusicEditorUi, v: PlanView?): TimelineHit? {
        val intents = e.intents
        when (lane(p.y)) {
            Lane.WAVE -> e.dropAt?.let { d ->
                val dx = p.x - x(d)
                if (dx >= -4 * dp && (dx <= 4 * dp || (dx <= FLAG_W * dp && p.y <= top + FLAG_H * dp))) return TimelineHit(EditorMove.DROP, null, d.s())
            }
            Lane.KILLS -> intents?.killMarks?.filter { abs(x(it.at) - p.x) <= 17 * dp }?.minByOrNull { abs(x(it.at) - p.x) }
                ?.let { return TimelineHit(EditorMove.MARK, "${it.id}", it.at.s()) }
            Lane.CUTS -> intents?.let(MusicEditorController::cutItems)?.filter { abs(x(it.at) - p.x) <= 34 * dp }?.minByOrNull { abs(x(it.at) - p.x) }
                ?.let { return TimelineHit(EditorMove.MARK, "${it.marks.first().id}", it.at.s()) }
            Lane.SHOWCASE -> intents?.showcases?.forEachIndexed { i, r ->
                val a = x(r.start)
                val b = x(r.end)
                if (p.x < a - 6 * dp || p.x > b + 6 * dp) return@forEachIndexed
                // Sur une plage étroite, le milieu reste une prise pour la déplacer.
                val edge = minOf(9 * dp, (b - a) / 3)
                return when {
                    p.x <= a + edge -> TimelineHit(EditorMove.SHOWCASE_START, "$i", r.start.s())
                    p.x >= b - edge -> TimelineHit(EditorMove.SHOWCASE_END, "$i", r.end.s())
                    else -> TimelineHit(EditorMove.SHOWCASE, "$i", r.start.s())
                }
            }
            Lane.CLIPS -> v?.let { clipAt(p.x, it) }?.let { c -> c.group?.let { g -> return TimelineHit(EditorMove.KILL, g.key, (v.musicStart + (c.kills.lastOrNull()?.at ?: c.start)).s()) } }
            else -> {}
        }
        return null
    }

    companion object {
        /** Place de la tête de lecture : à gauche du milieu, pour voir venir la suite. */
        const val HEAD = 0.4f
        const val FLAG_W = 56f
        const val FLAG_H = 20f
    }
}

/** Un glisser en cours, connu de la seule frise : l'état global ne change qu'au lâcher. */
private data class LiveDrag(val kind: EditorMove?, val key: String?, val at: Double, val pointer: Offset, val free: Boolean, val from: Double = at, val over: String? = null)

/** L'écran 3 du parcours : en-tête, morceau entier, écoute, frise, liste des kills (3b), barre du bas. */
@Composable
fun MusicMontageContent(montage: MontageUiState, editor: MusicEditorUi, actions: UiActions, modifier: Modifier = Modifier) {
    val plan = montage.plan
    val view = plan?.view
    val focus = remember { FocusRequester() }
    // Un panneau ouvert (calage d'un kill, drop) a ses propres touches et champs de saisie.
    val panel = plan?.timing != null || plan?.drop != null
    val ready = !editor.loading && view != null
    val current by rememberUpdatedState(editor)
    val head = remember { mutableDoubleStateOf(editor.playhead?.s() ?: 0.0) }
    val trayDrag = remember { mutableStateOf<LiveDrag?>(null) }
    var track by remember { mutableStateOf(Rect.Zero) }
    val held = remember { mutableSetOf<Key>() }
    LaunchedEffect(ready, panel) { if (ready && !panel) runCatching { focus.requestFocus() } }
    // Changer d'étape du parcours coupe l'écoute : plus rien à l'écran ne l'arrêterait.
    DisposableEffect(Unit) { onDispose { actions.stopEditorPlayback() } }
    FollowSound(editor, actions) { head.doubleValue = it }
    Surface(
        modifier.focusRequester(focus).focusable().onPreviewKeyEvent { if (panel || !ready) false else editorKey(it, current, actions, held) },
        color = Palette.background,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            EditorHeader(editor, view, actions)
            plan?.error?.let { Text(it, color = Palette.danger, style = MaterialTheme.typography.bodySmall) }
            editor.error?.let { Text(tr("ui.musicEditor.failed", "reason" to it), color = Palette.danger, style = MaterialTheme.typography.bodySmall) }
            if (editor.loading || view == null) {
                if (editor.error == null && plan?.error == null) {
                    if (editor.loading || plan == null) Busy(tr("ui.musicEditor.reading")) else PlanProgress(plan, actions)
                }
                return@Column
            }
            WholeSong(editor, view, head::doubleValue, actions) { head.doubleValue = it }
            ListenBar(editor, plan, actions)
            Box(Modifier.fillMaxWidth().weight(1f).heightIn(min = 120.dp).onGloballyPositioned { track = it.boundsInRoot() }) {
                Timeline(editor, view, montage.constraints, plan.thumbnails, plan.loading, head::doubleValue, { head.doubleValue = it }, trayDrag.value, actions) {
                    if (!panel) runCatching { focus.requestFocus() }
                }
            }
            plan.timing?.let { KillTimingPanel(it, actions, constraints = montage.constraints) }
            plan.drop?.let { MusicDropPanel(it, actions) }
            if (editor.step == EditorStep.CLIPS) {
                MarkerChips(montage.constraints, actions)
                Tray(view, plan.thumbnails, editor, head::doubleValue, { track }, actions) { trayDrag.value = it }
                ClipBar(editor, view, montage.constraints, actions)
            } else MarkBar(editor, actions)
        }
    }
}

/**
 * La tête de lecture : posée, celle de l'état ; à l'écoute, l'instant entendu, lu à chaque image. La sortie son n'avance
 * que par paquets : l'horloge des images avance entre deux et se recale doucement dessus.
 */
@Composable
private fun FollowSound(e: MusicEditorUi, actions: UiActions, onHead: (Double) -> Unit) {
    LaunchedEffect(e.playing, e.playhead, e.speed) {
        var clock = e.playhead?.s() ?: 0.0
        onHead(clock)
        if (!e.playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val heard = actions.editorPosition()
            if (heard != null) {
                clock += (now - last) / 1e9 * e.speed
                val gap = heard - clock
                clock += if (abs(gap) > RESYNC_S) gap else gap * 0.1
                onHead(clock)
            }
            last = now
        }
    }
}

/** Écart au son au-delà duquel la tête de lecture saute au lieu de se recaler en douceur. */
private const val RESYNC_S = 0.08

/** Touches de la frise ; vrai si la touche est prise. [held] : touches tenues, pour ne pas taper dix repères en restant sur K ou C. */
internal fun editorKey(ev: KeyEvent, e: MusicEditorUi, actions: UiActions, held: MutableSet<Key>): Boolean {
    if (ev.type == KeyEventType.KeyUp) {
        held.remove(ev.key)
        return false
    }
    if (ev.type != KeyEventType.KeyDown) return false
    val repeated = !held.add(ev.key)
    if (ev.isCtrlPressed) {
        when (ev.key) {
            Key.Z -> if (ev.isShiftPressed) actions.redoEditor() else actions.undoEditor()
            Key.Y -> actions.redoEditor()
            else -> return false
        }
        return true
    }
    when (ev.key) {
        Key.Spacebar -> if (!repeated) actions.toggleEditorPlayback()
        Key.K -> if (!repeated) actions.tapEditorKill()
        Key.C -> if (!repeated) actions.tapEditorCut()
        Key.DirectionLeft -> actions.nudgeEditor(-1)
        Key.DirectionRight -> actions.nudgeEditor(1)
        Key.Delete, Key.Backspace -> e.selected?.let { if (e.step == EditorStep.KILLS) actions.removeEditorMark(it) else actions.removeEditorClip(it) } ?: return false
        Key.Escape -> if (e.selected != null) actions.selectEditor(null) else return false
        else -> return false
    }
    return true
}

// =============================================================================================================== barres

@Composable
private fun EditorHeader(e: MusicEditorUi, view: PlanView?, actions: UiActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Segments(
            listOf(EditorStep.KILLS to tr("ui.flow.sub.marks"), EditorStep.CLIPS to tr("ui.flow.sub.clips")), e.step,
        ) { if (it == EditorStep.CLIPS) actions.placeEditorClips() else actions.backEditorToKills() }
        Text(
            view?.let { tr("ui.musicEditor.subtitleSong", "music" to it.music, "bpm" to I18n.fixed(it.bpm, 1)) }.orEmpty(),
            style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        FlatButton(tr("ui.musicEditor.undo"), enabled = e.canUndo, onClick = actions::undoEditor)
        FlatButton(tr("ui.musicEditor.redo"), enabled = e.canRedo, onClick = actions::redoEditor)
        if (e.step == EditorStep.KILLS) FlatButton(tr("ui.musicEditor.reset"), enabled = e.intents != null && e.intents != e.proposal, onClick = actions::resetEditorAuto)
    }
}

/** Écouter, taper un kill ou une coupe, vitesse, calage, zoom. */
@Composable
private fun ListenBar(e: MusicEditorUi, plan: MontagePlanState, actions: UiActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FlatButton(tr(if (e.playing) "ui.musicEditor.pause" else "ui.musicEditor.play"), key = tr("ui.key.space"), filled = true, onClick = actions::toggleEditorPlayback)
        if (e.step == EditorStep.KILLS) {
            FlatButton(tr("ui.musicEditor.tapKill"), key = "K", color = Palette.accent, onClick = actions::tapEditorKill)
            FlatButton(tr("ui.musicEditor.tapCut"), key = "C", onClick = actions::tapEditorCut)
        }
        if (plan.loading) Busy(tr("ui.plan.replanning", "percent" to I18n.percent(plan.fraction)))
        else plan.took?.takeIf { it >= PLAN_NOTICE }?.let {
            Text(tr("ui.plan.ready", "elapsed" to it), style = MaterialTheme.typography.bodySmall, color = Palette.cyan)
        }
        Spacer(Modifier.weight(1f))
        Text(tr("ui.musicEditor.speed"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        Segments(listOf(0.5, 0.75, 1.0).map { it to I18n.percent(it) }, e.speed) { actions.setEditorSpeed(it) }
        Text(tr("ui.musicEditor.snapTo"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        Segments(
            listOf(EditorSnap.DRUMS to tr("ui.musicEditor.snap.drums"), EditorSnap.BEAT to tr("ui.musicEditor.snap.beat"), EditorSnap.HALF to "½", EditorSnap.QUARTER to "¼", EditorSnap.FREE to tr("ui.musicEditor.snap.free")), e.snap,
        ) { actions.setEditorSnap(it.name) }
        FlatButton("−", description = tr("ui.musicEditor.zoomOut")) { actions.zoomEditor(1.4) }
        FlatButton("+", description = tr("ui.musicEditor.zoomIn")) { actions.zoomEditor(1 / 1.4) }
    }
}

@Composable
private fun <T> Segments(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.clip(shape).background(Palette.surface).border(BorderStroke(1.dp, Palette.outline), shape)) {
        options.forEach { (value, label) ->
            val on = value == selected
            Text(
                label, style = MaterialTheme.typography.labelLarge, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                color = if (on) Palette.text else Palette.textMuted,
                modifier = Modifier.background(if (on) Palette.outline else Color.Transparent).clickable(enabled = !on) { onPick(value) }.padding(horizontal = 11.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun FlatButton(label: String, key: String? = null, enabled: Boolean = true, filled: Boolean = false, color: Color = Palette.text, description: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        Modifier.alpha(if (enabled) 1f else 0.4f).clip(shape).background(if (filled) Palette.accent else Palette.surface)
            .border(BorderStroke(1.dp, if (filled || color == Palette.accent) Palette.accent else Palette.outline), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = if (filled) FontWeight.Bold else FontWeight.Medium, color = if (filled) Palette.onAccent else color, maxLines = 1)
        key?.let { KeyCap(it) }
    }
}

@Composable
private fun KeyCap(text: String) = Text(
    text, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold, color = Palette.text, maxLines = 1,
    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Palette.surfaceHigh).border(1.dp, Palette.outline, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
)

@Composable
private fun BottomBar(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Palette.surface).heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), content = content,
    )
}

@Composable
private fun RowScope.Facts(title: String, detail: String) = Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
    Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Barre du bas de 3a : le repère ou la plage choisis, sinon le compte, les repères en trop et les gestes. */
@Composable
private fun MarkBar(e: MusicEditorUi, actions: UiActions) {
    val intents = e.intents ?: MusicIntents(emptyList())
    val mark = intents.marks.firstOrNull { it.id == MusicEditorController.markId(e.selected) }
    val range = MusicEditorController.showcaseIndex(e.selected)?.let { intents.showcases.getOrNull(it) }
    BottomBar {
        when {
            mark != null && mark.kind.takesKill -> {
                val number = intents.killMarks.indexOfFirst { it.id == mark.id } + 1
                Facts(tr(if (mark.kind == IntentKind.MULTI) "ui.musicEditor.kind.multi" else "ui.musicEditor.kind.kill") + " $number", DropTime.format(mark.at))
                FlatButton(tr("ui.musicEditor.listen")) { actions.listenEditorAround(mark.at.s()) }
                val slow = MusicEditorController.slowsOf(intents, mark).isNotEmpty()
                FlatButton(tr(if (slow) "ui.musicEditor.slowOff" else "ui.musicEditor.slowOn")) { actions.toggleEditorOption(e.selected!!) }
                FlatButton(tr("ui.musicEditor.remove"), color = Palette.danger) { actions.removeEditorMark(e.selected!!) }
            }
            mark != null -> {
                val transition = MusicEditorController.cutItems(intents).any { c -> c.transition && c.marks.any { it.id == mark.id } }
                Facts(tr(if (transition) "ui.musicEditor.kind.transition" else "ui.musicEditor.kind.cut"), DropTime.format(mark.at))
                FlatButton(tr("ui.musicEditor.listen")) { actions.listenEditorAround(mark.at.s()) }
                FlatButton(tr(if (transition) "ui.musicEditor.toCut" else "ui.musicEditor.toTransition")) { actions.toggleEditorOption(e.selected!!) }
                FlatButton(tr("ui.musicEditor.remove"), color = Palette.danger) { actions.removeEditorMark(e.selected!!) }
            }
            range != null -> {
                val pieces = remember(intents, range, e.groups) { e.shownPieces(range) }
                val note = when (pieces) {
                    emptyList<Pair<Duration, Duration>>() -> "ui.musicEditor.showcaseLost"
                    listOf(range.start to range.end) -> null
                    else -> "ui.musicEditor.showcaseTrimmed"
                }
                if (note != null) {
                    Text(tr("ui.musicEditor.showcaseLabel"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(tr(note), style = MaterialTheme.typography.bodySmall, color = WARN_COLOR, modifier = Modifier.weight(1f))
                } else Facts(tr("ui.musicEditor.showcaseLabel"), tr("ui.musicEditor.showcaseRange", "from" to DropTime.format(range.start), "to" to DropTime.format(range.end)))
                FlatButton(tr("ui.musicEditor.remove"), color = Palette.danger) { actions.removeEditorMark(e.selected!!) }
            }
            else -> {
                val extras = remember(intents, e.groups, e.dropAt) { e.extraMarks().size }
                if (extras > 0) {
                    Text(tr("ui.musicEditor.extrasTitle", "marks" to intents.killMarks.size, "kills" to e.groups.size), style = MaterialTheme.typography.titleSmall, color = WARN_COLOR)
                    Text(
                        tr(if (intents.extras == ExtraMarks.SHOWCASE) "ui.musicEditor.extrasShowcase" else "ui.musicEditor.extrasEmpty", "count" to extras),
                        style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, modifier = Modifier.weight(1f),
                    )
                    Segments(listOf(ExtraMarks.SHOWCASE to tr("ui.musicEditor.extras.showcase"), ExtraMarks.EMPTY to tr("ui.musicEditor.extras.empty")), intents.extras) { actions.setEditorExtras(it.name) }
                } else {
                    Text(tr("ui.musicEditor.killsPlaced", "marks" to intents.killMarks.size, "kills" to e.groups.size), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    if (!LostShowcases(e)) {
                        Gesture("ui.musicEditor.help.add")
                        Gesture("ui.musicEditor.help.remove")
                        Gesture("ui.musicEditor.help.wheel")
                        KeyCap(tr("ui.key.ctrl"))
                        Gesture("ui.musicEditor.help.zoom")
                    }
                }
            }
        }
    }
}

/** Prévient des plages sans kill qui n'apparaîtront pas ; vrai s'il y en a. */
@Composable
private fun LostShowcases(e: MusicEditorUi): Boolean {
    val lost = remember(e.intents, e.groups) { e.lostShowcases().size }
    if (lost > 0) Text(tr("ui.musicEditor.showcasesLost", "count" to lost), style = MaterialTheme.typography.bodySmall, color = WARN_COLOR)
    return lost > 0
}

@Composable
private fun Gesture(key: String) = Text(tr(key), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1)

/** Barre du bas de 3b : le plan choisi et ses actions, sinon l'aide. */
@Composable
private fun ClipBar(e: MusicEditorUi, v: PlanView, constraints: MontageConstraints, actions: UiActions) {
    val chosen = e.selected?.let { s -> v.clips.firstOrNull { c -> c.group?.key == s || c.kills.any { it.ref.toString() == s } } }
    val g = chosen?.group
    BottomBar {
        if (chosen == null || g == null) {
            Text(tr("ui.musicEditor.clipsHintIntents"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, modifier = Modifier.weight(1f))
            LostShowcases(e)
            return@BottomBar
        }
        val at = v.musicStart + (chosen.kills.lastOrNull()?.at ?: chosen.start)
        val number = v.clips.filter { it.group != null }.indexOf(chosen) + 1
        val byHand = (constraints.intents?.fixed?.values.orEmpty() + constraints.pins.keys).any { r -> g.refs.any { it.toString() == r.toString() } }
        Facts(
            tr("ui.musicEditor.selected", "kill" to "${tr("ui.musicEditor.kind.kill")} $number (${KillRef.clock(g.kills.last())})", "time" to DropTime.format(at)),
            tr(if (byHand) "ui.musicEditor.selectedPinned" else "ui.musicEditor.selectedAuto", "from" to DropTime.format(v.musicStart + chosen.start), "to" to DropTime.format(v.musicStart + chosen.end)),
        )
        FlatButton(tr("ui.musicEditor.listen")) { actions.listenEditorAround(at.s()) }
        chosen.kills.lastOrNull()?.let { k -> FlatButton(tr("ui.musicEditor.passage3b")) { actions.openKillTiming(k.ref.toString()) } }
        FlatButton(tr("ui.musicEditor.removeKill")) { actions.removeEditorMark(g.key) }
        FlatButton(tr("ui.musicEditor.removeClip"), color = Palette.danger) { actions.removeEditorClip(g.key) }
    }
}

// =============================================================================================================== morceau entier

/**
 * Le morceau entier : sections, onde, plages, kills, et le cadre de ce que montre la frise. Cliquer ou glisser : y aller.
 * L'onde est dessinée une fois par taille ; seuls le cadre et la tête de lecture suivent l'écoute.
 */
@Composable
private fun WholeSong(e: MusicEditorUi, v: PlanView, head: () -> Double, actions: UiActions, onHead: (Double) -> Unit) {
    val total = e.duration.s().coerceAtLeast(0.001)
    val now by rememberUpdatedState(e)
    Canvas(
        Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(8.dp)).testTag("whole-song")
            .pointerInput(total) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val resume = now.playing
                    if (resume) actions.stopEditorPlayback()
                    var at = (down.position.x / size.width * total).coerceIn(0.0, total)
                    onHead(at)
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        at = (change.position.x / size.width * total).coerceIn(0.0, total)
                        onHead(at)
                        change.consume()
                        if (!change.pressed) break
                    }
                    actions.seekEditor(at)
                    if (resume) actions.toggleEditorPlayback()
                }
            }
            .drawWithCache {
                val columns = WaveColumns(e.wave, 0.0, total, size.width.toInt().coerceAtLeast(1))
                onDrawBehind {
                    drawRect(Palette.surface)
                    e.sections.forEach { s -> drawRect(sectionTint(s.kind), Offset((s.start.s() / total * size.width).toFloat(), 0f), Size(((s.end - s.start).s() / total * size.width).toFloat(), 5.dp.toPx())) }
                    drawWave(columns, 0f, 7.dp.toPx(), size.height - 18.dp.toPx())
                }
            },
    ) {
        fun x(t: Double) = (t / total * size.width).toFloat()
        val d = density
        if (e.step == EditorStep.KILLS) {
            val i = e.intents
            i?.showcases?.forEach { r -> drawRect(SHOWCASE_COLOR, Offset(x(r.start.s()), size.height - 9 * d), Size(x((r.end - r.start).s()), 6 * d)) }
            i?.marks?.forEach { m -> if (m.kind.takesKill) drawRect(if (m.byHand) Palette.accent else Palette.accent.copy(alpha = 0.55f), Offset(x(m.at.s()) - d, size.height - 10 * d), Size(2 * d, 8 * d)) }
        } else {
            drawRect(Palette.accent.copy(alpha = 0.2f), Offset(x(v.musicStart.s()), 5 * d), Size(x(v.duration.s()), size.height))
            v.clips.forEach { c -> c.kills.forEach { k -> drawRect(Palette.accent, Offset(x((v.musicStart + k.at).s()) - d, size.height - 10 * d), Size(2 * d, 8 * d)) } }
        }
        val at = head()
        val span = e.span.s()
        val a = x((at - span * TimelineGeometry.HEAD).coerceAtLeast(0.0))
        val b = x((at + span * (1 - TimelineGeometry.HEAD)).coerceAtMost(total))
        drawRect(Palette.text.copy(alpha = 0.10f), Offset(a, 0f), Size(b - a, size.height))
        drawRect(Palette.text, Offset(a + d, d), Size((b - a - 2 * d).coerceAtLeast(2 * d), size.height - 2 * d), style = Stroke(1.5f * d))
        drawRect(Palette.text, Offset(x(at) - d, 0f), Size(2 * d, size.height))
    }
}

/**
 * Hauteurs de l'onde par colonne d'un px, entre [from] et [from] + [span] secondes. Les colonnes sont attachées au
 * morceau, pas à l'écran : sinon l'onde scintille quand elle défile. [shift] : décalage de la première, en px.
 */
private class WaveColumns(wave: SongWave, from: Double, span: Double, width: Int) {
    val low: FloatArray
    val high: FloatArray
    val shift: Float

    init {
        val perPx = span / width
        val first = floor(from / perPx).toLong()
        shift = ((first * perPx - from) / perPx).toFloat()
        val n = width + 2
        low = FloatArray(n)
        high = FloatArray(n)
        for (c in 0 until n) {
            val a = floor((first + c) * perPx * wave.perSecond).toInt()
            val b = maxOf(a + 1, floor((first + c + 1) * perPx * wave.perSecond).toInt())
            for (i in maxOf(0, a) until minOf(wave.low.size, b)) {
                low[c] = maxOf(low[c], wave.low[i])
                high[c] = maxOf(high[c], wave.high[i])
            }
        }
    }
}

/**
 * L'onde en deux passes (graves, puis le reste par-dessus), chacune un seul ruban de triangles. En lignes d'un px lissées,
 * Skia les refaisait une à une à chaque image : un cœur et demi de processeur pendant l'écoute (mesuré le 28/12).
 */
private fun DrawScope.drawWave(c: WaveColumns, x: Float, top: Float, height: Float) {
    if (height <= 0f) return
    val middle = top + height / 2
    drawIntoCanvas { canvas ->
        for ((values, color, share) in listOf(Triple(c.low, WAVE_LOW, 1f), Triple(c.high, WAVE_HIGH, 0.55f))) {
            val points = FloatArray(values.size * 4)
            for (i in values.indices) {
                val h = maxOf(0.5f, values[i] * share * height / 2)
                val px = x + i + c.shift + 0.5f
                points[i * 4] = px
                points[i * 4 + 1] = middle - h
                points[i * 4 + 2] = px
                points[i * 4 + 3] = middle + h
            }
            org.jetbrains.skia.Paint().use { p ->
                p.color = color.toArgb()
                canvas.nativeCanvas.drawVertices(org.jetbrains.skia.VertexMode.TRIANGLE_STRIP, points, null, null, null, org.jetbrains.skia.BlendMode.DST, p)
            }
        }
    }
}

internal fun sectionTint(kind: SectionKind): Color = when (kind) {
    SectionKind.DROP -> Color(0xFFA8471B)
    SectionKind.BUILD_UP -> Color(0xFF8A6A1C)
    SectionKind.BREAKDOWN -> Color(0xFF5B4783)
    SectionKind.INTRO, SectionKind.OUTRO -> Color(0xFF4A5568)
    else -> Color(0xFF33557A)
}

private fun sectionKey(kind: SectionKind): String = when (kind) {
    SectionKind.INTRO -> "ui.musicEditor.section.intro"
    SectionKind.BUILD_UP -> "ui.musicEditor.section.buildUp"
    SectionKind.DROP -> "ui.musicEditor.section.drop"
    SectionKind.BREAKDOWN -> "ui.musicEditor.section.breakdown"
    SectionKind.OUTRO -> "ui.musicEditor.section.outro"
    else -> "ui.musicEditor.section.body"
}

// =============================================================================================================== frise

/** Textes de la frise, traduits une fois par composition (le dessin n'est pas un composable). */
private class TimelineTexts(val sections: Map<SectionKind, String>, val kills: String, val cuts: String, val showcase: String, val cut: String, val transition: String, val slow: String, val multi: String, val noKill: String, val tooClose: String)

/**
 * La frise : tout est dessiné sur une toile, avec une seule boucle de gestes. Avant le 28/12, chaque repère était deux
 * composables replacés à chaque mouvement de la tête de lecture : 100 repères, 25 fois par seconde, d'où les à-coups.
 * [head] n'est lu que dans le dessin : l'écoute ne recompose rien.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Timeline(
    e: MusicEditorUi, v: PlanView, constraints: MontageConstraints, thumbnails: Map<String, java.nio.file.Path>, planning: Boolean,
    head: () -> Double, onHead: (Double) -> Unit, tray: LiveDrag?, actions: UiActions, onFocus: () -> Unit,
) {
    val editor by rememberUpdatedState(e)
    val plan by rememberUpdatedState(v)
    var drag by remember { mutableStateOf<LiveDrag?>(null) }
    var hover by remember { mutableStateOf<Offset?>(null) }
    var hoverFree by remember { mutableStateOf(false) }
    var icon by remember { mutableStateOf(PointerIcon.Default) }
    var wheel by remember { mutableStateOf(0f) }
    val measurer = rememberTextMeasurer(cacheSize = 256)
    val texts = TimelineTexts(
        SectionKind.entries.associateWith { tr(sectionKey(it)) }, tr("ui.musicEditor.lane.kills"), tr("ui.musicEditor.lane.cuts"), tr("ui.musicEditor.showcaseLabel"),
        tr("ui.musicEditor.kind.cut"), tr("ui.musicEditor.kind.transition"), tr("ui.musicEditor.kind.slow"), tr("ui.musicEditor.kind.multi"), tr("ui.musicEditor.noKill"), tr("ui.musicEditor.tooClose"),
    )
    val extras = remember(e.intents, e.groups, e.dropAt) { e.extraMarks().map { it.id }.toSet() }
    val slows = remember(e.intents) { e.intents?.let { i -> i.killMarks.filter { MusicEditorController.slowsOf(i, it).isNotEmpty() }.map { it.id }.toSet() }.orEmpty() }
    val images = if (e.step != EditorStep.CLIPS) emptyMap() else (v.clips.mapNotNull { it.group?.key } + listOfNotNull(tray?.key)).distinct()
        .associateWith { k -> key(k) { rememberImage(thumbnails[k]) } }
    Canvas(
        Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(Palette.surface).alpha(if (planning && e.step == EditorStep.CLIPS) 0.6f else 1f).testTag("timeline")
            .pointerHoverIcon(icon)
            .onPointerEvent(PointerEventType.Move) { ev ->
                val p = ev.changes.first().position
                hover = p
                hoverFree = ev.keyboardModifiers.isAltPressed
                val g = TimelineGeometry(size.width.toFloat(), size.height.toFloat(), head(), editor.span.s(), editor.step, density)
                val hit = g.hit(p, editor, plan)
                icon = when {
                    hit?.kind == EditorMove.SHOWCASE_START || hit?.kind == EditorMove.SHOWCASE_END -> RESIZE
                    hit != null || g.plusAt(p, plan) != null || g.lane(p.y) != Lane.CLIPS -> PointerIcon.Hand
                    else -> PointerIcon.Default
                }
            }
            .onPointerEvent(PointerEventType.Exit) { hover = null }
            .onPointerEvent(PointerEventType.Scroll) { ev ->
                val dy = ev.changes.first().scrollDelta.let { if (it.y != 0f) it.y else it.x }
                if (ev.keyboardModifiers.isCtrlPressed) return@onPointerEvent actions.zoomEditor(if (dy > 0) 1.2 else 1 / 1.2)
                // Un pavé tactile envoie des fractions de cran : on avance d'un temps par cran entier.
                wheel += dy
                val notches = wheel.toInt()
                if (notches == 0) return@onPointerEvent
                wheel -= notches
                actions.stepEditorBeats(notches * if (ev.keyboardModifiers.isShiftPressed) 4 else 1)
            }
            // Clic droit à part : sur ordinateur, awaitFirstDown n'écoute que le bouton principal.
            .onPointerEvent(PointerEventType.Press) { ev ->
                if (!ev.buttons.isSecondaryPressed || ev.buttons.isPrimaryPressed) return@onPointerEvent
                onFocus()
                val g = TimelineGeometry(size.width.toFloat(), size.height.toFloat(), head(), editor.span.s(), editor.step, density)
                val hit = g.hit(ev.changes.first().position, editor, plan) ?: return@onPointerEvent
                val key = hit.key ?: return@onPointerEvent
                when (hit.kind) {
                    EditorMove.MARK -> actions.removeEditorMark(MusicEditorController.markKey(key.toInt()))
                    EditorMove.SHOWCASE, EditorMove.SHOWCASE_START, EditorMove.SHOWCASE_END -> actions.removeEditorMark(MusicEditorController.showcaseKey(key.toInt()))
                    EditorMove.KILL -> actions.removeEditorClip(key)
                    else -> {}
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    onFocus()
                    fun geometry() = TimelineGeometry(size.width.toFloat(), size.height.toFloat(), head(), editor.span.s(), editor.step, density)
                    val g = geometry()
                    val start = down.position
                    val hit = g.hit(start, editor, plan)
                    val lane = g.lane(start.y)
                    val began = g.time(start.x)
                    val headAt = head()
                    var moved = false
                    var last = start
                    var free = currentEvent.keyboardModifiers.isAltPressed
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        last = change.position
                        free = event.keyboardModifiers.isAltPressed
                        if (!change.pressed) break
                        if (!moved && (last - start).getDistance() > 4 * density) moved = true
                        if (!moved) continue
                        change.consume()
                        // Déplacement depuis le départ, à l'échelle de la frise : la vue peut défiler dessous pendant l'écoute.
                        val shift = (last.x - start.x) / size.width * editor.span.s()
                        when {
                            hit != null -> {
                                // 3b : au-dessus d'un autre plan, c'est un échange ; sinon le kill suit la souris.
                                val over = if (hit.kind == EditorMove.KILL) geometry().hit(last, editor, plan)?.takeIf { it.key != hit.key } else null
                                drag = LiveDrag(hit.kind, hit.key, over?.at ?: (hit.at + shift), last, free || over != null, over = over?.key)
                            }
                            lane == Lane.SHOWCASE -> drag = LiveDrag(null, null, geometry().time(last.x), last, free, from = began)
                            !editor.playing -> onHead((headAt - shift).coerceIn(0.0, editor.duration.s()))
                        }
                    }
                    val done = drag
                    drag = null
                    when {
                        moved && hit != null -> done?.let { actions.moveEditor(it.kind!!.name, it.key, it.at, it.free) }
                        moved && lane == Lane.SHOWCASE -> done?.let { actions.addEditorShowcase(it.from, it.at, it.free) }
                        moved -> if (!editor.playing) actions.seekEditor(head())
                        g.plusAt(start, plan) != null -> g.plusAt(start, plan)!!.s().let { actions.addEditorShowcase(it, it, true) }
                        hit != null -> actions.selectEditor(
                            when (hit.kind) {
                                EditorMove.MARK -> MusicEditorController.markKey(hit.key!!.toInt())
                                EditorMove.KILL -> hit.key
                                EditorMove.DROP -> null
                                else -> MusicEditorController.showcaseKey(hit.key!!.toInt())
                            },
                        )
                        lane == Lane.KILLS -> actions.addEditorMark(IntentKind.KILL.name, began, free)
                        lane == Lane.CUTS -> actions.addEditorMark(IntentKind.CUT.name, began, free)
                        lane == Lane.SHOWCASE -> actions.addEditorShowcase(began, began, free)
                        editor.selected != null && lane == Lane.CLIPS -> actions.selectEditor(null)
                        else -> actions.seekEditor(began)
                    }
                }
            },
    ) {
        val g = TimelineGeometry(size.width, size.height, head(), e.span.s(), e.step, density)
        val live = tray ?: drag
        drawSong(g, e, live, measurer, texts)
        if (e.step == EditorStep.KILLS) drawMarks(g, e, live, if (live == null) hover else null, hoverFree, extras, slows, measurer, texts)
        else drawClips(g, e, v, constraints, live, if (live == null) hover else null, images, measurer, texts)
        // La tête de lecture, par-dessus tout.
        val x = size.width * TimelineGeometry.HEAD
        drawRect(Palette.text, Offset(x - density, 0f), Size(2 * density, size.height))
        drawPath(Path().apply { moveTo(x - 7 * density, 0f); lineTo(x + 7 * density, 0f); lineTo(x, 10 * density); close() }, Palette.text)
    }
}

private val RESIZE = PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR))
private val SMALL = TextStyle(fontSize = 12.sp)
private val STRONG = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold)

/** Texte dont [y] est le milieu ; [center] : centré sur [x], sinon à sa droite. Rend sa largeur. */
private fun DrawScope.text(measurer: TextMeasurer, text: String, x: Float, y: Float, color: Color, style: TextStyle = SMALL, center: Boolean = false): Float {
    val layout = measurer.measure(text, style, maxLines = 1, softWrap = false)
    drawText(layout, color, Offset(if (center) x - layout.size.width / 2f else x, y - layout.size.height / 2f))
    return layout.size.width.toFloat()
}

/** Règle, sections, mesures, onde, prise en cours, drop. */
private fun DrawScope.drawSong(g: TimelineGeometry, e: MusicEditorUi, live: LiveDrag?, measurer: TextMeasurer, texts: TimelineTexts) {
    val d = density
    e.sections.forEach { s ->
        val a = g.x(s.start).coerceAtLeast(0f)
        val b = g.x(s.end).coerceAtMost(size.width)
        if (b <= a) return@forEach
        drawRect(sectionTint(s.kind), Offset(a, g.ruler), Size(b - a, g.top - g.ruler - 2 * d))
        clipRect(a, 0f, b, size.height) { text(measurer, texts.sections.getValue(s.kind), a + 7 * d, (g.ruler + g.top) / 2 - d, Color.White, STRONG) }
    }
    // Secondes de la règle, aussi serrées que la place le permet.
    val perSecond = size.width / g.span
    val every = listOf(1, 2, 5, 10, 15, 30, 60).firstOrNull { it * perSecond >= 64 * d } ?: 60
    var t = ceil(g.time(0f) / every).toInt().coerceAtLeast(0) * every
    while (t <= g.time(size.width) && t <= e.duration.s()) {
        text(measurer, "%d:%02d".format(t / 60, t % 60), g.x(t.toDouble()), g.ruler / 2, Palette.textMuted, center = true)
        t += every
    }
    if (e.beats.size > 1) {
        val beatPx = (e.beats[1] - e.beats[0]).s() * perSecond
        val from = e.beats.binarySearch((g.time(0f) * 1e6).toLong().coerceAtLeast(0).microseconds).let { if (it >= 0) it else -it - 1 }
        for (i in from until e.beats.size) {
            val x = g.x(e.beats[i])
            if (x > size.width) break
            if (beatPx < 6 * d && i % 4 != 0) continue
            drawRect(Palette.text.copy(alpha = if (i % 4 == 0) 0.14f else 0.07f), Offset(x, g.top), Size(1f, size.height - g.top))
        }
    }
    val wave = g.bounds(Lane.WAVE)
    drawWave(WaveColumns(e.wave, g.time(0f), g.span, size.width.toInt().coerceAtLeast(1)), 0f, wave.start + 8 * d, wave.endInclusive - wave.start - 16 * d)
    // Seule la prise des coupes est teintée : elle remplace ce qu'elle recouvre, les kills tapés s'ajoutent.
    e.cutTake?.let { take ->
        val a = g.x(take.from)
        val lane = g.bounds(Lane.CUTS)
        drawRect(Palette.text.copy(alpha = 0.14f), Offset(a, lane.start), Size((maxOf(g.x(take.to), size.width * TimelineGeometry.HEAD) - a).coerceAtLeast(0f), lane.endInclusive - lane.start))
    }
    e.dropAt?.let { stored ->
        val at = live?.takeIf { it.kind == EditorMove.DROP }?.let { if (it.free) it.at else e.gridAt((it.at * 1e6).toLong().microseconds, 1).s() } ?: stored.s()
        val x = g.x(at)
        drawRect(Palette.accent, Offset(x - 1.5f * d, g.ruler), Size(3 * d, size.height - g.ruler))
        drawRect(Palette.accent, Offset(x, g.top), Size(TimelineGeometry.FLAG_W * d, TimelineGeometry.FLAG_H * d))
        text(measurer, texts.sections.getValue(SectionKind.DROP).uppercase(), x + TimelineGeometry.FLAG_W * d / 2, g.top + TimelineGeometry.FLAG_H * d / 2, Palette.onAccent, STRONG, center = true)
    }
}

/** 3a : les kills, les coupes, les plages sans kill, et le fantôme de ce qu'un clic poserait. */
private fun DrawScope.drawMarks(
    g: TimelineGeometry, e: MusicEditorUi, live: LiveDrag?, hover: Offset?, hoverFree: Boolean, extras: Set<Int>, slows: Set<Int>, measurer: TextMeasurer, texts: TimelineTexts,
) {
    val d = density
    val intents = e.intents ?: return
    fun dragged(m: IntentMark): Duration? = live?.takeIf { it.kind == EditorMove.MARK && it.key == "${m.id}" }
        ?.let { e.placed(m.kind, (it.at * 1e6).toLong().coerceAtLeast(0).microseconds, it.free) }
    for ((lane, name) in listOf(Lane.KILLS to texts.kills, Lane.CUTS to texts.cuts, Lane.SHOWCASE to texts.showcase)) {
        val b = g.bounds(lane)
        drawRect(Palette.text.copy(alpha = if (lane == Lane.CUTS) 0.045f else 0.02f), Offset(0f, b.start), Size(size.width, b.endInclusive - b.start))
        text(measurer, name, 6 * d, b.start + 10 * d, Palette.textMuted)
    }
    // Plages sans kill, avec celle qu'on est en train de tracer ou de déplacer.
    val lane = g.bounds(Lane.SHOWCASE)
    val taken = intents.killMarks.filter { it.id !in extras }.map { dragged(it) ?: it.at }
    fun range(r: IntentRange, selected: Boolean, alpha: Float) {
        val a = g.x(r.start)
        val w = g.x(r.end) - a
        if (a > size.width || a + w < 0) return
        val top = lane.start + 5 * d
        val h = lane.endInclusive - lane.start - 10 * d
        // En plein, ce qui restera autour des kills ; en pâle, ce qu'ils prendront ; en pointillés, la plage perdue.
        val pieces = e.shownPieces(r, taken)
        val lost = pieces.isEmpty()
        val color = if (lost) WARN_COLOR else SHOWCASE_COLOR
        drawRect(color.copy(alpha = 0.07f), Offset(a, top), Size(w, h))
        pieces.forEach { (from, to) -> drawRect(color.copy(alpha = alpha), Offset(g.x(from), top), Size(g.x(to) - g.x(from), h)) }
        if (lost) drawRect(color, Offset(a, top), Size(w, h), style = Stroke(1.5f * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6 * d, 4 * d))))
        drawRect(color, Offset(a, top), Size(4 * d, h))
        drawRect(color, Offset(a + w - 4 * d, top), Size(4 * d, h))
        clipRect(a, top, a + w, top + h) { text(measurer, if (lost) texts.tooClose else texts.noKill, a.coerceAtLeast(0f) + 12 * d, g.middle(Lane.SHOWCASE), color, STRONG) }
        if (selected) drawRect(Palette.text, Offset(a, top), Size(w, h), style = Stroke(2 * d))
    }
    intents.showcases.forEachIndexed { i, r ->
        val moving = live?.takeIf { it.key == "$i" && it.kind in setOf(EditorMove.SHOWCASE, EditorMove.SHOWCASE_START, EditorMove.SHOWCASE_END) }
        val shown = moving?.let { MusicEditorController.movedRange(e, r, it.kind!!, (it.at * 1e6).toLong().coerceAtLeast(0).microseconds, it.free) } ?: r
        range(shown, e.selected == MusicEditorController.showcaseKey(i), if (r.byHand) 0.28f else 0.16f)
        // L'instant visé : ces bords ne sont plus sur les temps, il faut le voir.
        moving?.let { (if (it.kind == EditorMove.SHOWCASE_END) shown.end else shown.start).let { at -> chip(measurer, DropTime.format(at), g.x(at), g.top + 14 * d) } }
    }
    if (live != null && live.kind == null) {
        fun at(s: Double) = e.loose((s * 1e6).toLong().coerceAtLeast(0).microseconds, live.free)
        range(IntentRange(at(minOf(live.from, live.at)), at(maxOf(live.from, live.at))), false, 0.34f)
    }
    // Coupes et transitions : un trait jusqu'à l'onde, une étiquette sur leur ligne.
    val cuts = g.bounds(Lane.CUTS)
    MusicEditorController.cutItems(intents).forEach { c ->
        val at = c.marks.firstNotNullOfOrNull(::dragged) ?: c.at
        val x = g.x(at)
        if (x < -80 * d || x > size.width + 80 * d) return@forEach
        val color = (if (c.transition) TRANSITION_COLOR else CUT_COLOR)
        val y = g.middle(Lane.CUTS)
        drawRect(color.copy(alpha = if (c.byHand) 1f else 0.6f), Offset(x - d, g.top), Size(2 * d, cuts.endInclusive - g.top))
        val layout = measurer.measure(if (c.transition) texts.transition else texts.cut, STRONG, maxLines = 1, softWrap = false)
        val w = layout.size.width + 16 * d
        val box = Offset(x - w / 2, y - 11 * d)
        drawRoundRect(color, box, Size(w, 22 * d), CornerRadius(5 * d))
        if (c.marks.any { e.selected == MusicEditorController.markKey(it.id) }) drawRoundRect(Palette.cyan, box, Size(w, 22 * d), CornerRadius(5 * d), style = Stroke(3 * d))
        drawText(layout, if (c.transition) ON_LIGHT else Palette.background, Offset(x - layout.size.width / 2f, y - layout.size.height / 2f))
    }
    // Kills : pastilles numérotées, plus petites quand elles se serrent (vue éloignée).
    val wave = g.bounds(Lane.WAVE)
    val y = g.bounds(Lane.KILLS).let { it.start + (it.endInclusive - it.start) * 0.5f }
    val kills = intents.killMarks
    val places = kills.map { g.x(dragged(it) ?: it.at) }
    kills.forEachIndexed { i, m ->
        val x = places[i]
        if (x < -20 * d || x > size.width + 20 * d) return@forEachIndexed
        val gap = minOf(if (i > 0) abs(x - places[i - 1]) else Float.MAX_VALUE, if (i < places.lastIndex) abs(places[i + 1] - x) else Float.MAX_VALUE)
        val r = (gap / 2 - d).coerceIn(4 * d, 15 * d)
        val selected = e.selected == MusicEditorController.markKey(m.id)
        drawRect(Palette.accent.copy(alpha = 0.45f), Offset(x - 0.75f * d, wave.start), Size(1.5f * d, y - r - wave.start))
        pill(x, y, if (selected) r + 2 * d else r, m.byHand, selected)
        if (r >= 9 * d) text(measurer, "${i + 1}", x, y, if (m.byHand) Palette.onAccent else AUTO_TEXT, if (r >= 13 * d) STRONG.copy(fontSize = 13.sp) else STRONG.copy(fontSize = 10.sp), center = true)
        if (m.id in extras) drawCircle(WARN_COLOR, r + 4 * d, Offset(x, y), style = Stroke(1.5f * d, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * d, 3 * d))))
        val notes = listOfNotNull(texts.multi.takeIf { m.kind == IntentKind.MULTI }, texts.slow.takeIf { m.id in slows })
        if (gap > 60 * d) notes.forEachIndexed { n, note -> text(measurer, note, x, y + r + (10 + 13 * n) * d, if (note == texts.slow) Palette.cyan else AUTO_TEXT, STRONG.copy(fontSize = 11.sp), center = true) }
        else if (m.id in slows) drawCircle(Palette.cyan, 2.5f * d, Offset(x, y + r + 5 * d))
    }
    live?.takeIf { it.kind == EditorMove.MARK }?.let { l ->
        val m = intents.marks.firstOrNull { "${it.id}" == l.key } ?: return@let
        chip(measurer, DropTime.format(dragged(m)!!), g.x(dragged(m)!!), g.top + 14 * d)
    }
    if (hover != null && g.hit(hover, e, null) == null) {
        val at = (g.time(hover.x) * 1e6).toLong().coerceAtLeast(0).microseconds
        when (g.lane(hover.y)) {
            Lane.KILLS -> g.x(e.snapped(at, hoverFree)).let { x -> pill(x, y, 15 * d, byHand = true, selected = false, alpha = 0.45f); text(measurer, "+", x, y, Palette.onAccent, STRONG, center = true) }
            Lane.CUTS -> g.x(e.loose(at, hoverFree)).let { x -> drawRect(CUT_COLOR.copy(alpha = 0.45f), Offset(x - d, cuts.start + 4 * d), Size(2 * d, cuts.endInclusive - cuts.start - 8 * d)) }
            else -> {}
        }
    }
}

private fun DrawScope.pill(x: Float, y: Float, r: Float, byHand: Boolean, selected: Boolean, alpha: Float = 1f) {
    drawCircle(if (byHand) Palette.accent else AUTO_FILL, r, Offset(x, y), alpha = alpha)
    drawCircle(if (selected) Palette.text else Palette.accent, r, Offset(x, y), alpha = alpha, style = Stroke((if (selected) 3f else 1.5f) * density))
}

/** Étiquette de l'instant visé par un glisser. */
private fun DrawScope.chip(measurer: TextMeasurer, text: String, x: Float, y: Float) {
    val layout = measurer.measure(text, STRONG, maxLines = 1, softWrap = false)
    val left = x + 8 * density
    drawRoundRect(Palette.accent, Offset(left, y - 11 * density), Size(layout.size.width + 14 * density, 22 * density), CornerRadius(5 * density))
    drawText(layout, Palette.onAccent, Offset(left + 7 * density, y - layout.size.height / 2f))
}

/** 3b : les plans sur toute la hauteur, leur image, l'instant de leurs kills ; « + » au survol d'une coupe. */
private fun DrawScope.drawClips(
    g: TimelineGeometry, e: MusicEditorUi, v: PlanView, constraints: MontageConstraints, live: LiveDrag?, hover: Offset?, images: Map<String, ImageBitmap?>, measurer: TextMeasurer, texts: TimelineTexts,
) {
    val d = density
    val lane = g.bounds(Lane.CLIPS)
    // Hors du passage du montage : assombri.
    val a = g.x(v.musicStart).coerceIn(0f, size.width)
    val b = g.x(v.musicStart + v.duration).coerceIn(0f, size.width)
    drawRect(Palette.background.copy(alpha = 0.55f), Offset(0f, g.top), Size(a, lane.start - g.top))
    drawRect(Palette.background.copy(alpha = 0.55f), Offset(b, g.top), Size(size.width - b, lane.start - g.top))
    val top = lane.start + 6 * d
    val h = lane.endInclusive - lane.start - 14 * d
    val fixed = (constraints.intents?.fixed?.values.orEmpty() + constraints.pins.keys).map { it.toString() }.toSet()
    var n = 0
    v.clips.forEach { c ->
        val group = c.group
        if (group != null) n++
        val x = g.x(v.musicStart + c.start) + d
        val w = g.x(v.musicStart + c.end) - x - d
        if (w <= 0 || x > size.width || x + w < 0) return@forEach
        val shape = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(x, top, x + w, top + h), CornerRadius(6 * d))) }
        val selected = group != null && (e.selected == group.key || c.kills.any { it.ref.toString() == e.selected })
        val target = live?.over != null && live.over == group?.key
        val held = live?.kind == EditorMove.KILL && live.key == group?.key
        val left = x.coerceAtLeast(0f)
        drawIntoCanvas { it.save(); it.clipPath(shape) }
        drawRect(if (group == null) SHOWCASE_COLOR.copy(alpha = 0.22f) else Palette.surfaceHigh, Offset(x, top), Size(w, h))
        images[group?.key]?.let { cover(it, x, top, w, h, if (held) 0.3f else 1f) }
        if (group == null) text(measurer, texts.noKill, left + 8 * d, top + h / 2, SHOWCASE_COLOR, STRONG)
        else {
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent), top, top + 56 * d), Offset(x, top), Size(w, 56 * d))
            text(measurer, "$n", left + 8 * d, top + 14 * d, Color.White, STRONG.copy(fontSize = 14.sp))
            text(measurer, KillRef.clock(group.kills.last()), left + 8 * d, top + 32 * d, Color.White.copy(alpha = 0.8f))
            c.kills.forEach { k -> drawRect(Palette.accent, Offset(g.x(v.musicStart + k.at) - 1.5f * d, top), Size(3 * d, h)) }
        }
        drawIntoCanvas { it.restore() }
        val border = when {
            target -> Palette.accent
            selected -> Palette.text
            group != null && group.refs.any { it.toString() in fixed } -> Palette.accent.copy(alpha = 0.6f)
            else -> null
        }
        border?.let { drawPath(shape, it, style = Stroke((if (target || selected) 3f else 1.5f) * d)) }
    }
    if (hover != null) g.plusAt(hover, v)?.let { at ->
        val p = Offset(g.x(at), lane.start + 15 * d)
        drawCircle(SHOWCASE_COLOR, 11 * d, p)
        text(measurer, "+", p.x, p.y, Palette.background, STRONG.copy(fontSize = 15.sp), center = true)
    }
    live?.takeIf { it.kind == EditorMove.KILL }?.let { l ->
        if (l.over == null) {
            val at = e.snapped((l.at * 1e6).toLong().coerceAtLeast(0).microseconds, l.free)
            drawRect(Palette.accent, Offset(g.x(at) - d, g.top), Size(2 * d, size.height - g.top))
            chip(measurer, DropTime.format(at), g.x(at), g.top + 14 * d)
        }
        // La vignette tenue, près du pointeur.
        val box = Offset(l.pointer.x + 10 * d, l.pointer.y - 32 * d)
        drawRect(Color.Black, box, Size(CARD_W * d, CARD_H * d))
        images[l.key]?.let { cover(it, box.x, box.y, CARD_W * d, CARD_H * d, 1f) }
        drawRect(Palette.accent, box, Size(CARD_W * d, CARD_H * d), style = Stroke(2 * d))
    }
}

/** L'image remplit le cadre, centrée et rognée. */
private fun DrawScope.cover(image: ImageBitmap, x: Float, y: Float, w: Float, h: Float, alpha: Float) {
    val scale = maxOf(w / image.width, h / image.height)
    val sw = (w / scale).coerceIn(1f, image.width.toFloat())
    val sh = (h / scale).coerceIn(1f, image.height.toFloat())
    drawImage(
        image, IntOffset(((image.width - sw) / 2).toInt(), ((image.height - sh) / 2).toInt()), IntSize(sw.toInt().coerceAtLeast(1), sh.toInt().coerceAtLeast(1)),
        IntOffset(x.roundToInt(), y.roundToInt()), IntSize(ceil(w).toInt(), ceil(h).toInt()), alpha = alpha,
    )
}

// =============================================================================================================== kills non utilisés (3b)

private const val CARD_W = 112f
private const val CARD_H = 63f

/** Les kills non utilisés, en bande sous la frise : en glisser un sur un plan (il prend sa place) ou à côté (il s'ajoute). */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Tray(v: PlanView, thumbnails: Map<String, java.nio.file.Path>, e: MusicEditorUi, head: () -> Double, track: () -> Rect, actions: UiActions, onDrag: (LiveDrag?) -> Unit) {
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val editor by rememberUpdatedState(e)
    val plan by rememberUpdatedState(v)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            if (v.left.isEmpty()) tr("ui.musicEditor.unusedNone") else tr("ui.musicEditor.unused", "count" to v.left.size),
            style = MaterialTheme.typography.bodySmall, color = Palette.textMuted,
        )
        if (v.left.isEmpty()) return@Column
        LazyRow(
            Modifier.fillMaxWidth().testTag("tray").onPointerEvent(PointerEventType.Scroll) { ev ->
                val delta = ev.changes.first().scrollDelta
                scope.launch { list.scrollBy((delta.y + delta.x) * 80 * density) }
            },
            state = list, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(v.left, key = { it.key }) { g ->
                var bounds by remember { mutableStateOf(Rect.Zero) }
                Box(
                    Modifier.size(CARD_W.dp, CARD_H.dp).clip(RoundedCornerShape(6.dp)).background(Palette.surfaceHigh).pointerHoverIcon(PointerIcon.Hand).testTag("tray-${g.key}")
                        .onGloballyPositioned { bounds = it.boundsInRoot() }
                        .pointerInput(g.key) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                var drag: LiveDrag? = null
                                var moved = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) break
                                    if ((change.position - down.position).getDistance() > 4 * density) moved = true
                                    if (!moved) continue
                                    change.consume()
                                    val area = track()
                                    val p = bounds.topLeft + change.position - area.topLeft
                                    drag = if (p.x < 0 || p.y < 0 || p.x > area.width || p.y > area.height) null else {
                                        val geometry = TimelineGeometry(area.width, area.height, head(), editor.span.s(), editor.step, density)
                                        val over = geometry.hit(p, editor, plan)?.takeIf { it.kind == EditorMove.KILL }
                                        LiveDrag(EditorMove.KILL, g.key, over?.at ?: geometry.time(p.x), p, event.keyboardModifiers.isAltPressed || over != null, over = over?.key)
                                    }
                                    onDrag(drag)
                                }
                                onDrag(null)
                                drag?.let { actions.moveEditor(EditorMove.KILL.name, it.key, it.at, it.free) }
                            }
                        },
                ) {
                    rememberImage(thumbnails[g.key])?.let { image -> Canvas(Modifier.fillMaxSize()) { cover(image, 0f, 0f, size.width, size.height, 1f) } }
                    Text(
                        KillRef.clock(g.kills.last()), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White,
                        modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }
        HorizontalScrollbar(rememberScrollbarAdapter(list), Modifier.fillMaxWidth())
    }
}
