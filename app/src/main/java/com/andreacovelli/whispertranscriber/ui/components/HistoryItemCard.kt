package com.andreacovelli.whispertranscriber.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.history.HistoryPreview
import com.andreacovelli.whispertranscriber.history.formatRecordingDuration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
internal fun HistoryItemCard(
    item: HistoryPreview,
    selected: Boolean,
    textActions: SavedTextActions,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    ReadableCard(
        onOpen = onOpen,
        selected = selected,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (item.title.text.isBlank()) {
                        AnnotatedString(stringResource(R.string.job_audio_file))
                    } else {
                        rememberHighlightedText(item.title)
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onDelete) {
                    Icon(
                        painterResource(R.drawable.ic_delete),
                        stringResource(R.string.delete_item_description),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Text(
                listOfNotNull(
                    rememberFormattedDate(item.timestamp),
                    item.durationMs.takeIf { it > 0 }?.let(::formatRecordingDuration),
                    item.language,
                ).joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            item.transcript?.let { preview ->
                SavedTextPreview(
                    field = HistoryContentField.TRANSCRIPT,
                    preview = preview,
                    onCopy = { textActions.copy(item.id, HistoryContentField.TRANSCRIPT) },
                    onShare = { textActions.share(item.id, HistoryContentField.TRANSCRIPT) },
                )
            }
            item.summary?.let { preview ->
                SavedTextPreview(
                    field = HistoryContentField.SUMMARY,
                    preview = preview,
                    onCopy = { textActions.copy(item.id, HistoryContentField.SUMMARY) },
                    onShare = { textActions.share(item.id, HistoryContentField.SUMMARY) },
                )
            }
        }
    }
}

@Composable
internal fun rememberFormattedDate(timestamp: Long): String = remember(timestamp) {
    DateTimeFormatter.ofPattern("MMM dd, yyyy - HH:mm", Locale.getDefault())
        .format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
}
