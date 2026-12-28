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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.model.EditStyle
import dev.highlights.core.model.aspectLabel

/**
 * Le parcours « Meilleurs moments » (30/11 : il remplace les réglages du panneau de gauche et la barre d'export) :
 * [WHAT] pour où, style et formats ; [MOMENTS] quels moments (la liste à cocher et retoucher) ; [FINISHING] début et
 * fin, miniature ; [PREVIEW] ce qu'on obtient, puis « Créer la vidéo ».
 */
enum class MomentsStep { WHAT, MOMENTS, FINISHING, PREVIEW }

@Composable
fun MomentsFlowWindow(step: MomentsStep, state: UiState, session: SessionState, actions: UiActions) {
    DialogWindow(
        onCloseRequest = actions::closeMoments,
        state = rememberDialogState(size = DpSize(1360.dp, 900.dp)),
        title = tr("ui.moments.title"),
    ) {
        HighlightsTheme { MomentsFlowContent(step, state, session, actions, Modifier.fillMaxSize()) }
    }
}

@Composable
fun MomentsFlowContent(step: MomentsStep, state: UiState, session: SessionState, actions: UiActions, modifier: Modifier = Modifier) {
    Surface(modifier, color = Palette.background) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MomentsHeader(step, state, session, actions)
            LostCaptureCard(state, actions)
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    when (step) {
                        MomentsStep.WHAT -> WhatMoments(state, actions)
                        MomentsStep.MOMENTS -> ChooseMoments(state, session, actions)
                        MomentsStep.FINISHING -> MomentsFinishing(state, actions)
                        MomentsStep.PREVIEW -> MomentsPreview(state, session, actions)
                    }
                }
                if (step != MomentsStep.MOMENTS) YourMomentsVideo(state, session)
            }
            MomentsFooter(step, state, actions)
        }
    }
}

private fun stepKey(step: MomentsStep) = "ui.moments.step." + step.name.lowercase()

@Composable
private fun MomentsHeader(step: MomentsStep, state: UiState, session: SessionState, actions: UiActions) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Column(Modifier.width(260.dp)) {
            Text(tr("ui.moments.title"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(tr("ui.moments.games", "count" to session.entries.size, "moments" to session.highlights.size), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        }
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MomentsStep.entries.forEach { s ->
                val on = s == step
                val done = s.ordinal < step.ordinal
                Text(
                    (if (done) "✓ " else "${s.ordinal + 1}  ") + tr(stepKey(s)), style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                    color = if (on) Palette.background else if (done) Palette.cyan else Palette.textMuted,
                    modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(if (on) Palette.accent else Palette.surface)
                        .border(BorderStroke(1.dp, if (on) Palette.accent else Palette.outline), RoundedCornerShape(14.dp))
                        .clickable(enabled = !on) { actions.goMomentsStep(s.name) }.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                if (s != MomentsStep.PREVIEW) Text("›", color = Palette.textMuted, fontSize = 18.sp)
            }
        }
        OutlinedButton(onClick = actions::closeMoments) { Text(tr("ui.common.close")) }
    }
}

@Composable
private fun MomentsFooter(step: MomentsStep, state: UiState, actions: UiActions) {
    Surface(shape = RoundedCornerShape(10.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { MomentsStep.entries.getOrNull(step.ordinal - 1)?.let { actions.goMomentsStep(it.name) } }, enabled = step != MomentsStep.WHAT) { Text(tr("ui.flow.back")) }
            Text(tr("ui.moments.hint." + step.name.lowercase()), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, modifier = Modifier.weight(1f))
            if (step != MomentsStep.PREVIEW) {
                val canGo = step != MomentsStep.MOMENTS || (state.session?.enabledCount ?: 0) > 0
                Button(onClick = { actions.goMomentsStep(MomentsStep.entries[step.ordinal + 1].name) }, enabled = canGo) { Text(tr("ui.flow.next")) }
            }
        }
    }
}

/** Panneau « Ta vidéo » : pour où, style, formats, moments gardés, durée. */
@Composable
private fun YourMomentsVideo(state: UiState, session: SessionState) {
    Surface(Modifier.width(320.dp).fillMaxHeight(), shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("ui.reactions.yours"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val settings = state.settings
            val preset = state.presets.firstOrNull { it.id == settings.preset }
            Fact(tr("ui.flow.fact.for"), preset?.name ?: settings.platform?.let { id -> state.platforms.firstOrNull { it.id == id }?.name } ?: tr("ui.flow.myWay"))
            Fact(tr("ui.flow.fact.style"), styleName(settings.style))
            Fact(tr("ui.flow.fact.formats"), formatsLabel(state))
            Fact(tr("ui.moments.fact.kept"), tr("ui.reactions.fact.keptValue", "count" to session.enabledCount, "total" to session.highlights.size))
            Fact(tr("ui.reactions.fact.length"), I18n.duration(session.enabledDuration))
            val thumbs = session.segments.filter { it.highlight.enabled }.take(8)
            if (thumbs.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                thumbs.chunked(4).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        row.forEach { s ->
                            Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black)) {
                                rememberImage(session.thumbnailOf(s))?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

private fun styleName(style: EditStyle) = tr(if (style == EditStyle.STORY) "ui.moments.style.story" else "ui.moments.style.simple")

private fun formatsLabel(state: UiState): String {
    val platform = state.platforms.firstOrNull { it.id == state.settings.platform }
    return platform?.let { "${it.name} (${it.format.label})" } ?: state.settings.orderedFormats.joinToString(" + ") {
        when (it) {
            dev.highlights.core.model.OutputFormat.SOURCE -> state.source?.media?.video?.let { v -> aspectLabel(v.width, v.height) } ?: tr("format.source.short")
            else -> it.label
        }
    }.ifEmpty { tr("ui.export.noFormat") }
}

// ------------------------------------------------------------------ 1. Quoi

@Composable
private fun WhatMoments(state: UiState, actions: UiActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowCard(tr("ui.flow.where"), hint = tr("ui.flow.where.hint")) { ExportBarPresets(state, actions) }
        FlowCard(tr("ui.flow.style")) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PickCard(tr("ui.moments.style.story"), tr("ui.moments.style.story.hint"), state.settings.style == EditStyle.STORY, Modifier.weight(1f)) { actions.setStyle(EditStyle.STORY) }
                PickCard(tr("ui.moments.style.simple"), tr("ui.moments.style.simple.hint"), state.settings.style == EditStyle.SIMPLE, Modifier.weight(1f)) { actions.setStyle(EditStyle.SIMPLE) }
            }
        }
        FlowCard(tr("ui.flow.formats"), Modifier.fillMaxWidth()) { FormatSettings(state, actions) }
    }
}

// ------------------------------------------------------------------ 2. Les moments

@Composable
private fun ChooseMoments(state: UiState, session: SessionState, actions: UiActions) {
    // Réglages et courbe défilent avec la liste : sinon il ne restait la place que d'un moment et demi.
    SegmentList(session, state, actions, Modifier.fillMaxSize()) {
        item(key = "settings") {
            Surface(shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.outline)) {
                Box(Modifier.fillMaxWidth().padding(14.dp)) { MomentTargetSettings(state, actions) }
            }
        }
        item(key = "timeline") { TimelineCard(session, state.settings.threshold, actions, playhead = state.player?.takeIf { it.entry == session.shownEntry }?.position) }
        item(key = "count") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("ui.moments.kept", "count" to session.enabledCount, "total" to session.highlights.size, "duration" to I18n.duration(session.enabledDuration)),
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { actions.setAllSegments(true) }, enabled = session.highlights.isNotEmpty()) { Text(tr("ui.session.checkAll")) }
                TextButton(onClick = { actions.setAllSegments(false) }, enabled = session.highlights.isNotEmpty()) { Text(tr("ui.session.uncheckAll")) }
            }
        }
    }
}

// ------------------------------------------------------------------ 3. Finitions

@Composable
private fun MomentsFinishing(state: UiState, actions: UiActions) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowCard(tr("ui.flow.cards")) { IntroSection(state, actions) }
        FlowCard(tr("ui.flow.thumbnail")) {
            FlowSwitch(tr("ui.moments.thumbnail"), state.settings.thumbnail, tr("ui.moments.thumbnail.hint")) { v -> actions.updateExportSettings { it.copy(thumbnail = v) } }
        }
        if (state.settings.style == EditStyle.STORY) FlowCard(tr("ui.moments.story")) {
            Text(tr("ui.moments.story.hint"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        }
    }
}

// ------------------------------------------------------------------ 4. Aperçu

@Composable
private fun MomentsPreview(state: UiState, session: SessionState, actions: UiActions) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowCard(tr("ui.flow.youGet"), Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text("· " + tr("ui.moments.youGet.moments", "count" to session.enabledCount, "duration" to I18n.duration(session.enabledDuration)), style = MaterialTheme.typography.bodyMedium)
            Text("· " + tr("ui.moments.youGet.style", "style" to styleName(state.settings.style)), style = MaterialTheme.typography.bodyMedium)
            Text("· " + tr("ui.moments.youGet.formats", "formats" to formatsLabel(state)), style = MaterialTheme.typography.bodyMedium)
            if (session.multiple) Text("· " + tr("ui.export.videosInOrder", "count" to session.entries.size), style = MaterialTheme.typography.bodyMedium)
            Text(tr("ui.moments.order"), style = MaterialTheme.typography.labelLarge, color = Palette.textMuted)
            val order = MomentRetouch.montageOrder(session)
            // Quatre par rangée, en grand : on reconnaît chaque moment (petites, elles laissaient la carte vide).
            order.take(MAX_ORDER).chunked(ORDER_COLUMNS).forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEachIndexed { c, s ->
                        Box(Modifier.weight(1f).height(118.dp).clip(RoundedCornerShape(4.dp)).background(Color.Black)) {
                            rememberImage(session.thumbnailOf(s))?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            Text("${r * ORDER_COLUMNS + c + 1}", fontSize = 11.sp, color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 4.dp))
                        }
                    }
                    repeat(ORDER_COLUMNS - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            if (order.size > MAX_ORDER) Text("+${order.size - MAX_ORDER}", color = Palette.textMuted)
            Text(tr("ui.flow.changeSomething"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
        }
        Surface(shape = RoundedCornerShape(12.dp), color = Palette.surface, border = BorderStroke(1.dp, Palette.accent)) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(tr("ui.moments.create.hint"), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted, modifier = Modifier.weight(1f))
                Button(onClick = { actions.export(); actions.closeMoments() }, enabled = state.canExport, modifier = Modifier.height(52.dp)) {
                    Text(tr("ui.flow.create"), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** Ordre des moments à l'aperçu : quatre par rangée, trois rangées au plus (le reste compté). */
private const val ORDER_COLUMNS = 4
private const val MAX_ORDER = 12
