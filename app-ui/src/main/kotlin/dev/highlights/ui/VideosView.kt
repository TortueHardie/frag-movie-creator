package dev.highlights.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.pipeline.MadeKind
import dev.highlights.pipeline.MadeVideo
import java.time.ZoneId
import kotlin.io.path.exists
import kotlin.io.path.nameWithoutExtension

private val MadeKind.label: String
    get() = when (this) {
        MadeKind.KILLS -> tr("ui.game.kills.title")
        MadeKind.ONE_TAPS -> tr("ui.flow.madeOf.oneTaps")
        MadeKind.FAILS -> tr("ui.videos.kind.fails")
        MadeKind.REACTIONS -> tr("ui.game.reactions.title")
        MadeKind.HIGHLIGHTS -> tr("ui.game.moments.title")
        MadeKind.RECAP -> tr("ui.stats.recap")
        MadeKind.CLIP -> tr("ui.videos.kind.clip")
        MadeKind.OTHER -> tr("ui.player.video")
    }

/** Une vidéo porte le nom de son morceau ; sans musique, ce qu'elle montre. */
private val MadeVideo.title: String get() = song?.title ?: kind.label.takeIf { kind != MadeKind.OTHER } ?: file.nameWithoutExtension

/** Les vidéos déjà faites : celle qu'on regarde en grand, avec ce qu'on peut en faire, et toutes les autres dessous. */
@Composable
fun VideosView(state: UiState, actions: UiActions, modifier: Modifier = Modifier) {
    val videos = state.madeVideos
    if (videos.isEmpty()) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 460.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(tr("ui.videos.empty.title"), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Text(tr("ui.videos.empty.text"), style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, textAlign = TextAlign.Center)
                Button(onClick = actions::showGames) { Text(tr("ui.videos.empty.go")) }
            }
        }
        return
    }
    val shown = videos.firstOrNull { it.file == state.shownVideo } ?: videos.first()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / 190.dp).toInt().coerceIn(3, 8)
        val stage = (maxHeight * 0.52f).coerceIn(270.dp, 520.dp)
        val grid = rememberLazyGridState()
        // Choisie en bas de la grille, la vidéo doit se voir en grand sans remonter à la main.
        LaunchedEffect(shown.file) { grid.animateScrollToItem(0) }
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(key = "stage", span = { GridItemSpan(maxLineSpan) }) { Stage(shown, state, actions, Modifier.height(stage)) }
            item(key = "title", span = { GridItemSpan(maxLineSpan) }) { Text(tr("ui.videos.all", "count" to videos.size), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 4.dp)) }
            items(videos, key = { it.file.toString() }) { v -> VideoTile(v, v == shown, state, actions) }
        }
    }
}

@Composable
private fun Stage(video: MadeVideo, state: UiState, actions: UiActions, modifier: Modifier) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.surface)) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            WallPicture(PictureKeys.video(video), state.pictures, actions, Modifier.fillMaxSize())
            val play = tr("ui.player.play")
            Box(
                Modifier.align(Alignment.Center).size(84.dp).clip(CircleShape).background(Palette.accent).clickable(role = Role.Button) { actions.playVideo(video.file) }.semantics { contentDescription = play }
                    .drawBehind {
                        val w = size.width
                        drawPath(Path().apply { moveTo(w * 0.40f, w * 0.31f); lineTo(w * 0.70f, w * 0.50f); lineTo(w * 0.40f, w * 0.69f); close() }, Palette.onAccent)
                    },
            )
        }
        Column(Modifier.width(300.dp).fillMaxHeight().padding(22.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(video.title, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(
                    video.kind.label.takeIf { it != video.title }, video.song?.artist,
                    listOfNotNull(video.duration?.let(::clock), video.sources.size.takeIf { it > 0 }?.let { tr("ui.count.games", "count" to it) }).joinToString(" · ").ifEmpty { null },
                    tr("ui.videos.madeOn", "date" to I18n.date(video.madeAt.atZone(ZoneId.systemDefault()), "format.date.dayLong")),
                ).joinToString("\n"),
                style = MaterialTheme.typography.bodyLarge, color = Palette.textMuted, maxLines = 5, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(1f))
            // Plusieurs formats : chacun se lit à part (le 9:16 part sur TikTok, l'autre sur YouTube).
            if (video.files.size > 1) video.files.drop(1).forEach { f -> LinkText(tr("ui.videos.playFormat", "format" to formatOf(f)), onClick = { actions.playVideo(f) }) }
            val full = Modifier.fillMaxWidth()
            Button(onClick = { actions.openPublish(video.file) }, modifier = full) { Text(tr("ui.videos.publish")) }
            OutlinedButton(onClick = { actions.reveal(video.file) }, modifier = full) { Text(tr("ui.videos.reveal")) }
            // Sans une seule de ses parties sur le disque, il n'y a rien à refaire.
            // Les ratés viennent de la ligne de commande : l'application n'a pas de parcours pour eux.
            val left = GameWall.sourcesOf(video, state.library).size
            if (left > 0 && video.kind != MadeKind.FAILS) {
                OutlinedButton(onClick = { actions.redoVideo(video.file) }, enabled = state.job == null, modifier = full) { Text(tr("ui.videos.redo")) }
                // Ce qui manquera, dit avant de cliquer : refaite sans le dire avec un autre morceau, ce n'est plus la même vidéo.
                val songGone = remember(video) { video.music?.exists() == false }
                val gone = video.sources.distinct().size - left
                val missing = listOfNotNull(tr("ui.videos.songGone").takeIf { songGone }, tr("ui.videos.gamesGone", "count" to gone).takeIf { gone > 0 })
                if (missing.isNotEmpty()) Text(missing.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = Palette.danger)
            }
        }
    }
}

private fun formatOf(file: java.nio.file.Path) =
    dev.highlights.core.model.OutputFormat.entries.firstOrNull { it.fileSuffix.isNotEmpty() && file.nameWithoutExtension.endsWith(it.fileSuffix) }?.label ?: tr("format.source.short")

@Composable
private fun VideoTile(video: MadeVideo, on: Boolean, state: UiState, actions: UiActions) {
    Column(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { actions.selectVideo(video.file) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(8.dp))) {
            WallPicture(PictureKeys.video(video), state.pictures, actions, Modifier.fillMaxSize())
            if (on) Box(Modifier.fillMaxSize().border(4.dp, Palette.accent, RoundedCornerShape(8.dp)))
        }
        Text(video.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 5.dp))
        Text(
            listOfNotNull(video.duration?.let(::clock), video.sources.size.takeIf { it > 0 }?.let { tr("ui.count.games", "count" to it) }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1,
        )
    }
}
