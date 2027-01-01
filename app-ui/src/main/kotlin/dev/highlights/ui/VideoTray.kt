package dev.highlights.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.highlights.core.i18n.tr

/** Ce qui entre dans la prochaine vidéo : [picture] sa clé d'image. */
data class TrayRow(val key: String, val picture: String, val title: String, val detail: String)

/**
 * « Ta vidéo » : ce qu'on a choisi sur un mur (parties ou moments) et ce qu'on peut en faire ([actionsBelow]). Aussi haut
 * que son contenu, la liste défile quand elle dépasse.
 */
@Composable
fun VideoTray(
    count: String, detail: String, rows: List<TrayRow>, state: UiState, actions: UiActions,
    onRemove: (String) -> Unit, onClear: () -> Unit, modifier: Modifier = Modifier, actionsBelow: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.width(270.dp).clip(RoundedCornerShape(12.dp)).background(Palette.surface).padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text(tr("ui.tray.title"), style = MaterialTheme.typography.headlineSmall)
        BigCount(count, 62.sp, 24.sp, color = Palette.accent)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = Palette.textMuted)
        if (rows.isNotEmpty()) {
            LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(rows, key = { it.key }) { row ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        WallPicture(row.picture, state.pictures, actions, Modifier.size(62.dp, 36.dp).clip(RoundedCornerShape(5.dp)))
                        Column(Modifier.weight(1f)) {
                            Text(row.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(row.detail, style = MaterialTheme.typography.bodySmall, color = Palette.textMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val remove = tr("ui.source.remove")
                        Box(
                            Modifier.size(26.dp).clip(RoundedCornerShape(5.dp)).clickable(role = Role.Button) { onRemove(row.key) }.semantics { contentDescription = remove },
                            contentAlignment = Alignment.Center,
                        ) { Text('×'.toString(), style = MaterialTheme.typography.titleMedium, color = Palette.textMuted) }
                    }
                }
            }
            if (rows.size > 1) LinkText(tr("ui.tray.clear"), onClick = onClear)
            actionsBelow()
        }
    }
}
