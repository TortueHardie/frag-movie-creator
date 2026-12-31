package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.montage.DrumHits
import dev.highlights.montage.DrumHit
import dev.highlights.montage.ExtraMarks
import dev.highlights.montage.IntentKind
import dev.highlights.montage.IntentLayout
import dev.highlights.montage.IntentMark
import dev.highlights.montage.IntentRange
import dev.highlights.montage.KillLayout
import dev.highlights.montage.KillRef
import dev.highlights.montage.MontageConstraints
import dev.highlights.montage.MontagePin
import dev.highlights.montage.MusicAnalysis
import dev.highlights.montage.MusicDrops
import dev.highlights.montage.MusicIntents
import dev.highlights.montage.MusicPcm
import dev.highlights.montage.SectionKind
import dev.highlights.montage.SongWave
import dev.highlights.pipeline.HighlightPipeline
import dev.highlights.pipeline.TasteState
import dev.highlights.ui.player.AudioSink
import dev.highlights.ui.player.JavaSoundSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Section du morceau entier, pour l'éditeur (instants dans le morceau). */
data class SongSection(val start: Duration, val end: Duration, val kind: SectionKind, val intensity: Double)

/**
 * Les deux temps de l'écran (demande du 20/11, gardés le 28/12) : d'abord où mettre les kills, sans dire lesquels
 * ([KILLS], 3a) ; ensuite les plans construits autour ([CLIPS], 3b).
 */
enum class EditorStep { KILLS, CLIPS }

/**
 * Ce qu'on déplace sur la frise : un repère ([MARK], clé : son numéro), une plage sans kill ([SHOWCASE], clé : son rang)
 * ou l'un de ses bords, la drop, un kill (3b : un plan ou un kill de la liste, clé : sa désignation).
 */
enum class EditorMove { MARK, SHOWCASE, SHOWCASE_START, SHOWCASE_END, DROP, KILL }

/**
 * Sur quoi tombent une frappe, un clic ou un glisser : la batterie entendue ([DrumHits] ; le temps si le morceau n'est pas
 * séparé), le temps, sa moitié, son quart, ou rien ([division] 0).
 */
enum class EditorSnap(val division: Int) { DRUMS(1), BEAT(1), HALF(2), QUARTER(4), FREE(0) }

/** Prise en cours (« Kill ici » ou « Coupe ici » pendant l'écoute) : du premier repère tapé au dernier ; les coupes qu'elle recouvre sont remplacées, les kills restent. */
data class EditorTake(val from: Duration, val to: Duration)

/** Une coupe de la frise : le repère « coupe », le repère « transition », ou les deux au même instant. */
data class CutItem(val at: Duration, val marks: List<IntentMark>) {
    val transition: Boolean get() = marks.any { it.kind == IntentKind.TRANSITION }
    val byHand: Boolean get() = marks.any { it.byHand }
}

/**
 * « Sur la musique » (étape 3 du parcours) : le morceau, ses temps, et les repères posés dessus. La tête de lecture
 * reste à place fixe et le morceau défile dessous (28/12) : [playhead] est donc aussi ce que la vue montre, [span] ce
 * qu'elle couvre. [playhead] ne bouge PAS pendant l'écoute : 25 mises à jour par seconde de l'état global
 * redessinaient tout l'écran ; la frise lit [MusicEditorController.position] à chaque image.
 */
data class MusicEditorUi(
    val loading: Boolean = true,
    val error: String? = null,
    val duration: Duration = Duration.ZERO,
    val wave: SongWave = SongWave.NONE,
    val beats: List<Duration> = emptyList(),
    val notes: List<Duration> = emptyList(),
    /** Frappes de batterie du morceau séparé ; vide avant. */
    val hits: List<DrumHit> = emptyList(),
    val sections: List<SongSection> = emptyList(),
    val span: Duration = DEFAULT_SPAN,
    val playing: Boolean = false,
    val playhead: Duration? = null,
    /** Vitesse d'écoute (0,5 à 1), pour taper les passages rapides. */
    val speed: Double = 1.0,
    val snap: EditorSnap = EditorSnap.DRUMS,
    /** Kills tapés dans la même écoute : ils s'annulent d'un coup. */
    val take: EditorTake? = null,
    /** Prise des coupes, à part : taper K et C dans la même écoute ne coupe ni l'une ni l'autre. */
    val cutTake: EditorTake? = null,
    /** Choisi : un repère ([MusicEditorController.markKey]), une plage ([MusicEditorController.showcaseKey]) ou un kill (3b). */
    val selected: String? = null,
    val step: EditorStep = EditorStep.KILLS,
    /** Tous les groupes de kills des parties (posés ou non), pour « kills disponibles ». */
    val groups: List<PlanGroup> = emptyList(),
    /** La drop du morceau (posée ou détectée), instant du morceau. */
    val dropAt: Duration? = null,
    /** Les repères posés sur le morceau ; null tant que la proposition n'est pas arrivée. */
    val intents: MusicIntents? = null,
    /** Les repères proposés par l'algorithme (« tout remettre en auto » y revient). */
    val proposal: MusicIntents? = null,
    /** Force de chaque temps ([beats]) : la valeur d'un repère, comme à l'étape 3b ([IntentLayout.assign]). */
    val strengths: List<Double> = emptyList(),
    /** Durée moyenne d'un temps, celle du planificateur. */
    val beatPeriod: Duration = 500.milliseconds,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
) {
    /** Repères « kill » sans kill (plus que de groupes) : ceux où la musique frappe le moins, comme 3b les choisit. */
    fun extraMarks(): List<IntentMark> {
        val marks = intents?.killMarks.orEmpty()
        val over = marks.size - groups.size
        if (over <= 0) return emptyList()
        fun value(m: IntentMark): Double {
            m.strength?.let { return IntentLayout.PIN_SCALE * it }
            val b = beats.indices.minByOrNull { (beats[it] - m.at).absoluteValue } ?: return 0.0
            val drop = dropAt?.let { d -> beats.indices.minByOrNull { (beats[it] - d).absoluteValue } }
            return strengths.getOrElse(b) { 0.0 } + (if (drop != null && abs(b - drop) <= 1) IntentLayout.DROP_BONUS else 0.0)
        }
        return marks.sortedBy(::value).take(over)
    }

    /** Instants des repères qui auront un kill. */
    fun killTimes(): List<Duration> = extraMarks().map { it.id }.toSet().let { extra -> intents?.killMarks.orEmpty().filter { it.id !in extra }.map { it.at } }

    /**
     * Ce qui restera de la plage sans kill [r] une fois les plans construits autour des kills ([kills]) : la règle même du
     * planificateur. Vide : elle n'apparaîtra pas (28/12 : elle disparaissait en 3b sans un mot).
     */
    fun shownPieces(r: IntentRange, kills: List<Duration> = killTimes()): List<Pair<Duration, Duration>> = KillLayout.fillerPieces(r.start, r.end, kills, beatPeriod)

    /** Les plages sans kill qui n'apparaîtront pas, trop près des kills. */
    fun lostShowcases(): List<IntentRange> = killTimes().let { kills -> intents?.showcases.orEmpty().filter { shownPieces(it, kills).isEmpty() } }

    /**
     * Le trait de la grille le plus proche de [at] ([division] parts par temps), entre les temps détectés du morceau ;
     * avant le premier ou après le dernier, l'instant tel quel dès qu'il en est à plus d'une demi-part.
     */
    fun gridAt(at: Duration, division: Int): Duration {
        if (division <= 0 || beats.size < 2) return at
        val i = beats.binarySearch(at).let { if (it >= 0) it else -it - 2 }
        if (i < 0 || i >= beats.lastIndex) {
            val edge = if (i < 0) beats.first() else beats.last()
            val period = if (i < 0) beats[1] - beats[0] else beats[beats.lastIndex] - beats[beats.lastIndex - 1]
            return if ((at - edge).absoluteValue <= period / (2 * division)) edge else at
        }
        val step = (beats[i + 1] - beats[i]) / division
        val k = ((at - beats[i]) / step).roundToInt()
        return if (k >= division) beats[i + 1] else beats[i] + step * k
    }

    /**
     * Instant calé pour un repère : le trait de la grille, puis la frappe entendue à cet endroit quand il y en a une
     * ([notes], à [NOTE_REACH]) : le kill tombe sur le son, pas sur une grille un peu à côté. [free] (Alt) : tel quel.
     * Calé sur la batterie : la frappe visée, ou l'instant même s'il n'y en a pas à portée. [tapped] : tapé à l'écoute.
     */
    fun snapped(at: Duration, free: Boolean = false, tapped: Boolean = false): Duration {
        if (free || snap == EditorSnap.FREE) return at
        if (snap == EditorSnap.DRUMS && hits.isNotEmpty()) return DrumHits.nearest(hits, at, tapped, speed)?.at ?: at
        val line = gridAt(at, snap.division)
        if (notes.isEmpty()) return line
        val i = notes.binarySearch(line).let { if (it >= 0) it else -it - 1 }
        return listOfNotNull(notes.getOrNull(i - 1), notes.getOrNull(i)).minBy { (it - line).absoluteValue }
            .takeIf { (it - line).absoluteValue <= NOTE_REACH } ?: line
    }

    /**
     * Instant d'une coupe, d'une transition ou d'un bord de plage sans kill : où on le met, avec un léger aimant sur les
     * traits de la grille ([MAGNET] de la largeur affichée : zoomer l'affine). Ils n'ont pas à tomber sur un temps, au
     * contraire des kills (demande du 28/12). [free] (Alt) ou « Libre » : sans aimant.
     */
    fun loose(at: Duration, free: Boolean = false): Duration {
        if (free || snap == EditorSnap.FREE) return at
        val line = gridAt(at, snap.division)
        return if ((line - at).absoluteValue <= span * MAGNET) line else at
    }

    /** Instant d'un repère [kind] : calé pour un kill, libre pour le reste. */
    fun placed(kind: IntentKind, at: Duration, free: Boolean): Duration = if (kind.takesKill) snapped(at, free) else loose(at, free)

    companion object {
        val DEFAULT_SPAN = 9.seconds

        /** Portée de l'aimant de [loose] : environ 8 px sur une frise de 1 400. */
        private const val MAGNET = 0.006

        /** Plus petite partie affichée (zoom maximal). */
        val MIN_SPAN = 2.seconds

        /** Une frappe à cette distance d'un trait de la grille est « ce temps-là ». */
        val NOTE_REACH = 40.milliseconds
    }
}

/**
 * Logique de l'éditeur, déléguée par [AppController] : ouvrir (plan calculé et morceau lu), écoute, prise au clavier,
 * repères, plans, annuler et rétablir.
 */
internal class MusicEditorController(
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<UiState>,
    private val pipeline: () -> HighlightPipeline?,
    private val updateMontage: ((MontageUiState) -> MontageUiState) -> Unit,
    private val replan: () -> Unit,
    private val sinks: () -> AudioSink? = JavaSoundSink::create,
    /** « Placer les plans » : la proposition et le placement final, à enregistrer pour apprendre. */
    private val recordLayout: (auto: MusicIntents, final: MusicIntents) -> Unit = { _, _ -> },
) {
    private var job: Job? = null
    private var follow: Job? = null
    private var pcm: MusicPcm? = null

    /** Morceau analysé de l'éditeur ouvert, et la lecture de sa batterie. */
    private var song: MusicAnalysis? = null
    private var listening: Job? = null
    private val playback = DropPlayback(sinks)

    private val editor: MusicEditorUi? get() = state.value.montage?.editor
    private val view: PlanView? get() = state.value.montage?.plan?.view
    private val constraints: MontageConstraints? get() = state.value.montage?.constraints

    private fun update(change: (MusicEditorUi) -> MusicEditorUi) = state.update { s -> s.copy(montage = s.montage?.let { m -> m.editor?.let { m.copy(editor = change(it)) } ?: m }) }

    /** Ouvre l'éditeur : plan calculé (le même que la frise) et morceau lu (forme d'onde, temps, notes, sections). */
    fun open() {
        val montage = state.value.montage ?: return
        val music = montage.music?.takeIf { !montage.useLibrary } ?: return
        undo.clear()
        redo.clear()
        floor = 0
        seen = null
        listening?.cancel()
        song = null
        // 3a : on repart du placement automatique, ou des repères déjà posés (rouverture).
        state.update { s -> s.copy(montage = s.montage?.copy(editor = MusicEditorUi(), plan = s.montage.plan ?: MontagePlanState())) }
        replan()
        val p = pipeline() ?: return
        job?.cancel()
        job = scope.launch {
            try {
                val tool = withContext(Dispatchers.IO) { p.musicDropTool(music) }
                val analysis = tool.byHand?.let { MusicDrops.apply(tool.detected, it) } ?: tool.detected
                val wave = withContext(Dispatchers.Default) { tool.pcm.bands() }
                load(tool.pcm)
                update { e -> e.copy(loading = false, duration = tool.pcm.duration, wave = wave, error = null).withSong(analysis) }
                song = analysis
                hearDrums()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(loading = false, error = e.localizedMessage ?: e.toString()) }
            }
        }
    }

    /** Frappes de batterie, dès que le morceau est lu et séparé (la première fois, le plan le sépare : voir [planned]). */
    private fun hearDrums() {
        val analysis = song ?: return
        val p = pipeline() ?: return
        if (editor?.hits?.isEmpty() != true || listening?.isActive == true) return
        listening = scope.launch {
            val hits = try {
                withContext(Dispatchers.IO) { p.songHits(analysis) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (song === analysis) update { it.copy(hits = hits) }
        }
    }

    /** Un plan est arrivé : les groupes connus et, la première fois, les repères (posés avant, sinon la proposition). */
    fun planned(v: PlanView) {
        if (editor == null) return
        val groups = v.clips.mapNotNull { it.group } + v.left
        val posed = constraints?.intents
        update {
            it.copy(
                groups = (groups + it.groups).distinctBy { g -> g.key },
                intents = it.intents ?: posed ?: v.proposal,
                proposal = it.proposal ?: v.proposal,
                playhead = it.playhead ?: v.musicStart,
            )
        }
        hearDrums()
        catchUp()
    }

    /** « Placer les plans » (3a → 3b) : les repères deviennent la contrainte du plan. */
    fun placeClips() {
        val e = editor ?: return
        val intents = e.intents ?: return
        if (e.step != EditorStep.KILLS || intents.killMarks.isEmpty()) return
        stopPlayback()
        // Apprendre d'où l'utilisateur veut ses kills, coupes, ralentis… (demande insistante du 20/11) : proposition et repères.
        e.proposal?.let { auto -> runCatching { recordLayout(auto, intents) } }
        // Les kills mis à la main sur un repère (3b) restent sur les repères qui existent encore.
        val ids = intents.marks.map { it.id }.toSet()
        val kept = intents.copy(fixed = intents.fixed.filterKeys { it in ids })
        updateMontage { m -> m.copy(constraints = m.constraints.copy(intents = kept, layout = null, pins = emptyMap())) }
        update { it.copy(step = EditorStep.CLIPS, selected = null, intents = kept) }
        // Annuler en 3b s'arrête à l'entrée en 3b ; ce qui précède redevient annulable de retour en 3a.
        floor = undo.size
        redo.clear()
        replanned()
    }

    /** Retour en 3a, repères gardés ; replacer les plans refait 3b. */
    fun backToKills() {
        if (editor?.step != EditorStep.CLIPS) return
        stopPlayback()
        catchUp()
        floor = 0
        update { it.copy(step = EditorStep.KILLS, selected = null) }
        refreshUndo()
    }

    fun close() {
        stopPlayback()
        job?.cancel()
        pcm = null
        state.update { s -> s.copy(montage = s.montage?.copy(editor = null, plan = null)) }
    }

    // ------------------------------------------------------------------ annuler, rétablir

    private data class Snapshot(val intents: MusicIntents, val constraints: MontageConstraints)

    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()

    /** En 3b, on n'annule pas au-delà de l'entrée dans l'étape : l'état d'avant n'a pas de plans. */
    private var floor = 0

    /** Contraintes au dernier plan demandé d'ici (3b), pour voir passer les corrections des autres panneaux. */
    private var seen: MontageConstraints? = null

    private fun snapshot(): Snapshot? = editor?.intents?.let { i -> constraints?.let { Snapshot(i, it) } }

    private fun push(s: Snapshot) {
        undo.addLast(s)
        if (undo.size > MAX_UNDO) {
            undo.removeFirst()
            floor = (floor - 1).coerceAtLeast(0)
        }
        redo.clear()
    }

    /** À appeler avant toute modification : l'état d'avant devient annulable. */
    private fun record() {
        catchUp()
        snapshot()?.let(::push)
        refreshUndo()
    }

    /** 3b : une correction faite ailleurs (calage d'un kill, coupe, kill exclu) s'annule comme les autres. */
    private fun catchUp() {
        val e = editor ?: return
        if (e.step != EditorStep.CLIPS) return
        val now = constraints ?: return
        seen?.takeIf { it != now }?.let { before -> push(Snapshot(before.intents ?: e.intents ?: return, before)) }
        seen = now
        refreshUndo()
    }

    private fun refreshUndo() = update { it.copy(canUndo = undo.size > floor, canRedo = redo.isNotEmpty()) }

    /** Fin d'une modification de 3b : plans refaits. */
    private fun replanned() {
        seen = constraints
        refreshUndo()
        replan()
    }

    fun undo() {
        catchUp()
        if (undo.size <= floor) return
        travel(undo, redo)
    }

    fun redo() {
        catchUp()
        travel(redo, undo)
    }

    private fun travel(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>) {
        val now = snapshot() ?: return
        val target = from.removeLastOrNull() ?: return
        to.addLast(now)
        update { it.copy(intents = target.intents, selected = null, take = null, cutTake = null) }
        updateMontage { it.copy(constraints = target.constraints) }
        if (editor?.step == EditorStep.CLIPS) replanned() else refreshUndo()
    }

    // ------------------------------------------------------------------ vue et écoute

    /** Zoom de [factor] (< 1 : plus près) autour de la tête de lecture. */
    fun zoom(factor: Double) = update { e ->
        val most = e.duration.takeIf { it > MusicEditorUi.MIN_SPAN } ?: MusicEditorUi.DEFAULT_SPAN
        e.copy(span = (e.span * factor).coerceIn(MusicEditorUi.MIN_SPAN, most))
    }

    /** Le son du morceau, tel que lu par [open]. */
    internal fun load(sound: MusicPcm) {
        pcm = sound
    }

    /** Instant entendu en ce moment ; null sans écoute. */
    val position: Duration? get() = if (playback.playing) playback.position else null

    /** Tête de lecture à [seconds] (le morceau défile jusque-là). */
    fun seek(seconds: Double) {
        val e = editor ?: return
        val at = clamp((seconds * 1e6).toLong().microseconds, e)
        if (e.playing) play(at, null) else update { it.copy(playhead = at) }
    }

    /** Avance ou recule de [count] temps. */
    fun stepBeats(count: Int) {
        val e = editor ?: return
        val at = position ?: e.playhead ?: return
        val near = e.beats.indices.minByOrNull { (e.beats[it] - at).absoluteValue } ?: return
        seek(e.beats[(near + count).coerceIn(e.beats.indices)].inWholeMicroseconds / 1e6)
    }

    /** Écoute ou pause, depuis la tête de lecture. */
    fun toggle() {
        val e = editor ?: return
        if (e.playing) return stopPlayback()
        val from = e.playhead ?: view?.musicStart ?: Duration.ZERO
        play(if (e.duration - from < END_MARGIN) Duration.ZERO else from, null)
    }

    /** Écoute de 1,5 s avant [at] à 1,5 s après, puis la tête de lecture se pose dessus. */
    fun listenAround(at: Duration) = play((at - LISTEN).coerceAtLeast(Duration.ZERO), at + LISTEN, rest = at)

    fun setSpeed(speed: Double) {
        val at = position
        update { it.copy(speed = speed.coerceIn(0.25, 1.0)) }
        if (at != null) play(at, null)
    }

    private fun clamp(at: Duration, e: MusicEditorUi) = at.coerceIn(Duration.ZERO, e.duration.takeIf { it.isPositive() } ?: Duration.INFINITE)

    private fun play(from: Duration, end: Duration?, rest: Duration? = null) {
        val sound = pcm ?: return
        val speed = editor?.speed ?: return
        follow?.cancel()
        if (!playback.play(sound, from, end, speed)) return update { it.copy(playing = false, playhead = from) }
        update { it.copy(playing = true, playhead = from, take = null, cutTake = null) }
        follow = scope.launch {
            while (isActive && playback.playing) delay(FOLLOW_MS)
            update { e -> e.copy(playing = false, take = null, cutTake = null, playhead = rest ?: clamp(playback.position ?: from, e)) }
        }
    }

    fun stopPlayback() {
        val at = position
        follow?.cancel()
        playback.stop()
        update { it.copy(playing = false, take = null, cutTake = null, playhead = at ?: it.playhead) }
    }

    fun setSnap(snap: EditorSnap) = update { it.copy(snap = snap) }

    fun select(key: String?) = update { it.copy(selected = key) }

    // ------------------------------------------------------------------ 3a : repères

    /** Modification des repères de 3a, annulable. */
    private fun edit(change: (MusicIntents) -> MusicIntents) {
        val before = editor?.intents ?: return
        val after = change(before)
        if (after == before) return
        record()
        update { it.copy(intents = after) }
    }

    /**
     * « Kill ici » (touche K) : ajoute un kill, n'en retire jamais (choix du 31/12, avant la prise remplaçait ce qu'elle
     * recouvrait). Sur un kill déjà là, le garde (ralenti compris) et le compte comme posé à la main. « Sur » : à moins
     * d'un quart de temps (un huitième si on cale au quart ou à rien) ; les kills proposés tombent sur la frappe entendue,
     * jusqu'à 114 ms du temps où la touche se cale (BACK2BACK), et le doublon donnait deux kills à 20 ms. Les kills tapés
     * dans la même écoute s'annulent d'un coup ; une pause de [TAKE_GAP_BEATS] temps sans frappe finit la prise.
     *
     * « Coupe ici » (touche C, [IntentKind.CUT]) : à l'écoute, comme un enregistrement par-dessus : de la première coupe
     * tapée à la dernière, les coupes et transitions qui étaient là sont remplacées. Une coupe tapée se cale comme un kill (« Caler sur »), au contraire d'une coupe posée à la souris : un doigt tombe à quelques
     * dizaines de millisecondes du temps, hors de portée de l'aimant de [MusicEditorUi.loose].
     */
    fun tap(kind: IntentKind = IntentKind.KILL) {
        val e = editor ?: return
        val intents = e.intents ?: return
        if (e.step != EditorStep.KILLS) return
        val now = position
        val at = e.snapped(now ?: e.playhead ?: return, tapped = now != null)
        val period = if (e.beats.size < 2) 500.milliseconds else (e.beats.last() - e.beats.first()) / (e.beats.size - 1)
        val current = if (kind.takesKill) e.take else e.cutTake
        val take = current?.takeIf { now != null && at >= it.to && at - it.to <= period * TAKE_GAP_BEATS }
        if (take != null && at - take.to <= SAME) return
        val near = if (e.snap == EditorSnap.BEAT || e.snap == EditorSnap.HALF || (e.snap == EditorSnap.DRUMS && e.hits.isEmpty())) period / 4 else period / 8
        val here = if (kind.takesKill) intents.killMarks.minByOrNull { (it.at - at).absoluteValue }?.takeIf { (it.at - at).absoluteValue < near } else null
        if (here?.byHand == true) {
            if (now == null) select(markKey(here.id))
            return
        }
        val over = (take?.let { it.to + SAME } ?: (at - SAME))..(at + SAME)
        val gone = if (kind.takesKill) listOfNotNull(here) else (intents.of(IntentKind.CUT) + intents.of(IntentKind.TRANSITION)).filter { it.at in over }
        val ids = if (kind.takesKill) gone.map { it.id }.toSet() else gone.flatMap { attached(intents, it) }.toSet()
        if (take == null) record()
        val next = if (now != null) EditorTake(take?.from ?: at, at) else null
        val mark = here?.copy(byHand = true, strength = null) ?: IntentMark(intents.nextId, kind, at, byHand = true)
        update {
            it.copy(
                intents = intents.copy(
                    marks = (intents.marks.filter { m -> m.id !in ids } + mark).sortedBy { m -> m.at },
                    fixed = if (here != null) intents.fixed else intents.fixed - ids,
                ),
                take = if (kind.takesKill) next else it.take,
                cutTake = if (kind.takesKill) it.cutTake else next,
                selected = if (now == null) markKey(mark.id) else null,
            )
        }
    }

    /** Clic sur une ligne : un kill ou une coupe à [seconds], calé ; rien s'il y en a déjà un là. */
    fun addMark(kind: IntentKind, seconds: Double, free: Boolean = false) {
        val e = editor ?: return
        val intents = e.intents ?: return
        if (e.step != EditorStep.KILLS) return
        val at = e.placed(kind, clamp((seconds * 1e6).toLong().microseconds, e), free)
        intents.marks.firstOrNull { it.kind.takesKill == kind.takesKill && it.kind != IntentKind.SLOW && (it.at - at).absoluteValue <= SAME }?.let { return select(markKey(it.id)) }
        val mark = IntentMark(intents.nextId, kind, at, byHand = true)
        edit { it.copy(marks = (it.marks + mark).sortedBy { m -> m.at }) }
        select(markKey(mark.id))
    }

    /**
     * Une plage sans kill de [from] à [to] secondes, libre (voir [MusicEditorUi.loose]) ; plus courte qu'un demi-temps (un simple clic) :
     * [CLICK_BEATS] temps. Des plages qui se touchent n'en font qu'une. En 3b, les plans sont refaits.
     */
    fun addShowcase(from: Double, to: Double, free: Boolean = false) {
        val e = editor ?: return
        val a = e.loose(clamp((minOf(from, to) * 1e6).toLong().microseconds, e), free)
        val b = e.loose(clamp((maxOf(from, to) * 1e6).toLong().microseconds, e), free)
        val period = e.beatPeriod
        val beats = if (e.step == EditorStep.CLIPS) CLIP_BEATS else CLICK_BEATS
        val range = IntentRange(a, if (b - a >= period / 2) maxOf(b, clamp(a + period * KillLayout.MIN_FILLER_BEATS, e)) else clamp(a + period * beats, e), byHand = true)
        if (e.step == EditorStep.KILLS) {
            edit { it.copy(showcases = merged(it.showcases + range)) }
            selectRange(a)
            return
        }
        val intents = e.intents ?: return
        record()
        applyIntents(intents.copy(showcases = merged(intents.showcases + range)))
        replanned()
    }

    private fun selectRange(at: Duration) =
        select(editor?.intents?.showcases?.indexOfFirst { at >= it.start && at < it.end }?.takeIf { it >= 0 }?.let(::showcaseKey))

    /** Repères « kill » en trop : en vitrine, ou laissés vides. */
    fun setExtras(mode: ExtraMarks) = edit { it.copy(extras = mode) }

    /** Le ralenti du kill [key], ou la transition de la coupe [key] : mis s'il n'y est pas, enlevé sinon. */
    fun toggleOption(key: String) {
        val intents = editor?.intents ?: return
        val mark = intents.marks.firstOrNull { it.id == markId(key) } ?: return
        if (mark.kind.takesKill) {
            val slows = slowsOf(intents, mark).map { it.id }.toSet()
            edit { i ->
                if (slows.isNotEmpty()) i.copy(marks = i.marks.filter { it.id !in slows })
                else i.copy(marks = (i.marks + IntentMark(i.nextId, IntentKind.SLOW, mark.at, byHand = true)).sortedBy { it.at })
            }
            return
        }
        val cut = cutItems(intents).firstOrNull { c -> c.marks.any { it.id == mark.id } } ?: return
        val kept = if (cut.transition) IntentMark(cut.marks.first().id, IntentKind.CUT, cut.at, byHand = true) else null
        edit { i ->
            // Une transition garde sa coupe : seule, elle irait à la coupe la plus proche, pas forcément ici.
            if (kept != null) i.copy(marks = (i.marks - cut.marks.toSet() + kept).sortedBy { it.at })
            else i.copy(marks = (i.marks + IntentMark(i.nextId, IntentKind.TRANSITION, cut.at, byHand = true)).sortedBy { it.at })
        }
        kept?.let { select(markKey(it.id)) }
    }

    /**
     * Fin d'un glisser : ce qui est désigné par [kind] et [key] va à [seconds] (instant du morceau), calé sauf [free]
     * (Alt). La frise montre le glisser elle-même : l'état global ne bouge qu'au lâcher.
     */
    fun move(kind: EditorMove, key: String?, seconds: Double, free: Boolean) {
        val e = editor ?: return
        val raw = clamp((seconds * 1e6).toLong().microseconds, e)
        when (kind) {
            EditorMove.MARK -> {
                if (e.step != EditorStep.KILLS) return
                val m = e.intents?.marks?.firstOrNull { it.id == key?.toIntOrNull() } ?: return
                val at = e.placed(m.kind, raw, free)
                val ids = attached(e.intents, m)
                edit { i -> i.copy(marks = i.marks.map { if (it.id in ids) it.copy(at = at, byHand = true, strength = null) else it }.sortedBy { it.at }) }
                select(markKey(m.id))
            }
            EditorMove.SHOWCASE, EditorMove.SHOWCASE_START, EditorMove.SHOWCASE_END -> {
                val i = key?.toIntOrNull() ?: return
                val r = e.intents?.showcases?.getOrNull(i) ?: return
                if (e.step != EditorStep.KILLS) return
                val next = movedRange(e, r, kind, raw, free)
                edit { it.copy(showcases = merged(it.showcases.filterIndexed { k, _ -> k != i } + next)) }
                selectRange(next.start)
            }
            EditorMove.KILL -> {
                if (e.step != EditorStep.CLIPS) return
                val refs = groupRefs(key ?: return) ?: return
                // Avec des repères : le kill va sur le repère visé ; celui qui y était prend sa place.
                val intents = constraints?.intents
                if (intents != null) return putOnMark(intents, key, refs, e.snapped(raw, free))
                record()
                val at = e.snapped(raw, free)
                updateMontage { m -> m.copy(constraints = pushed(m.constraints, refs, at, e)) }
                update { it.copy(selected = refs.last().toString()) }
                replanned()
            }
            EditorMove.DROP -> {
                val music = state.value.montage?.music ?: return
                val p = pipeline() ?: return
                val at = if (free) raw else e.gridAt(raw, 1)
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { p.setMusicDrop(music, at) } }
                    val analysis = runCatching { withContext(Dispatchers.IO) { p.musicDropTool(music) } }.getOrNull()
                    analysis?.let { t -> update { it.withSong(t.byHand?.let { b -> MusicDrops.apply(t.detected, b) } ?: t.detected) } }
                    replan()
                }
            }
        }
    }

    /** Flèches : le repère ou la plage choisis avancent d'un trait de la grille ([direction] ±1), sinon la tête de lecture d'un temps. */
    fun nudge(direction: Int) {
        val e = editor ?: return
        val intents = e.intents
        val mark = intents?.marks?.firstOrNull { it.id == markId(e.selected) }
        val range = showcaseIndex(e.selected)?.let { i -> intents?.showcases?.getOrNull(i)?.let { i to it } }
        val at = mark?.at ?: range?.second?.start
        if (e.step != EditorStep.KILLS || at == null) return stepBeats(direction)
        val i = e.beats.indexOfFirst { it > at }
        val period = if (i > 0) e.beats[i] - e.beats[i - 1] else 500.milliseconds
        val step = if (e.snap == EditorSnap.FREE) FREE_STEP else period / e.snap.division
        // Calé sur la batterie : la frappe suivante ou précédente, pour un kill.
        val hit = if (e.snap != EditorSnap.DRUMS || mark?.kind?.takesKill != true) null
        else if (direction > 0) e.hits.firstOrNull { it.at > at + SAME } else e.hits.lastOrNull { it.at < at - SAME }
        val to = (hit?.at ?: (at + step * direction)).inWholeMicroseconds / 1e6
        if (mark != null) move(EditorMove.MARK, "${mark.id}", to, free = false)
        else move(EditorMove.SHOWCASE, "${range!!.first}", to, free = false)
    }

    /** 3a : retire un repère (son ralenti ou sa transition avec) ou une plage ; 3b : un autre kill prend sa place. */
    fun remove(key: String) {
        val e = editor ?: return
        if (e.step == EditorStep.KILLS) {
            showcaseIndex(key)?.let { i -> edit { it.copy(showcases = it.showcases.filterIndexed { k, _ -> k != i }) } }
            markId(key)?.let { id ->
                val m = e.intents?.marks?.firstOrNull { it.id == id } ?: return
                val ids = attached(e.intents, m)
                edit { i -> i.copy(marks = i.marks.filter { it.id !in ids }, fixed = i.fixed - ids) }
            }
            return select(null)
        }
        val refs = groupRefs(key) ?: return
        record()
        // Avec des repères : le repère garde sa place et prend le meilleur kill qui reste.
        val intents = constraints?.intents?.let { i -> i.copy(fixed = i.fixed.filterValues { r -> refs.none { it.toString() == r.toString() } }) }
        updateMontage { m -> m.copy(constraints = m.constraints.edit(refs, KillEdit.EXCLUDE).copy(intents = intents)) }
        update { it.copy(selected = null, intents = intents ?: it.intents) }
        replanned()
    }

    /** 3a : tout remettre comme proposé (la drop posée à la main reste, c'est celle du morceau) ; annulable. */
    fun resetAuto() {
        val e = editor ?: return
        val proposal = e.proposal ?: return
        if (e.step != EditorStep.KILLS) return
        edit { proposal }
        updateMontage { m -> m.copy(constraints = m.constraints.copy(layout = null, intents = null)) }
        select(null)
    }

    // ------------------------------------------------------------------ 3b : plans

    private fun applyIntents(next: MusicIntents) {
        updateMontage { m -> m.copy(constraints = m.constraints.copy(intents = next)) }
        update { it.copy(intents = next) }
    }

    /**
     * Le kill [key] (son groupe [refs]) mis sur le repère « kill » le plus proche de [at] ; s'il était sur un autre
     * repère, le kill de celui-ci prend sa place (échange). Mis à la main : gardé tel quel aux plans suivants.
     */
    private fun putOnMark(intents: MusicIntents, key: String, refs: List<KillRef>, at: Duration) {
        val v = view ?: return
        val owners = markOwners(v, intents)
        val ref = refs.last()
        val keyOfGroup = v.clips.mapNotNull { it.group }.firstOrNull { g -> g.key == key || g.refs.any { it.toString() == key } }?.key ?: key
        val source = owners.entries.firstOrNull { it.value.key == keyOfGroup }?.key
        val target = intents.killMarks.filter { (it.at - at).absoluteValue <= MARK_REACH }.minByOrNull { (it.at - at).absoluteValue }
        val next = if (target == null || target.id == source) {
            // Loin de tout autre repère : le plan va là (son repère déplacé), ou un nouveau plan s'ajoute là.
            if (source != null && intents.marks.any { it.id == source && (it.at - at).absoluteValue <= SAME }) return select(ref.toString())
            if (source != null) intents.copy(marks = intents.marks.map { m -> if (m.id == source) m.copy(at = at, byHand = true, strength = null) else m }.sortedBy { it.at }, fixed = intents.fixed + (source to ref))
            else IntentMark(intents.nextId, IntentKind.KILL, at, byHand = true).let { m -> intents.copy(marks = (intents.marks + m).sortedBy { it.at }, fixed = intents.fixed + (m.id to ref)) }
        } else {
            var fixed = intents.fixed.filterValues { r -> refs.none { it.toString() == r.toString() } } + (target.id to ref)
            val displaced = owners[target.id]
            if (source != null && displaced != null) fixed = fixed + (source to displaced.refs.last())
            intents.copy(fixed = fixed)
        }
        record()
        updateMontage { m -> m.copy(constraints = m.constraints.copy(intents = next, forced = m.constraints.forced + refs, excluded = m.constraints.excluded - refs.toSet())) }
        update { it.copy(selected = ref.toString(), intents = next) }
        replanned()
    }

    /** 3b : retire le plan du kill [kill] et son repère (ou ses repères rapprochés) ; le montage se refait. */
    fun removeClip(kill: String) {
        val v = view ?: return
        val intents = constraints?.intents ?: return remove(kill)
        val g = (v.clips.mapNotNull { it.group } + v.left).firstOrNull { g -> g.key == kill || g.refs.any { it.toString() == kill } } ?: return
        val marks = markOwners(v, intents).filterValues { it.key == g.key }.keys
        if (marks.isEmpty()) return remove(kill)
        val next = intents.copy(marks = intents.marks.filter { it.id !in marks }, fixed = intents.fixed - marks)
        if (next.killMarks.isEmpty()) return
        record()
        applyIntents(next)
        select(null)
        replanned()
    }

    /**
     * Le groupe [refs] épinglé à [at]. Un kill déjà épinglé sur le même temps est poussé au temps libre le plus proche
     * (choix de l'utilisateur, 20/11 : pas d'échange) ; un kill placé par le planificateur, lui, est replacé par lui.
     */
    internal fun pushed(c: MontageConstraints, refs: List<KillRef>, at: Duration, e: MusicEditorUi): MontageConstraints {
        val beats = e.beats
        fun beatOf(t: Duration) = beats.indices.minByOrNull { (beats[it] - t).absoluteValue } ?: 0
        var next = c.pinAt(refs, at)
        if (beats.isEmpty()) return next
        val target = beatOf(at)
        val others = next.pins.filter { (ref, pin) -> pin is MontagePin.At && refs.none { it.toString() == ref.toString() } }
        for ((ref, pin) in others) {
            if (beatOf((pin as MontagePin.At).music) != target) continue
            val taken = next.pins.values.filterIsInstance<MontagePin.At>().map { beatOf(it.music) }.toSet()
            val free = (1..beats.size).asSequence().flatMap { k -> sequenceOf(target + k, target - k) }
                .firstOrNull { b -> b in beats.indices && b !in taken && abs(b - target) >= PUSH_GAP } ?: continue
            next = next.pin(ref, MontagePin.At(beats[free]))
        }
        return next
    }

    /** Les désignations du groupe d'un kill (placé ou de la liste), une épingle le désigne par son dernier. */
    private fun groupRefs(kill: String): List<KillRef>? {
        val v = view ?: return null
        val groups = v.clips.mapNotNull { it.group } + v.left
        return groups.firstOrNull { g -> g.key == kill || g.refs.any { it.toString() == kill } }?.refs
            ?: runCatching { listOf(KillRef.parse(kill)) }.getOrNull()
    }

    companion object {
        val LISTEN = 1.5.seconds

        /** Lâché à moins de ça d'un repère « kill », un kill va sur ce repère (remplace, échange) ; plus loin, il en pose un. */
        val MARK_REACH = 400.milliseconds

        /** Deux repères à cette distance sont au même endroit. */
        val SAME = 5.milliseconds

        /** Sans frappe pendant ce nombre de temps, la prise est finie. */
        const val TAKE_GAP_BEATS = 8

        /** Longueur d'une plage posée d'un simple clic en 3a, et par le « + » entre deux plans en 3b, en temps. */
        private const val CLICK_BEATS = 4
        private const val CLIP_BEATS = 2
        private const val MAX_UNDO = 200
        private const val FOLLOW_MS = 30L
        private val FREE_STEP = 10.milliseconds
        private val END_MARGIN = 100.milliseconds

        private const val SHOWCASE_PREFIX = "showcase:"
        fun showcaseKey(index: Int) = "$SHOWCASE_PREFIX$index"
        fun showcaseIndex(key: String?): Int? = key?.takeIf { it.startsWith(SHOWCASE_PREFIX) }?.removePrefix(SHOWCASE_PREFIX)?.toIntOrNull()
        fun markKey(id: Int) = "mark:$id"
        fun markId(key: String?): Int? = key?.removePrefix("mark:")?.takeIf { key.startsWith("mark:") }?.toIntOrNull()

        /** Les ralentis du repère « kill » [kill] : ceux dont il est le kill le plus proche (son plan les contient). */
        fun slowsOf(intents: MusicIntents, kill: IntentMark): List<IntentMark> {
            val kills = intents.killMarks
            return intents.of(IntentKind.SLOW).filter { s -> kills.minByOrNull { (it.at - s.at).absoluteValue }?.id == kill.id }
        }

        /** Coupes et transitions, celles du même instant ensemble. */
        fun cutItems(intents: MusicIntents): List<CutItem> {
            val out = mutableListOf<CutItem>()
            for (m in intents.marks.filter { it.kind == IntentKind.CUT || it.kind == IntentKind.TRANSITION }.sortedBy { it.at }) {
                val last = out.lastOrNull()
                if (last != null && m.at - last.at <= SAME) out[out.lastIndex] = last.copy(marks = last.marks + m) else out += CutItem(m.at, listOf(m))
            }
            return out
        }

        /** Le repère [m] et ceux qui le suivent partout : les ralentis d'un kill, la transition d'une coupe. */
        internal fun attached(intents: MusicIntents, m: IntentMark): Set<Int> = when {
            m.kind.takesKill -> slowsOf(intents, m).map { it.id }.toSet() + m.id
            m.kind == IntentKind.SLOW -> setOf(m.id)
            else -> cutItems(intents).first { c -> c.marks.any { it.id == m.id } }.marks.map { it.id }.toSet()
        }

        /** Plages dans l'ordre, celles qui se touchent réunies. */
        internal fun merged(ranges: List<IntentRange>): List<IntentRange> = ranges.sortedBy { it.start }.fold(emptyList()) { out, r ->
            val last = out.lastOrNull()
            if (last == null || r.start > last.end) out + r
            else out.dropLast(1) + IntentRange(last.start, maxOf(last.end, r.end), last.byHand || r.byHand)
        }

        /** La plage [r] après un glisser de [kind] jusqu'à [at] : libre, de deux temps au moins (moins : le plan l'écarte), dans le morceau. */
        internal fun movedRange(e: MusicEditorUi, r: IntentRange, kind: EditorMove, at: Duration, free: Boolean): IntentRange {
            val to = e.loose(at, free)
            val least = e.beatPeriod * KillLayout.MIN_FILLER_BEATS
            return when (kind) {
                EditorMove.SHOWCASE_START -> r.copy(start = minOf(to, r.end - least), byHand = true)
                EditorMove.SHOWCASE_END -> r.copy(end = maxOf(to, r.start + least), byHand = true)
                else -> {
                    val length = r.end - r.start
                    val last = ((e.duration.takeIf { it.isPositive() } ?: Duration.INFINITE) - length).coerceAtLeast(Duration.ZERO)
                    // Toute la plage : le début ou la fin s'aimante, le premier qui touche un trait.
                    val start = (if (to != at) to else e.loose(at + length, free) - length).coerceIn(Duration.ZERO, last)
                    IntentRange(start, start + length, byHand = true)
                }
            }
        }

        /**
         * Qui est sur quel repère « kill » au plan [v] : le kill dont le dernier tombe sur le repère (à 5 ms près) ; les
         * repères rapprochés d'un multi-kill vont à lui aussi.
         */
        fun markOwners(v: PlanView, intents: MusicIntents): Map<Int, PlanGroup> {
            val out = mutableMapOf<Int, PlanGroup>()
            v.clips.forEach { c ->
                val g = c.group ?: return@forEach
                val last = c.kills.lastOrNull() ?: return@forEach
                val t = v.musicStart + last.at
                val m = intents.killMarks.firstOrNull { (it.at - t).absoluteValue <= SAME } ?: return@forEach
                out[m.id] = g
                // Repères rapprochés avant lui pris par le même multi-kill.
                val first = c.kills.first().let { v.musicStart + it.at }
                intents.killMarks.filter { it.at >= first - SAME && it.at < m.at && it.kind == IntentKind.KILL && it.id !in out }.forEach { out[it.id] = g }
            }
            return out
        }

        /** Un kill poussé va au moins à ce nombre de temps de celui qui prend sa place (son plan ne peut pas le partager). */
        const val PUSH_GAP = 2
    }
}

/** Le morceau analysé : temps, attaques (temps et contretemps qui frappent), sections. */
internal fun MusicEditorUi.withSong(a: MusicAnalysis): MusicEditorUi {
    val last = a.beats.lastIndex.coerceAtLeast(0)
    val notes = if (a.beats.isEmpty()) emptyList() else a.hits(0, last).filter { it.strength >= NOTE_STRENGTH }.map { it.at }.sorted()
    return copy(
        beats = a.beats, beatPeriod = a.beatPeriod, notes = notes, dropAt = a.beatTime(a.dropBeat), strengths = a.beats.indices.map { a.strength(it) },
        sections = a.sections.map { SongSection(a.beatTime(it.startBeat), a.beatTime(it.endBeat), it.kind, it.intensity) },
    )
}

/** Force minimale d'une frappe pour qu'un repère se cale dessus. */
private const val NOTE_STRENGTH = 0.5

/**
 * Où l'utilisateur pose ses kills (étape 1), dit en clair dans « Goûts appris » (« Vous posez vos kills ~20 ms après
 * le temps, sur les temps qui frappent ») : chaque goût dit s'il est appliqué à la proposition ; contretemps et kills
 * après la drop sont montrés sans être appliqués ; de quoi l'oublier.
 */
@Composable
fun LayoutTasteCard(state: TasteState, actions: UiActions) {
    val l = state.layout
    val min = dev.highlights.montage.LayoutTasteLearner.MIN_MONTAGES
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(tr("ui.taste.layout.title"), style = MaterialTheme.typography.titleMedium)
            if (l.isEmpty) {
                Text(tr("ui.taste.layout.none"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                return@Column
            }
            Text(tr("ui.taste.layout.intro", "count" to l.montages, "chosen" to l.chosen, "min" to min), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
            fun status(active: Boolean) = if (active) tr("ui.taste.layout.applied") else tr("ui.taste.layout.pending", "min" to min)
            @Composable
            fun line(text: String, active: Boolean) =
                Text(text + " : " + status(active), style = MaterialTheme.typography.bodySmall, color = if (active) Palette.accent else Palette.textMuted)
            l.offset?.let { o ->
                val ms = o.inWholeMilliseconds
                line(tr(if (ms >= 0) "ui.taste.layout.offsetAfter" else "ui.taste.layout.offsetBefore", "ms" to kotlin.math.abs(ms)), l.offsetActive)
            }
            l.accentGain?.let { g ->
                val text = I18n.fixed(kotlin.math.abs(g), 2)
                line(tr(if (g >= 0) "ui.taste.layout.accentStrong" else "ui.taste.layout.accentCalm", "gain" to (if (g >= 0) text else "-$text")), l.accentActive)
            }
            l.density?.let { d -> line(tr(if (d >= 1) "ui.taste.layout.denser" else "ui.taste.layout.sparser", "factor" to I18n.fixed(d, 2)), l.densityActive) }
            val pct = { x: Double? -> I18n.percent(x ?: 0.0) }
            Text(
                tr("ui.taste.layout.observed", "you" to pct(l.offbeatShare), "auto" to pct(l.autoOffbeatShare), "youDrop" to pct(l.afterDropShare), "autoDrop" to pct(l.autoAfterDropShare)),
                style = MaterialTheme.typography.bodySmall, color = Palette.textMuted,
            )
            OutlinedButton(onClick = actions::resetLayoutTaste) { Text(tr("ui.taste.layout.reset")) }
        }
    }
}
