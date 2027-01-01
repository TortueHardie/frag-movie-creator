package dev.highlights.ui

import dev.highlights.core.i18n.I18n
import dev.highlights.core.i18n.tr
import dev.highlights.core.profile.GameProfile
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.highlights.core.serialization.toTimecode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.io.path.name

/** Confirmation avant d'oublier une analyse : la session et ses retouches s'effacent, jamais la vidéo. */
@Composable
fun ForgetDialog(item: LibraryItem, actions: UiActions) {
    AlertDialog(
        onDismissRequest = actions::cancelForget,
        title = { Text(tr("ui.library.forgetTitle")) },
        text = { Text(tr("ui.library.forgetMessage", "name" to item.source.name)) },
        confirmButton = { Button(onClick = actions::confirmForget) { Text(tr("ui.library.forgetConfirm")) } },
        dismissButton = { TextButton(onClick = actions::cancelForget) { Text(tr("ui.common.cancel")) } },
    )
}

/** Ligne d'une capture rangée à part (voir [GameWall]). */
@Composable
internal fun LibraryItemRow(item: LibraryItem, profileName: String, checked: Boolean, fresh: Boolean, enabled: Boolean, actions: UiActions) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (checked) Palette.surfaceHigh else Palette.surface,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { actions.openLibraryItem(item.sessionFile) },
    ) {
        Row(Modifier.padding(start = 4.dp, end = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = checked, onCheckedChange = { actions.toggleLibraryItem(item.sessionFile) }, enabled = enabled)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.source.name,
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (fresh) {
                        Spacer(Modifier.width(8.dp))
                        Text(tr("ui.library.new"), style = MaterialTheme.typography.labelSmall, color = Palette.accent)
                    }
                }
                val played = (item.recordedAt ?: item.analyzedAt).atZone(ZoneId.systemDefault())
                Text(
                    listOfNotNull(
                        I18n.date(played, "format.dateTime.medium"),
                        item.duration.toTimecode().substringBefore('.'),
                        profileName,
                        eventsLabel(item.events).ifEmpty { null },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!item.sourceExists) {
                    Text(tr("ui.library.missingVideo"), style = MaterialTheme.typography.bodySmall, color = Palette.textMuted)
                }
            }
            if (!item.sourceExists) TextButton(onClick = { actions.findCapture(listOf(item.sessionFile)) }, enabled = enabled) { Text(tr("ui.relocate.find")) }
            TextButton(onClick = { actions.askForget(item.sessionFile) }, enabled = enabled) { Text(tr("ui.library.forget")) }
        }
    }
}

