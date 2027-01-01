package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.MusicFeel
import dev.highlights.montage.FeelVote
import dev.highlights.montage.GroupTasteLearner
import dev.highlights.montage.GroupTrait
import dev.highlights.montage.TasteLearner
import dev.highlights.pipeline.MadeVideo
import dev.highlights.pipeline.SongName
import dev.highlights.pipeline.TasteState
import kotlin.math.abs

/**
 * « Ton style » (ce que `app gouts` montre en console) : ce que l'application a retenu, en phrases, et les morceaux les
 * plus montés. Les mesures exactes (poids de chaque critère, calages) sont dessous, sur demande : en tête, elles
 * donnaient dix-neuf barres vides à qui n'avait pas encore comparé de versions.
 */
@Composable
fun TasteView(taste: TasteUiState, ui: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    val state = taste.state
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ScreenTitle(tr("ui.nav.taste"), tr("ui.style.hint"))
        if (state == null) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        var details by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(34.dp)) {
            Column(Modifier.weight(1f)) {
                if (state.enabledProfiles.isEmpty()) Text(tr("ui.taste.off"), style = MaterialTheme.typography.bodyLarge, color = Palette.danger, modifier = Modifier.padding(bottom = 14.dp))
                // Oubli demandé depuis une phrase : dit ici, le détail est peut-être replié.
                taste.resetDone?.let { Text(tr("ui.taste.reset.done", "file" to it), style = MaterialTheme.typography.bodyMedium, color = Palette.success, modifier = Modifier.padding(bottom = 14.dp)) }
                Learned(state, actions)
                HorizontalDivider(thickness = 2.dp, color = Palette.surfaceHigh)
                LinkText(tr(if (details) "ui.style.detailsHide" else "ui.style.details"), Modifier.padding(vertical = 16.dp)) { details = !details }
                if (details) Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    CriteriaCard(state)
                    GroupsCard(state)
                    TimingTasteCard(state, actions)
                    DropsTasteCard(state, actions)
                    LayoutTasteCard(state, actions)
                    ResetRow(taste, state, actions)
                }
            }
            Songs(ui.madeVideos, Modifier.width(300.dp))
        }
    }
}

@Composable
private fun Learned(state: TasteState, actions: UiActions) {
    val layout = state.layout
    val added = state.killsAdded
    val removed = state.killsRemoved
    // Un penchant net seulement : à peu près autant d'ajouts que de retraits ne dit rien.
    val more = added >= 5 && added > removed * 1.3
    val fewer = removed >= 5 && removed > added * 1.3
    if (more || fewer) {
        val (most, least) = if (more) added to removed else removed to added
        Lesson(
            if (least > 0) '×' + " " + I18n.decimal(most.toDouble() / least, if (most < least * 3) 1 else 0) else "$most",
            tr(if (more) "ui.style.more" else "ui.style.fewer"),
            tr("ui.style.kills", "montages" to layout.montages, "added" to added, "removed" to removed) + " " + tr(
                when {
                    !layout.densityActive -> "ui.style.notYet"
                    (layout.density ?: 1.0) >= 1 -> "ui.style.denser"
                    else -> "ui.style.sparser"
                },
            ),
            onForget = actions::resetLayoutTaste,
        )
    }
    state.feels.filter { it.feel != MusicFeel.AUTO }.asReversed().take(SONG_LESSONS).forEach { f ->
        val fast = f.feel == MusicFeel.FAST
        Lesson(
            tr(if (fast) "ui.style.faster" else "ui.style.calmer"), tr("ui.style.onSong", "song" to SongName.of(f.name.substringBeforeLast('.')).title),
            tr(
                when (f.vote) {
                    FeelVote.NOT_FAST_ENOUGH -> "ui.style.tooSlow"
                    FeelVote.TOO_FAST -> "ui.style.tooFast"
                    else -> if (fast) "ui.style.keepFast" else "ui.style.keepCalm"
                },
            ),
            onForget = { actions.forgetMusicFeel(f.key) },
        )
    }
    layout.afterDropShare?.let { share ->
        Lesson(I18n.percent(share), tr("ui.style.drop"), layout.autoAfterDropShare?.let { tr("ui.style.dropText", "auto" to I18n.percent(it)) } ?: tr("ui.style.dropOnly"))
    }
    val learned = state.learned
    if (learned.active) {
        val top = learned.base.keys.maxBy { learned.weights.getValue(it) / learned.base.getValue(it) }
        Lesson("${learned.choices}", tr("ui.style.version"), tr("ui.style.versionKnown", "criterion" to tr("ui.taste.criterion.$top")))
    } else {
        Lesson(null, tr("ui.style.version"), tr("ui.style.versionWaiting", "needed" to TasteLearner.MIN_CHOICES), progress = learned.choices)
    }
}

/** Morceaux dont le rythme est rappelé, les derniers dits : au-delà, la liste cachait le reste. */
private const val SONG_LESSONS = 4

/** Une chose retenue : en grand, ce qui la résume ([big], ou l'avancement [progress] tant qu'elle n'est pas apprise), puis la phrase. */
@Composable
private fun Lesson(big: String?, title: String, text: String, progress: Int = 0, onForget: (() -> Unit)? = null) {
    HorizontalDivider(thickness = 2.dp, color = Palette.surfaceHigh)
    Row(Modifier.fillMaxWidth().padding(vertical = 26.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        if (big != null) {
            Text(big, style = display(if (big.length <= 5) 64.sp else 40.sp), color = Palette.cyan, maxLines = 2, modifier = Modifier.width(180.dp))
        } else {
            Row(Modifier.width(180.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(TasteLearner.MIN_CHOICES) { Box(Modifier.weight(1f).height(12.dp).background(if (it < progress) Palette.cyan else Palette.surfaceHigh, RoundedCornerShape(3.dp))) }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(text, style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, modifier = Modifier.widthIn(max = 560.dp))
        }
        onForget?.let { OutlinedButton(onClick = it) { Text(tr("ui.library.forget")) } }
    }
}

/** Les morceaux les plus montés, comptés dans les vidéos du dossier de sortie. */
@Composable
private fun Songs(videos: List<MadeVideo>, modifier: Modifier) {
    val songs = videos.mapNotNull { it.song?.title }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12)
    if (songs.isEmpty()) return
    val most = songs.first().value
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(tr("ui.style.songs"), style = MaterialTheme.typography.headlineSmall)
        songs.forEach { (song, count) ->
            Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(7.dp)).background(Palette.surface)) {
                Box(Modifier.fillMaxWidth(count.toFloat() / most).fillMaxHeight().background(Palette.surfaceHigh))
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(song, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(tr("ui.count.videos", "count" to count), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
                }
            }
        }
    }
}

@Composable
private fun CriteriaCard(state: TasteState) {
    val learned = state.learned
    Card {
        Text(tr("ui.taste.criteria.title"), style = MaterialTheme.typography.titleMedium)
        Text(
            if (learned.active) {
                tr("ui.taste.criteria.active", "count" to learned.choices, "before" to I18n.percent(learned.agreementBefore), "after" to I18n.percent(learned.agreementAfter))
            } else {
                tr("ui.taste.criteria.waiting", "count" to learned.choices, "needed" to TasteLearner.MIN_CHOICES)
            },
            style = MaterialTheme.typography.bodySmall,
            color = Palette.textMuted,
        )
        // Écart relatif au poids d'origine : ×4 (le plus fort permis) remplit la barre vers la droite, ×0,25 vers la gauche.
        learned.base.keys.sortedByDescending { learned.weights.getValue(it) / learned.base.getValue(it) }.forEach { k ->
            val ratio = learned.weights.getValue(k) / learned.base.getValue(k)
            val change = ratio - 1.0
            val side = if (change >= 0) change / (TasteLearner.MAX_FACTOR - 1) else change / (1 - TasteLearner.MIN_FACTOR)
            val value = if (abs(change) < 0.005) tr("ui.taste.unchanged") else tr("ui.taste.change", "sign" to (if (change > 0) "+" else "−"), "percent" to I18n.percent(abs(change)))
            BarRow(tr("ui.taste.criterion.$k"), side, value, muted = !learned.active)
        }
    }
}

@Composable
private fun GroupsCard(state: TasteState) {
    val groups = state.groups
    Card {
        Text(tr("ui.taste.groups.title"), style = MaterialTheme.typography.titleMedium)
        Text(
            if (groups.active) tr("ui.taste.groups.active", "count" to groups.edits)
            else tr("ui.taste.groups.waiting", "count" to groups.edits, "needed" to GroupTasteLearner.MIN_EDITS),
            style = MaterialTheme.typography.bodySmall,
            color = Palette.textMuted,
        )
        GroupTrait.entries.sortedByDescending { groups.bonus[it] ?: 0.0 }.forEach { t ->
            val bonus = groups.bonus[t]
            val actionsCount = groups.actions[t] ?: 0
            val value = when {
                actionsCount < GroupTasteLearner.MIN_ACTIONS -> tr("ui.taste.groups.few", "count" to actionsCount)
                bonus == null -> tr("ui.taste.groups.neutral")
                bonus > 0 -> tr("ui.taste.groups.prefer")
                else -> tr("ui.taste.groups.avoid")
            }
            BarRow(tr("ui.taste.trait.${t.key}"), (bonus ?: 0.0) / GroupTasteLearner.MAX_BONUS, value, muted = !groups.active)
        }
        Text(tr("ui.taste.groups.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
    }
}

@Composable
private fun ResetRow(taste: TasteUiState, state: TasteState, actions: UiActions) {
    if (state.choices == 0 && state.edits == 0) return
    if (!taste.confirmReset) {
        OutlinedButton(onClick = actions::askResetTaste) { Text(tr("ui.taste.reset")) }
        return
    }
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surfaceHigh, border = BorderStroke(1.dp, Palette.danger)) {
        Row(Modifier.padding(12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("ui.taste.reset.confirm", "count" to state.choices + state.edits), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = actions::cancelResetTaste) { Text(tr("ui.common.cancel")) }
            Button(onClick = actions::confirmResetTaste, colors = ButtonDefaults.buttonColors(containerColor = Palette.danger, contentColor = Palette.background)) { Text(tr("ui.taste.reset.yes")) }
        }
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surface) {
        Column(Modifier.padding(14.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

/**
 * Une ligne : le nom, une barre centrée ([side] de −1, tout à gauche, à 1, tout à droite : orange quand le goût pousse
 * vers le haut, cyan vers le bas) et sa lecture en mots. Grisée tant que l'apprentissage n'est pas actif.
 */
@Composable
private fun BarRow(label: String, side: Double, value: String, muted: Boolean) {
    val s = side.coerceIn(-1.0, 1.0).toFloat()
    val color = if (s >= 0) Palette.accent else Palette.cyan
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = if (muted) Palette.textMuted else Palette.text, modifier = Modifier.width(330.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.weight(1f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(Palette.surfaceHigh)) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterEnd) {
                if (s < 0) Box(Modifier.fillMaxWidth(-s).fillMaxHeight().background(if (muted) color.copy(alpha = 0.4f) else color))
            }
            Spacer(Modifier.width(2.dp).fillMaxHeight().background(Palette.outline))
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                if (s > 0) Box(Modifier.fillMaxWidth(s).fillMaxHeight().background(if (muted) color.copy(alpha = 0.4f) else color))
            }
        }
        Text(value, style = MaterialTheme.typography.bodySmall, color = if (muted) Palette.textMuted else Palette.text, modifier = Modifier.width(170.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Écran des goûts : [state] chargé (null pendant le chargement), confirmation de l'oubli, [resetDone] l'historique mis de côté. */
data class TasteUiState(
    val state: TasteState? = null,
    val confirmReset: Boolean = false,
    val resetDone: String? = null,
)
