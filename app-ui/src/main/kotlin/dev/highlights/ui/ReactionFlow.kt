package dev.highlights.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.serialization.toTimecode
import dev.highlights.montage.Reaction
import dev.highlights.montage.ReactionFinder
import dev.highlights.montage.ReactionKind
import dev.highlights.montage.ThumbnailStyle
import dev.highlights.pipeline.MomentPick
import dev.highlights.pipeline.ReactionCut
import dev.highlights.pipeline.ReactionVideoPlan
import dev.highlights.pipeline.ReactionsFound
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.math.ceil
import kotlin.time.Duration.Companion.seconds

/**
 * Le montage des réactions, parcours à lui (30/11, remplaçait la puce « Mes réactions » du montage kills, qui menait à
 * l'étape « sur la musique » et aux textes de kills) : [WHAT] pour où et quelles parties (micro séparé ou pas, dit
 * d'entrée), [REACTIONS] les réactions à cocher, [SOUND] musique de fond et finitions, [PREVIEW] aperçu et création.
 */
enum class ReactionStep { WHAT, REACTIONS, SOUND, PREVIEW }

/** Ce que donnera la vidéo des réactions ([dev.highlights.pipeline.HighlightPipeline.planReactionVideo]) : [loading], puis [plan] ou [error]. */
data class ReactionPlanUi(val loading: Boolean = true, val plan: ReactionVideoPlan? = null, val error: String? = null)

/** Partie entière : pas de réactions à cocher, l'étape 2 est sautée. */
internal val MontageUiState.wholeGame: Boolean get() = reactionCut == ReactionCut.FULL

/** Étapes du parcours, selon la forme de la vidéo. */
internal fun MontageUiState.reactionSteps(): List<ReactionStep> = ReactionStep.entries.filter { !(wholeGame && it == ReactionStep.REACTIONS) }

/** Musique passée à la vidéo : celle choisie si la musique est allumée, sinon aucune. */
internal val MontageUiState.reactionMusicPath: Path? get() = music.takeIf { reactionMusic }

/** Réactions des parties ouvertes : [loading] pendant la lecture du micro, puis [found] ou [error]. */
data class ReactionsUi(val loading: Boolean = true, val found: ReactionsFound? = null, val error: String? = null)

/** Une réaction à cocher : [key] l'identifie, [media] sa capture. */
data class FoundReaction(val key: String, val media: Path, val reaction: Reaction)

private fun reactionKey(media: Path, r: Reaction) = "${media.name}@${r.range.start.inWholeMilliseconds}"

/** Réactions montrées : toutes, ou espacées comme le montage les espacera ([ReactionFinder.spaced], même règle). */
internal fun MontageUiState.visibleReactions(): List<FoundReaction> {
    val f = found?.found ?: return emptyList()
    return f.games.flatMap { g ->
        val list = g.reactions.orEmpty()
        (if (reactionSpacing) ReactionFinder.spaced(list, f.spacing) else list).map { FoundReaction(reactionKey(g.media, it), g.media, it) }
    }
}

internal fun MontageUiState.chosenVisible(): List<FoundReaction> = visibleReactions().filter { it.key in chosen }

/** Les plus fortes qui tiennent dans la durée du montage (une réaction prend `perClip`), au moins trois. */
internal fun MontageUiState.strongest(): Set<String> {
    val f = found?.found ?: return emptySet()
    val room = maxDuration?.let { ceil(it / f.perClip).toInt() } ?: 10
    return visibleReactions().sortedByDescending { it.reaction.strength }.take(maxOf(3, room)).map { it.key }.toSet()
}

/** Réactions cochées : [chosen] pour la liste, et [MontageUiState.pick] pour le montage (une ancre de plan par réaction). */
internal fun MontageUiState.withChosen(keys: Set<String>): MontageUiState {
    val kept = copy(chosen = keys).chosenVisible()
    return copy(chosen = keys, pick = MomentPick(kept.groupBy { it.media.toAbsolutePath().normalize() }.mapValues { (_, l) -> l.map { it.reaction.range.start } }))
}

private fun stepKey(step: ReactionStep) = "ui.reactions.step." + step.name.lowercase()

@Composable
fun ReactionFlowContent(montage: MontageUiState, state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Surface(modifier, color = Palette.background) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ReactionHeader(montage, state, actions)
            LostCaptureCard(state, actions)
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (montage.reactionStep) {
                        ReactionStep.WHAT -> WhatReactions(montage, state, actions)
                        ReactionStep.REACTIONS -> ChooseReactions(montage, state, actions)
                        ReactionStep.SOUND -> SoundStep(montage, state, actions)
                        ReactionStep.PREVIEW -> ReactionPreview(montage, actions)
                    }
                }
                if (montage.reactionStep != ReactionStep.PREVIEW) YourReactionVideo(montage, state)
            }
            ReactionFooter(montage, actions)
        }
    }
}

@Composable
private fun ReactionHeader(montage: MontageUiState, state: UiState, actions: UiActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.width(260.dp)) {
            Text(tr("ui.reactions.title"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                tr("ui.reactions.games", "game" to montage.gameName, "count" to (state.session?.entries?.size ?: 0)),
                style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val steps = montage.reactionSteps()
            steps.forEachIndexed { n, step ->
                val on = step == montage.reactionStep
                val done = !on && step.ordinal <= montage.reached
                Text(
                    (if (done) "✓ " else "${n + 1}  ") + tr(stepKey(step)), style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    color = if (on) Palette.background else if (done) Palette.cyan else Palette.textMuted,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Palette.accent else Palette.surface)
                        .border(BorderStroke(1.dp, if (on) Palette.accent else Palette.outline), RoundedCornerShape(14.dp))
                        .clickable(enabled = !on && step.ordinal <= montage.reached) { actions.goMontageStep(step.name) }.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                if (step != ReactionStep.PREVIEW) Text("›", color = Palette.textMuted, fontSize = 18.sp)
            }
        }
        OutlinedButton(onClick = actions::closeMontage) { Text(tr("ui.common.close")) }
    }
}

@Composable
private fun ReactionFooter(montage: MontageUiState, actions: UiActions) {
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = actions::previousMontageStep, enabled = montage.reactionStep != ReactionStep.WHAT) { Text(tr("ui.flow.back")) }
            val chosen = montage.chosenVisible().size
            val hint = when (montage.reactionStep) {
                ReactionStep.WHAT -> tr("ui.flow.hint.what")
                ReactionStep.REACTIONS -> tr("ui.reactions.hint.choose")
                ReactionStep.SOUND -> tr("ui.reactions.hint.sound")
                ReactionStep.PREVIEW -> tr("ui.flow.hint.preview")
            }
            Text(hint, style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, modifier = Modifier.weight(1f))
            val canGo = when (montage.reactionStep) {
                ReactionStep.WHAT -> if (montage.wholeGame) montage.found?.loading == false else montage.visibleReactions().isNotEmpty()
                ReactionStep.REACTIONS -> chosen > 0
                ReactionStep.SOUND -> !montage.reactionMusic || montage.music != null
                ReactionStep.PREVIEW -> false
            }
            if (montage.reactionStep != ReactionStep.PREVIEW) Button(onClick = actions::nextMontageStep, enabled = canGo) { Text(tr("ui.flow.next")) }
        }
    }
}

/** Panneau « Ta vidéo » : pour où, réactions gardées, musique, durée prévue. */
@Composable
private fun YourReactionVideo(montage: MontageUiState, state: UiState) {
    Surface(Modifier.width(320.dp).fillMaxHeight(), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("ui.reactions.yours"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val preset = state.presets.firstOrNull { it.id == montage.preset }
            Fact(tr("ui.flow.fact.for"), preset?.name ?: montage.platform?.let { id -> state.platforms.firstOrNull { it.id == id }?.name } ?: tr("ui.flow.myWay"))
            val visible = montage.visibleReactions()
            val chosen = montage.chosenVisible()
            Fact(tr("ui.reactions.kind"), tr(if (montage.wholeGame) "ui.reactions.cut.full" else "ui.reactions.cut.bestOf"))
            if (!montage.wholeGame) {
                Fact(tr("ui.reactions.fact.kept"), if (montage.found?.loading != false) "…" else tr("ui.reactions.fact.keptValue", "count" to chosen.size, "total" to visible.size))
            }
            Fact(tr("ui.flow.music"), when {
                !montage.reactionMusic -> tr("ui.reactions.music.none")
                montage.music != null -> montage.music.fileName.toString().substringBeforeLast('.')
                else -> tr("ui.reactions.noSongYet")
            })
            val planned = montage.reactionPlan?.plan
            val perClip = montage.found?.found?.perClip
            if (planned != null) {
                Fact(tr("ui.reactions.fact.length"), I18n.duration(planned.duration))
            } else if (!montage.wholeGame && perClip != null && chosen.isNotEmpty()) {
                val length = (perClip * chosen.size).let { l -> montage.maxDuration?.let { minOf(it, l) } ?: l }
                Fact(tr("ui.reactions.fact.length"), "≈ " + I18n.duration(length))
            }
            val thumbs = (if (montage.wholeGame) visible else chosen).sortedByDescending { it.reaction.strength }.take(8)
            if (thumbs.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                thumbs.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        row.forEach { r -> ReactionThumb(montage.flowThumbs[r.key], Modifier.weight(1f).height(44.dp)) }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReactionThumb(path: Path?, modifier: Modifier, label: String? = null) {
    Box(modifier.clip(RoundedCornerShape(4.dp)).background(Color.Black)) {
        rememberImage(path)?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        label?.let { Text(it, fontSize = 10.sp, color = Color.White, modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 3.dp)) }
    }
}

// ------------------------------------------------------------------ 1. Quoi

@Composable
private fun WhatReactions(montage: MontageUiState, state: UiState, actions: UiActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        WhereCard(montage, state, actions)
        FlowCard(tr("ui.reactions.kind"), Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PickCard(tr("ui.reactions.cut.bestOf"), tr("ui.reactions.cut.bestOf.hint"), !montage.wholeGame, Modifier.weight(1f)) {
                    actions.updateMontage { it.copy(reactionCut = ReactionCut.BEST_OF, reactionPlan = null) }
                }
                PickCard(tr("ui.reactions.cut.full"), tr("ui.reactions.cut.full.hint"), montage.wholeGame, Modifier.weight(1f)) {
                    actions.updateMontage { it.copy(reactionCut = ReactionCut.FULL, reactionPlan = null) }
                }
            }
        }
        FlowCard(tr("ui.reactions.games.title"), Modifier.fillMaxWidth(), hint = tr("ui.reactions.games.hint")) {
            val found = montage.found
            when {
                found == null || found.loading -> Busy(tr("ui.reactions.searching"))
                found.error != null -> Text(found.error, color = Palette.danger, style = MaterialTheme.typography.bodySmall)
                else -> {
                    val f = found.found ?: return@FlowCard
                    val visible = montage.visibleReactions()
                    f.games.forEach { g ->
                        val own = visible.filter { it.media == g.media }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(g.media.name.substringBeforeLast('.'), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when {
                                        !g.hasMic -> tr("ui.reactions.game.ignored")
                                        own.isEmpty() -> tr("ui.reactions.game.none")
                                        else -> tr("ui.reactions.game.found", "count" to own.size, "rise" to I18n.fixed(own.maxOf { it.reaction.rise }, 0))
                                    },
                                    style = MaterialTheme.typography.bodySmall, color = Palette.textMuted,
                                )
                            }
                            Badge(if (g.hasMic) tr("ui.reactions.mic") else tr("ui.reactions.noMic"), good = g.hasMic)
                        }
                    }
                    if (f.games.any { !it.hasMic }) {
                        Surface(shape = RoundedCornerShape(8.dp), color = Palette.danger.copy(alpha = 0.08f), border = BorderStroke(1.dp, Palette.danger.copy(alpha = 0.35f))) {
                            Text(tr("ui.reactions.noMic.why"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                        }
                    }
                    if (visible.isEmpty()) Text(tr(if (f.games.none { it.hasMic }) "ui.reactions.none.noMic" else "ui.reactions.none"), color = Palette.accent, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        FormatsCard(montage, state, actions, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun Badge(text: String, good: Boolean) {
    val color = if (good) Palette.success else Palette.danger
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = color,
        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(color.copy(alpha = 0.14f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

// ------------------------------------------------------------------ 2. Tes réactions

@Composable
private fun ChooseReactions(montage: MontageUiState, state: UiState, actions: UiActions) {
    val visible = montage.visibleReactions()
    val max = visible.maxOfOrNull { it.reaction.strength }?.takeIf { it > 0 } ?: 1.0
    Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(tr("ui.reactions.list.title"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(tr("ui.reactions.list.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                }
                FlowChip(tr("ui.reactions.pick.strongest"), false) { actions.chooseReactions("strongest") }
                FlowChip(tr("ui.reactions.pick.all"), false) { actions.chooseReactions("all") }
                FlowChip(tr("ui.reactions.pick.none"), false) { actions.chooseReactions("none") }
            }
            val multiple = (montage.found?.found?.games?.count { it.hasMic } ?: 0) > 1
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                // Les plus fortes en tête : celles cochées d'office sont là ; le montage les remet dans l'ordre des parties.
                items(visible.sortedByDescending { it.reaction.strength }, key = { it.key }) { r -> ReactionRow(r, r.key in montage.chosen, montage.flowThumbs[r.key], r.reaction.strength / max, multiple, actions) }
            }
            FlowSwitch(tr("ui.reactions.spacing"), montage.reactionSpacing, tr("ui.reactions.spacing.hint", "duration" to I18n.duration(montage.found?.found?.spacing ?: 8.seconds))) { v ->
                actions.updateMontage { it.copy(reactionSpacing = v).let { m -> m.withChosen(m.chosen) }.copy(planDirty = true) }
            }
        }
    }
}

@Composable
private fun ReactionRow(r: FoundReaction, on: Boolean, thumb: Path?, force: Double, multiple: Boolean, actions: UiActions) {
    val reaction = r.reaction
    Surface(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { actions.toggleReaction(r.key) },
        shape = RoundedCornerShape(8.dp), color = if (on) Palette.surfaceHigh else Palette.surface, border = BorderStroke(1.dp, if (on) Palette.accent.copy(alpha = 0.6f) else Palette.outline),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Checkbox(checked = on, onCheckedChange = { actions.toggleReaction(r.key) })
            ReactionThumb(thumb, Modifier.size(112.dp, 63.dp), reaction.range.start.toTimecode().substringBefore('.'))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(tr("ui.reactions.rise", "rise" to I18n.fixed(reaction.rise, 0)), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = if (on) Palette.accent else Palette.textMuted)
                    Text(kindLabel(reaction.kind), style = MaterialTheme.typography.bodyMedium, color = if (on) Palette.text else Palette.textMuted)
                    reaction.cause?.let { Text(tr("ui.reactions.after", "event" to eventsLabel(mapOf(it to 1))), style = MaterialTheme.typography.bodySmall, color = Palette.cyan) }
                }
                Text(
                    // Un éclat dure souvent moins d'une seconde : « 0 s » n'apprendrait rien.
                    listOfNotNull(r.media.name.substringBeforeLast('.').takeIf { multiple }, reaction.range.length.takeIf { it >= 1.seconds }?.let(I18n::duration)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box(Modifier.width(110.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Palette.outline)) {
                Box(Modifier.fillMaxWidth(force.toFloat().coerceIn(0.05f, 1f)).fillMaxHeight().background(if (on) Palette.accent else Palette.textMuted))
            }
            OutlinedButton(onClick = { actions.playReaction(r.key) }) { Text(tr("ui.reactions.listen")) }
        }
    }
}

private fun kindLabel(kind: ReactionKind) = tr("ui.reactions.kind." + kind.name.lowercase())

// ------------------------------------------------------------------ 3. Son et finitions

@Composable
private fun SoundStep(montage: MontageUiState, state: UiState, actions: UiActions) {
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowCard(tr("ui.flow.whichMusic"), hint = tr("ui.reactions.music.hint")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickCard(tr("ui.reactions.music.none"), tr("ui.reactions.music.none.hint"), !montage.reactionMusic, Modifier.weight(1f)) {
                        actions.updateMontage { it.copy(reactionMusic = false, reactionPlan = null) }
                    }
                    PickCard(tr("ui.flow.thisSong"), montage.music?.fileName?.toString() ?: tr("ui.montage.noTrack"), montage.reactionMusic, Modifier.weight(1f)) {
                        actions.updateMontage { it.copy(reactionMusic = true, useLibrary = false, reactionPlan = null) }
                    }
                }
                if (montage.reactionMusic) {
                    OutlinedButton(onClick = actions::chooseMusic) { Text(tr(if (montage.music == null) "ui.flow.chooseSong" else "ui.flow.changeSong")) }
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowCard(tr("ui.reactions.finishing")) {
                Text(tr("ui.reactions.captions"), style = MaterialTheme.typography.bodyMedium)
                Text(tr("ui.reactions.captions.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                Text(tr("ui.reactions.noEffects"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                FlowSwitch(tr("ui.flow.cards.on"), state.introCards.enabled, tr("ui.flow.cards.hint")) { v -> actions.setIntroEnabled(v); actions.updateMontage { it.copy(reactionPlan = null) } }
                OutlinedButton(onClick = actions::openIntro, enabled = state.config is ConfigStatus.Ready) { Text(tr("ui.flow.cards.edit")) }
            }
        }
    }
}

// ------------------------------------------------------------------ 4. Aperçu

@Composable
private fun ReactionPreview(montage: MontageUiState, actions: UiActions) {
    val planned = montage.reactionPlan
    val plan = planned?.plan
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Surface(Modifier.width(340.dp).fillMaxHeight(), shape = RoundedCornerShape(12.dp), color = Color.Black, border = BorderStroke(1.dp, Palette.outline)) {
            val first = (if (montage.wholeGame) montage.visibleReactions() else montage.chosenVisible()).maxByOrNull { it.reaction.strength }
            rememberImage(first?.let { montage.flowThumbs[it.key] })?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowCard(tr("ui.flow.youGet"), Modifier.weight(1f).fillMaxWidth()) {
                planned?.error?.let { Text(it, color = Palette.danger, style = MaterialTheme.typography.bodySmall) }
                if (plan == null) {
                    if (planned?.error == null) Busy(tr("ui.reactions.planning"))
                } else {
                    Text("· " + tr("ui.reactions.youGet.length", "length" to I18n.duration(plan.duration)), style = MaterialTheme.typography.bodyMedium)
                    // Partie entière : un seul « moment » (la partie), le chiffre n'apprend rien.
                    if (!montage.wholeGame) Text("· " + tr("ui.reactions.youGet.moments","moments" to plan.moments, "shots" to plan.shots), style = MaterialTheme.typography.bodyMedium)
                    if (plan.removed.isPositive()) Text("· " + tr("ui.reactions.youGet.removed", "length" to I18n.duration(plan.removed)), style = MaterialTheme.typography.bodyMedium)
                    Text("· " + tr("ui.reactions.youGet.captions"), style = MaterialTheme.typography.bodyMedium)
                    Text("· " + tr("ui.reactions.youGet.music", "music" to (montage.reactionMusicPath?.fileName?.toString()?.substringBeforeLast('.') ?: tr("ui.reactions.music.none"))), style = MaterialTheme.typography.bodyMedium)
                    val chosen = montage.chosenVisible().size
                    if (!montage.wholeGame && plan.moments < chosen) Text(tr("ui.reactions.youGet.fit", "count" to plan.moments, "chosen" to chosen), style = MaterialTheme.typography.bodySmall, color = Palette.accent)
                }
                Spacer(Modifier.weight(1f))
                Text(tr("ui.flow.changeSomething"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
            }
            Surface(shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.accent)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr("ui.flow.thumbnail"), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FlowChip(tr("ui.flow.thumbnail.none"), !montage.thumbnail) { actions.updateMontage { it.copy(thumbnail = false) } }
                            for (style in ThumbnailStyle.entries) {
                                FlowChip(tr("ui.flow.thumbnail.${style.name.lowercase()}"), montage.thumbnail && montage.thumbnailStyle == style) {
                                    actions.updateMontage { it.copy(thumbnail = true, thumbnailStyle = style) }
                                }
                            }
                        }
                    }
                    Button(onClick = actions::createMontage, enabled = plan != null && (montage.formats.isNotEmpty() || montage.platform != null), modifier = Modifier.height(52.dp)) {
                        Text(tr("ui.flow.create"), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
