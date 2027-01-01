package dev.highlights.ui

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.EveningStats
import dev.highlights.pipeline.GameStats
import dev.highlights.pipeline.PlaySession
import dev.highlights.pipeline.Statistics
import java.time.ZoneId

/**
 * Statistiques d'un jeu : le record en titre, les chiffres de toutes les parties, puis une barre par partie (kills vers
 * le haut, morts vers le bas). Cliquer une barre montre la partie à droite.
 */
@Composable
fun StatsView(stats: StatsState, state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        val evenings = stats.shown
        val parts = evenings.flatMap { e -> e.parts.map { e to it } }.sortedBy { it.second.start }
        val record = parts.maxByOrNull { it.second.kills }?.takeIf { it.second.kills > 0 }
        ScreenTitle(
            record?.let { (e, p) -> tr("ui.stats.record", "kills" to tr("ui.count.kills", "count" to p.kills), "date" to I18n.date((p.start ?: e.date.atStartOfDay(ZoneId.systemDefault()).toInstant()).atZone(ZoneId.systemDefault()), "format.date.dayLong")) } ?: tr("ui.nav.stats"),
        ) {
            if (stats.gameNames.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { stats.gameNames.forEach { name -> FilterChip(stats.selectedGame == name, { actions.setStatsGame(name) }, { Text(name, maxLines = 1) }) } }
        }
        if (stats.loading || evenings.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (stats.loading) CircularProgressIndicator()
                else Text(tr("ui.stats.empty"), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, textAlign = TextAlign.Center, modifier = Modifier.width(460.dp))
            }
            return@Column
        }
        Totals(evenings)
        val outdated = evenings.flatMap { e -> e.games.filter { it.outdated } }
        if (outdated.isNotEmpty()) {
            val unknown = outdated.count { it.clutches == null }
            OutdatedNotice(if (unknown > 0) tr("ui.stats.outdatedClutches", "count" to outdated.size, "unknown" to unknown) else tr("ui.stats.outdated", "count" to outdated.size), actions, enabled = state.job == null)
        }
        var chosen by remember(stats.selectedGame) { mutableStateOf<PlaySession?>(null) }
        // Le record d'abord, même plus vieux que les barres visibles.
        val shown = parts.firstOrNull { it.second == chosen } ?: record ?: parts.last()
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("ui.stats.chartTitle"), style = MaterialTheme.typography.headlineSmall)
                key(stats.selectedGame) { Bars(parts.map { it.second }, shown.second, Modifier.weight(1f)) { chosen = it } }
            }
            GamePanel(shown.first, shown.second, state, actions)
        }
    }
}

/** Parties analysées avec d'anciens réglages, et le bouton qui les réanalyse (statistiques et moments). */
@Composable
internal fun OutdatedNotice(text: String, actions: UiActions, enabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = actions::refreshOutdated, enabled = enabled) { Text(tr("ui.stats.refresh")) }
    }
}

/** Parties visibles à la fois dans le graphique : au-delà, les dates ne tiennent plus et il défile. */
private const val CHART_GAMES = 16

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Totals(evenings: List<EveningStats>) {
    val all = EveningStats(evenings.first().date, evenings.first().game, evenings.flatMap { it.games })
    // Une séance de clips compte pour une partie (voir EveningStats.parts).
    val parts = evenings.sumOf { it.parts.size }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(44.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Total("${all.kills}", tr("ui.stats.kills"), Palette.accent)
        Total(decimal(all.killsPerGame), tr("ui.stats.perGame"))
        all.kd?.let { Total(decimal(it), tr("ui.stats.kd")) }
        all.headshotRate?.let { Total(I18n.percent(it), tr("ui.stats.headshots")) }
        all.bestRound?.takeIf { it > 0 }?.let { Total("$it", tr("ui.stats.bestRound")) }
        Total("$parts", tr("ui.stats.games"))
    }
}

@Composable
private fun Total(value: String, label: String, color: Color = Palette.text) {
    Column {
        Text(value, style = display(60.sp), color = color)
        Text(label, style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted)
    }
}

/** Une barre par partie, de la plus ancienne à la plus récente ; rien en bas quand les morts ne sont pas connues. */
@Composable
private fun Bars(parts: List<PlaySession>, shown: PlaySession, modifier: Modifier, onChoose: (PlaySession) -> Unit) {
    val deaths = parts.map { p -> p.deaths }
    // Même échelle des deux côtés : une barre de kills plus longue que celle des morts veut dire un bon K/D.
    val most = (parts.map { it.kills } + deaths.filterNotNull()).max().coerceAtLeast(1)
    val up = parts.maxOf { it.kills }.coerceAtLeast(1)
    val down = deaths.filterNotNull().maxOrNull() ?: 0
    val zone = ZoneId.systemDefault()
    // L'écart entre les barres est à l'intérieur des colonnes : la date, plus large que sa barre dans une petite fenêtre, peut le prendre.
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Une ou deux parties : des barres, pas des pavés sur toute la largeur.
        val column = (maxWidth / parts.size.coerceAtMost(CHART_GAMES)).coerceAtMost(96.dp)
        // Ouvert sur les plus récentes ; les soirées plus anciennes (et leur récap) sont à gauche.
        val list = rememberLazyListState(initialFirstVisibleItemIndex = (parts.size - CHART_GAMES).coerceAtLeast(0))
        Column {
            LazyRow(Modifier.weight(1f).fillMaxWidth(), state = list) {
                itemsIndexed(parts) { i, p ->
                    val on = p == shown
                    val source = remember { MutableInteractionSource() }
                    val hovered by source.collectIsHoveredAsState()
                    Column(
                        Modifier.width(column).fillMaxHeight().clip(RoundedCornerShape(8.dp)).background(if (hovered) Palette.surface else Color.Transparent)
                        .hoverable(source).clickable(role = Role.Button) { onChoose(p) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // Les deux moitiés se partagent la hauteur selon la plus longue barre de chacune ; le chiffre a sa place à part.
                        Column(Modifier.weight(up.toFloat() + most * 0.12f).padding(horizontal = 6.dp), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                            val share = (p.kills.toFloat() / up).coerceAtLeast(0.01f)
                            if (share < 0.999f) Spacer(Modifier.weight(1f - share))
                            Text("${p.kills}", style = display(23.sp), modifier = Modifier.padding(bottom = 3.dp))
                            Box(Modifier.weight(share).fillMaxWidth().clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp)).background(if (on) Palette.accent else Palette.cyan))
                        }
                        Text(
                            p.start?.let { I18n.date(it.atZone(zone), "format.date.dayMonth") } ?: "–", style = MaterialTheme.typography.labelSmall,
                            color = if (on) Palette.text else Palette.textMuted, fontWeight = if (on) FontWeight.Bold else null, maxLines = 1, softWrap = false,
                            modifier = Modifier.padding(vertical = 5.dp).wrapContentWidth(unbounded = true),
                        )
                        if (down > 0) Column(Modifier.weight(down.toFloat() + most * 0.12f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            deaths[i]?.let { d ->
                                val share = (d.toFloat() / down).coerceAtLeast(0.01f)
                                Box(Modifier.weight(share).fillMaxWidth().clip(RoundedCornerShape(bottomStart = 5.dp, bottomEnd = 5.dp)).background(Palette.outline))
                                Text("$d", style = display(17.sp), color = Palette.textMuted, modifier = Modifier.padding(top = 4.dp))
                                if (share < 0.999f) Spacer(Modifier.weight(1f - share))
                            }
                        }
                    }
                }
            }
            if (parts.size > CHART_GAMES) HorizontalScrollbar(
                rememberScrollbarAdapter(list), Modifier.fillMaxWidth().padding(top = 6.dp),
                style = LocalScrollbarStyle.current.copy(unhoverColor = Palette.outline, hoverColor = Palette.textMuted),
            )
        }
    }
}

/** Morts d'une séance : connues seulement si elles le sont dans chacune de ses captures. */
private val PlaySession.deaths: Int? get() = games.mapNotNull { it.deaths }.takeIf { it.size == games.size }?.sum()

/** La partie choisie : son image, ses chiffres, et de quoi l'ouvrir ou faire le récap de sa soirée. */
@Composable
private fun GamePanel(evening: EveningStats, part: PlaySession, state: UiState, actions: UiActions) {
    val streaks = remember(state.streaks) { state.streaks.groupBy { it.sessionFile } }
    val one = EveningStats(evening.date, evening.game, part.games)
    val files = part.games.map { it.sessionFile }
    BoxWithConstraints(Modifier.width(300.dp)) {
        // Petite fenêtre : les chiffres passent avant l'image.
        val picture = maxHeight >= 480.dp
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.surface)) {
            if (picture) WallPicture(pictureOf(files, streaks), state.pictures, actions, Modifier.fillMaxWidth().height(160.dp))
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 18.dp, top = 18.dp, end = 18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                val at = part.start?.atZone(ZoneId.systemDefault())
                Text(
                    at?.let { I18n.date(it, "format.date.long") + tr("format.listComma") + I18n.date(it, "format.time") }?.replaceFirstChar { it.titlecase(I18n.locale) } ?: tr("ui.search.unknownDate"),
                    style = MaterialTheme.typography.titleLarge,
                )
                if (part.clips) Text(tr("ui.library.clipsTitle", "count" to part.games.size, "game" to part.game), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
                listOfNotNull(
                    tr("ui.stats.kills") to "${part.kills}",
                    part.deaths?.let { tr("ui.stats.deaths") to "$it" },
                    one.kd?.takeIf { part.deaths != null }?.let { tr("ui.stats.kd") to decimal(it) },
                    one.headshotRate?.let { tr("ui.stats.headshots") to I18n.percent(it) },
                    one.bestRound?.takeIf { it > 0 }?.let { tr("ui.stats.bestRound") to tr("ui.count.kills", "count" to it) },
                    multiKillsLabel(one.multiKills, one.aces, one.clutches).takeIf { it.isNotEmpty() }?.let { tr("ui.stats.streaks") to it },
                    tr("ui.stats.duration") to I18n.duration(one.playTime),
                ).forEach { (label, value) -> StatFact(label, value) }
            }
            // Hors du défilement : toujours visibles, même dans une petite fenêtre.
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Button(onClick = { actions.openLibraryItems(files) }, enabled = state.job == null, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.search.openGame")) }
                // Récap de la soirée : passe par la file des traitements, comme un export.
                OutlinedButton(onClick = { actions.recapEvening(evening.date.toString(), evening.games.first().profileId) }, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.stats.recap")) }
            }
        }
    }
}

@Composable
private fun StatFact(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.End, modifier = Modifier.weight(1.4f, fill = false))
        }
        HorizontalDivider(color = Palette.outline)
    }
}

/** « 2 doublés, 1 triplé, 1 ace » : du plus petit multi-kill au plus gros, puis aces et clutchs. */
internal fun multiKillsLabel(multi: Map<Int, Int>, aces: Int, clutches: Int?): String = buildList {
    multi.toSortedMap().forEach { (size, n) -> if (size >= 2) add(tr("youtube.count.multi${size.coerceAtMost(5)}", "count" to n)) }
    if (aces > 0) add(tr("youtube.count.ace", "count" to aces))
    if (clutches != null && clutches > 0) add(tr("youtube.count.clutch", "count" to clutches))
}.joinToString(tr("format.listComma"))

private fun decimal(v: Double) = I18n.fixed(v, 1)

/** Statistiques affichées : parties chargées, jeu choisi (le plus joué par défaut). */
data class StatsState(
    val loading: Boolean = true,
    val games: List<GameStats> = emptyList(),
    val game: String? = null,
) {
    /** Toutes les soirées, par jeu, la plus récente d'abord. */
    val evenings: List<EveningStats> by lazy { Statistics.evenings(games) }

    /** Jeux présents, le plus joué d'abord. */
    val gameNames: List<String> by lazy { evenings.groupBy { it.game }.entries.sortedByDescending { e -> e.value.sumOf { it.games.size } }.map { it.key } }

    val selectedGame: String? get() = game?.takeIf { it in gameNames } ?: gameNames.firstOrNull()

    val shown: List<EveningStats> get() = evenings.filter { it.game == selectedGame }
}
