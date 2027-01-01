package dev.highlights.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.FoundMoment
import dev.highlights.pipeline.MomentQuery
import dev.highlights.pipeline.Statistics
import java.time.LocalDate
import java.time.ZoneId

/** Période de la recherche, en soirées. */
enum class SearchPeriod(val days: Long?) {
    WEEK(7), MONTH(30), ALL(null),
    ;

    val label: String get() = days?.let { tr("ui.search.days", "count" to it.toInt()) } ?: tr("ui.search.allTime")
}

/**
 * Moments (séries de kills) des parties analysées : chargés une fois ([moments], les plus grosses séries d'abord),
 * filtrés à la volée. Les moments choisis ([picks], par [key]) font le montage kills ; changer de filtre ne les retire pas.
 */
data class SearchState(
    val loading: Boolean = true,
    val moments: List<FoundMoment> = emptyList(),
    val game: String? = null,
    val period: SearchPeriod = SearchPeriod.ALL,
    val minKills: Int = 1,
    val ace: Boolean = false,
    val clutch: Boolean = false,
    val headshots: Boolean = false,
    val oneTaps: Boolean = false,
    /** Moments choisis. Au chargement, les triplés et plus : tout cocher mettait chaque kill isolé dans le montage. */
    val picks: Set<String> = emptySet(),
) {
    /** Moments lus : la première fois, pose aussi le choix et le filtre de départ ; relus, garde ceux de l'utilisateur. */
    fun loaded(found: List<FoundMoment>): SearchState {
        val sorted = found.sortedWith(compareByDescending<FoundMoment> { it.kills.size }.thenByDescending { it.playedAt })
        if (!loading) return copy(moments = sorted)
        return copy(
            loading = false, moments = sorted, picks = sorted.filter { it.kills.size >= STRONG }.map(::key).toSet(),
            minKills = if (sorted.any { it.kills.size >= 2 }) 2 else 1,
        )
    }

    fun query(today: LocalDate = Statistics.eveningOf(java.time.Instant.now())) =
        MomentQuery(game, period.days?.let { today.minusDays(it - 1) }, null, minKills, ace, clutch, headshots, oneTaps)

    val results: List<FoundMoment> get() = query().let { q -> moments.filter { q.matches(it) } }
    val picked: List<FoundMoment> get() = moments.filter { key(it) in picks }

    /** Nombre de résultats si on demandait au moins [kills] kills, les autres filtres inchangés. */
    fun countFrom(kills: Int): Int = copy(minKills = kills).results.size

    /** Parties des résultats analysées avec d'anciens réglages : la recherche montre leurs kills tels quels. */
    val outdated: Int get() = results.filter { it.outdated }.distinctBy { it.sessionFile }.size

    /** Jeux présents dans les parties analysées, le plus riche en moments d'abord. */
    val games: List<Pair<String, String>>
        get() = moments.groupBy { it.profileId to it.game }.entries.sortedByDescending { it.value.size }.map { it.key }

    companion object {
        private const val STRONG = 3

        fun key(m: FoundMoment) = "${m.sessionFile}@${m.kills.first().inWholeMilliseconds}"
    }
}

/**
 * Les moments : un mur de séries de kills de toutes les parties, de la plus grosse à la plus petite. Un clic met la série
 * dans la prochaine vidéo, comme une partie sur l'accueil.
 */
@Composable
fun MomentsWallView(search: SearchState, state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ScreenTitle(tr("ui.streaks.title"), tr("ui.streaks.hint"))
        if (search.loading) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        Filters(search, actions)
        if (search.outdated > 0) OutdatedNotice(tr("ui.stats.outdated", "count" to search.outdated), actions, enabled = state.job == null)
        val results = search.results
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            BoxWithConstraints(Modifier.weight(1f)) {
                val columns = (maxWidth / 175.dp).toInt().coerceIn(3, 7)
                val height = (maxWidth / columns * 0.62f).coerceIn(105.dp, 170.dp)
                if (results.isEmpty()) {
                    Text(
                        tr(if (search.moments.isEmpty()) "ui.streaks.none" else "ui.streaks.empty"), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted,
                        textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.Center).width(440.dp),
                    )
                } else {
                    LazyVerticalGrid(GridCells.Fixed(columns), horizontalArrangement = Arrangement.spacedBy(9.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        items(results, key = SearchState::key) { m -> MomentTile(m, search, state, actions, Modifier.height(height)) }
                    }
                }
            }
            MomentsTray(search, state, actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(search: SearchState, actions: UiActions) {
    // Puces dans un FlowRow : dans une langue aux libellés plus longs (allemand), elles passent à la ligne au lieu d'être coupées.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(1 to tr("ui.search.allKills"), 2 to tr("ui.streaks.from", "count" to 2), 3 to tr("ui.streaks.from", "count" to 3), 4 to tr("ui.streaks.from", "count" to 4)).forEach { (n, label) ->
            FilterChip(search.minKills == n, { actions.updateSearch { it.copy(minKills = n) } }, { Text("$label · ${search.countFrom(n)}", maxLines = 1) })
        }
        Spacer(Modifier.width(14.dp))
        SearchPeriod.entries.forEach { period -> FilterChip(search.period == period, { actions.updateSearch { it.copy(period = period) } }, { Text(period.label, maxLines = 1) }) }
        Spacer(Modifier.width(14.dp))
        FilterChip(search.ace, { actions.updateSearch { it.copy(ace = !it.ace) } }, { Text(tr("ui.search.aces")) })
        FilterChip(search.clutch, { actions.updateSearch { it.copy(clutch = !it.clutch) } }, { Text(tr("ui.search.clutches")) })
        FilterChip(search.headshots, { actions.updateSearch { it.copy(headshots = !it.headshots) } }, { Text(tr("ui.search.allHeadshots")) })
        FilterChip(search.oneTaps, { actions.updateSearch { it.copy(oneTaps = !it.oneTaps) } }, { Text(tr("ui.search.oneTaps")) })
        if (search.games.size > 1) {
            Spacer(Modifier.width(14.dp))
            (listOf<Pair<String?, String>>(null to tr("ui.search.allGames")) + search.games).forEach { (id, name) ->
                FilterChip(search.game == id, { actions.updateSearch { it.copy(game = id) } }, { Text(name, maxLines = 1) })
            }
        }
    }
}

private fun day(m: FoundMoment) = m.playedAt?.let { I18n.date(it.atZone(ZoneId.systemDefault()), "format.date.dayMonth") } ?: tr("ui.search.unknownDate")

@Composable
private fun MomentTile(m: FoundMoment, search: SearchState, state: UiState, actions: UiActions, modifier: Modifier) {
    val key = SearchState.key(m)
    PickTile(
        picture = key, count = tr("ui.count.kills", "count" to m.kills.size),
        caption = listOfNotNull(tr("video.ace").takeIf { m.ace }, tr("video.clutch").takeIf { m.clutch }, day(m)).joinToString("\n"),
        picked = key in search.picks, state = state, actions = actions, onPick = { actions.toggleMoment(key) }, modifier = modifier, size = 27.sp, small = 15.sp,
    ) { PictureButton(tr("ui.streaks.game"), enabled = state.job == null) { actions.openLibraryItem(m.sessionFile) } }
}

@Composable
private fun MomentsTray(search: SearchState, state: UiState, actions: UiActions) {
    val picked = search.picked
    VideoTray(
        count = tr("ui.search.results", "count" to picked.size),
        detail = if (picked.isEmpty()) tr("ui.tray.noMoment") else tr("ui.tray.killsInAll", "kills" to tr("ui.count.kills", "count" to picked.sumOf { it.kills.size })),
        rows = picked.map { m -> TrayRow(SearchState.key(m), SearchState.key(m), tr("ui.count.kills", "count" to m.kills.size), "${day(m)} · ${clock(m.kills.first())}") },
        state = state, actions = actions, onRemove = actions::toggleMoment, onClear = { actions.updateSearch { it.copy(picks = emptySet()) } },
    ) {
        // Seul le montage kills sait se limiter à des séries : réactions et meilleurs moments prennent des parties entières.
        Button(onClick = actions::montageFromSearch, enabled = state.job == null, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.game.kills.title")) }
    }
}
