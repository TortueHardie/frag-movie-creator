package dev.highlights.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.profile.GameProfile
import dev.highlights.core.serialization.toTimecode
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import kotlin.time.Duration

private val GAP = 12.dp

internal fun UiState.gameName(id: String) = (config as? ConfigStatus.Ready)?.profiles.orEmpty().firstOrNull { it.id == id }?.name ?: GameProfile.localizedName(id)

internal fun shortDate(at: Instant) = I18n.date(at.atZone(ZoneId.systemDefault()), "format.dateTime.short")

internal fun clock(length: Duration) = length.toTimecode().substringBefore('.')

/**
 * L'accueil : un mur d'images des parties, la plus récente en grand. Un clic met la partie dans la prochaine vidéo
 * ([VideoTray], à droite) ; « Ouvrir » montre la partie.
 */
@Composable
fun GamesView(state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    val wall = remember(state.library, state.watch.fresh, state.openClipGroups) { GameWall.of(state.library, state.watch.fresh, state.openClipGroups) }
    val streaks = remember(state.streaks) { state.streaks.groupBy { it.sessionFile } }
    val games = wall.cards.map { it.profileId }.distinct()
    var game by remember { mutableStateOf<String?>(null) }
    val cards = wall.cards.filter { game == null || game !in games || it.profileId == game }
    val ready = state.config is ConfigStatus.Ready
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        state.tidy?.let { TidyDialog(it, actions) }
        ScreenTitle(
            tr("ui.library.games"),
            when {
                state.config is ConfigStatus.Failed -> tr("ui.library.hintConfig")
                cards.isEmpty() -> null
                else -> tr("ui.games.hint")
            },
        ) { if (cards.size > 1) QuickPicks(cards, state.librarySelection, actions) }
        if (games.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (listOf(null) + games).forEach { id -> FilterChip(game == id, { game = id }, { Text(id?.let(state::gameName) ?: tr("ui.search.allGames"), maxLines = 1) }) }
            }
        }
        if (wall.cards.isEmpty() && wall.aside.isEmpty()) {
            EmptyGames(ready, actions, Modifier.weight(1f))
            return@Column
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            BoxWithConstraints(Modifier.weight(1f)) {
                // À la largeur la plus petite de la fenêtre, quatre colonnes coupaient les dates.
                val columns = if (maxWidth < 720.dp) 3 else 4
                val cell = (maxWidth - GAP * (columns - 1)) / columns
                val first = cards.firstOrNull()
                val rest = cards.drop(1).map { Cell<GameCard?>(it, 1) } + Cell<GameCard?>(null, 2)
                // À droite de la grande carte : deux lignes ; le reste dessous, sur toute la largeur.
                val beside = if (first == null) emptyList() else packRows(rest, columns - 2).take(2)
                val below = packRows(rest.drop(beside.sumOf { it.size }), columns)
                val tile: @Composable (Cell<GameCard?>, Modifier) -> Unit = { c, m ->
                    if (c.value == null) AddTile(ready && state.job == null, actions, m) else GameTile(c.value, state, streaks, actions, big = false, several = games.size > 1, m)
                }
                // Peu de parties : des cartes plus hautes plutôt qu'un bas de fenêtre vide.
                val rows = (if (first == null) 0 else 2) + below.size
                val room = (maxHeight - 50.dp - GAP * rows) / rows.coerceAtLeast(1)
                val usual = (cell * 0.62f).coerceIn(120.dp, 230.dp)
                val height = room.coerceIn(usual, maxOf(usual, cell * 0.85f))
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    if (first != null) item(key = "first") {
                        Row(Modifier.fillMaxWidth().height(height * 2 + GAP), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                            GameTile(first, state, streaks, actions, big = true, several = games.size > 1, Modifier.width(cell * 2 + GAP).fillMaxHeight())
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(GAP)) { beside.forEach { WallRow(it, cell, height, tile) } }
                        }
                    }
                    items(below) { WallRow(it, cell, height, tile) }
                    item(key = "aside") { AsideLine(wall.aside.sumOf { it.items.size }, state, actions) }
                    if (wall.aside.isNotEmpty()) {
                        if (state.asideOpen) items(wall.aside, key = { it.row.key.toString() }) { AsideRow(it, state, actions) }
                    }
                }
            }
            GamesTray(wall, streaks, state, actions)
        }
    }
}

@Composable
private fun <T> WallRow(cells: List<Cell<T>>, width: Dp, height: Dp, tile: @Composable (Cell<T>, Modifier) -> Unit) {
    Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        cells.forEach { tile(it, Modifier.width(width * it.span + GAP * (it.span - 1)).fillMaxHeight()) }
    }
}

/** La dernière, les 3 dernières, le mois de la dernière, toutes : le choix le plus courant en un clic. */
@Composable
private fun QuickPicks(cards: List<GameCard>, selection: Set<Path>, actions: UiActions) {
    val month = GameWall.monthOf(cards.first())
    val monthName = month.month.getDisplayName(TextStyle.FULL_STANDALONE, I18n.locale).replaceFirstChar { it.titlecase(I18n.locale) }
    val choices = listOf(tr("ui.games.last") to cards.take(1), tr("ui.games.last3") to cards.take(3), monthName to cards.filter { GameWall.monthOf(it) == month }, tr("ui.games.all") to cards)
    // Deux raccourcis au même résultat (trois parties en tout) : un seul allumé, le premier.
    val files = choices.map { (_, c) -> c.flatMap { it.files } }
    val on = files.indexOfFirst { it.toSet() == selection }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        choices.forEachIndexed { i, (label, _) -> FilterChip(i == on, { actions.chooseLibraryItems(files[i]) }, { Text(label, maxLines = 1) }) }
    }
}

/** Voile du bas d'une image, pour lire les chiffres blancs posés dessus. */
internal val PICTURE_SHADE = Brush.verticalGradient(0.42f to Color.Transparent, 1f to Color(0xCC000000))

/**
 * Carte à choisir d'un mur : image ternie tant qu'elle n'est pas prise, cadre et coche corail quand elle l'est. Le
 * chiffre en bas à gauche, [caption] à droite.
 */
@Composable
internal fun PickTile(
    picture: String, count: String, caption: String, picked: Boolean, state: UiState, actions: UiActions, onPick: () -> Unit, modifier: Modifier = Modifier,
    size: TextUnit = 32.sp, small: TextUnit = 16.sp, extra: @Composable BoxScope.() -> Unit = {},
) {
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.clip(shape).toggleable(picked, role = Role.Checkbox) { onPick() }) {
        WallPicture(picture, state.pictures, actions, Modifier.fillMaxSize(), dim = !picked)
        Box(Modifier.fillMaxSize().background(PICTURE_SHADE))
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 13.dp, end = 10.dp, bottom = 9.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            BigCount(count, size, small, color = Color.White)
            Text(caption, style = MaterialTheme.typography.bodySmall, color = Color.White, textAlign = TextAlign.End, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
        if (picked) {
            Box(Modifier.fillMaxSize().border(4.dp, Palette.accent, shape))
            Box(Modifier.size(30.dp).background(Palette.accent, RoundedCornerShape(topStart = 10.dp, bottomEnd = 10.dp)), contentAlignment = Alignment.Center) {
                Text("✓", color = Palette.onAccent, fontWeight = FontWeight.Black)
            }
        }
        extra()
    }
}

/** Petit bouton noir posé sur une image, en haut à droite ; [second] : sous le premier. */
@Composable
internal fun BoxScope.PictureButton(text: String, enabled: Boolean = true, second: Boolean = false, onClick: () -> Unit) {
    Text(
        text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = Color.White,
        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).padding(top = if (second) 30.dp else 0.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xB3000000))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

internal fun pictureOf(files: List<Path>, streaks: Map<Path, List<dev.highlights.pipeline.FoundMoment>>) =
    GameWall.best(files, streaks)?.let(SearchState::key) ?: PictureKeys.game(files.first())

@Composable
private fun GameTile(card: GameCard, state: UiState, streaks: Map<Path, List<dev.highlights.pipeline.FoundMoment>>, actions: UiActions, big: Boolean, several: Boolean, modifier: Modifier) {
    val fresh = card.files.any { it in state.watch.fresh }
    PickTile(
        picture = pictureOf(card.files, streaks),
        count = tr("ui.count.kills", "count" to card.kills),
        caption = listOfNotNull(
            state.gameName(card.profileId).takeIf { several && card.row !is LibraryRow.Clips },
            (card.row as? LibraryRow.Clips)?.let { tr("ui.library.clipsTitle", "count" to it.items.size, "game" to state.gameName(card.profileId)) },
            shortDate(card.playedAt), clock(card.duration),
        ).joinToString("\n"),
        picked = state.librarySelection.containsAll(card.files), state = state, actions = actions,
        onPick = { actions.toggleLibraryItems(card.files) }, modifier = modifier,
        size = if (big) 80.sp else 32.sp, small = if (big) 30.sp else 16.sp,
    ) {
        PictureButton(tr("ui.common.open"), enabled = state.job == null) { actions.openLibraryItems(card.files) }
        // Une séance de clips se déplie sur le mur : chaque clip se choisit, s'ouvre et s'oublie alors seul.
        (card.group ?: card.row.key.takeIf { card.row is LibraryRow.Clips })?.let { key ->
            PictureButton(tr(if (card.group != null) "ui.library.clipsHide" else "ui.library.clipsShow"), second = true) { actions.toggleClipGroup(key) }
        }
        if (fresh) {
            Text(
                tr("ui.library.new"), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Palette.background,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).clip(RoundedCornerShape(5.dp)).background(Palette.cyan).padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun AddTile(enabled: Boolean, actions: UiActions, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = enabled, role = Role.Button, onClick = actions::chooseSource)
            .drawBehind { drawRoundRect(Palette.outline, style = Stroke(3.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 9f))), cornerRadius = CornerRadius(10.dp.toPx())) }.padding(10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("ui.source.addVideos"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(tr("ui.games.orDrop"), style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted, textAlign = TextAlign.Center)
        }
    }
}

/** Aucune analyse encore : d'où viennent les parties, et les deux façons d'en avoir. */
@Composable
private fun EmptyGames(ready: Boolean, actions: UiActions, modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 520.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(tr("ui.games.empty.title"), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(tr("ui.games.empty.text"), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = actions::chooseSource, enabled = ready) { Text(tr("ui.source.addVideos")) }
                OutlinedButton(onClick = actions::chooseWatchFolder, enabled = ready) { Text(tr("ui.watch.choose")) }
            }
            LinkText(tr("ui.source.openSession"), enabled = ready, onClick = actions::chooseSession)
        }
    }
}

@Composable
private fun GamesTray(wall: GameWall, streaks: Map<Path, List<dev.highlights.pipeline.FoundMoment>>, state: UiState, actions: UiActions) {
    val picked = (wall.cards + wall.aside).filter { c -> c.files.any { it in state.librarySelection } }
    val kills = picked.sumOf { c -> c.items.filter { it.sessionFile in state.librarySelection }.sumOf { it.kills } }
    val game = picked.map { it.profileId }.distinct().singleOrNull()?.let(state::gameName)
    VideoTray(
        count = tr("ui.count.kills", "count" to kills),
        detail = if (picked.isEmpty()) tr("ui.tray.noGame") else listOfNotNull(tr("ui.count.games", "count" to picked.size), game).joinToString(" · "),
        rows = picked.map { c -> TrayRow(c.row.key.toString(), pictureOf(c.files, streaks), shortDate(c.playedAt), tr("ui.count.kills", "count" to c.kills)) },
        state = state, actions = actions,
        onRemove = { key -> picked.firstOrNull { it.row.key.toString() == key }?.let { c -> actions.chooseLibraryItems((state.librarySelection - c.files.toSet()).toList()) } },
        onClear = { actions.chooseLibraryItems(emptyList()) },
    ) {
        val free = state.job == null
        Button(onClick = { actions.makeFromSelection("KILLS") }, enabled = free && kills > 0, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.game.kills.title")) }
        OutlinedButton(onClick = { actions.makeFromSelection("REACTIONS") }, enabled = free, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.game.reactions.title")) }
        OutlinedButton(onClick = { actions.makeFromSelection("MOMENTS") }, enabled = free, modifier = Modifier.fillMaxWidth()) { Text(tr("ui.game.moments.title")) }
    }
}

// ================================================================================================== rangées à part

@Composable
private fun AsideLine(count: Int, state: UiState, actions: UiActions) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(if (count > 0) tr("ui.games.aside", "count" to count) else "", style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, modifier = Modifier.weight(1f))
        if (count > 0) LinkText(tr(if (state.asideOpen) "ui.games.asideHide" else "ui.games.asideShow"), onClick = actions::toggleAside)
        if (state.library.any { !it.sourceExists }) LinkText(tr("ui.games.tidy"), onClick = actions::askTidy)
        LinkText(tr("ui.source.openSession"), enabled = state.job == null, onClick = actions::chooseSession)
    }
}

@Composable
private fun AsideRow(card: GameCard, state: UiState, actions: UiActions) = when (val row = card.row) {
    is LibraryRow.Single -> LibraryItemRow(
        row.item, state.gameName(row.item.profileId), checked = row.item.sessionFile in state.librarySelection, fresh = false, enabled = state.job == null, actions = actions,
    )
    is LibraryRow.Clips -> ClipsRow(
        row, state.gameName(row.profileId), selection = state.librarySelection, fresh = state.watch.fresh, open = row.key in state.openClipGroups, enabled = state.job == null, actions = actions,
    )
}

@Composable
private fun TidyDialog(count: Int, actions: UiActions) {
    AlertDialog(
        onDismissRequest = actions::cancelTidy,
        title = { Text(tr("ui.games.tidy.title")) },
        text = { Text(tr("ui.games.tidy.text", "count" to count)) },
        confirmButton = { Button(onClick = actions::confirmTidy) { Text(tr("ui.library.forget")) } },
        dismissButton = { TextButton(onClick = actions::cancelTidy) { Text(tr("ui.common.cancel")) } },
    )
}
