package com.andreacovelli.whispertranscriber.ui.components

import android.content.Intent
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.history.TextPreview
import com.andreacovelli.whispertranscriber.ui.copyTextWithFeedback
import kotlinx.coroutines.launch

/** The start of a saved transcript or summary, or the part a search matched, with actions for the whole text. */
@Composable
internal fun SavedTextPreview(
    field: HistoryContentField,
    preview: TextPreview,
    onCopy: () -> Unit,
    onShare: () -> Unit,
) {
    val title = stringResource(field.title)
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onCopy) {
            Icon(painterResource(R.drawable.ic_content_copy), stringResource(R.string.copy_type, title))
        }
        IconButton(onClick = onShare) {
            Icon(painterResource(R.drawable.ic_share), stringResource(field.shareTitle))
        }
    }
    Text(
        text = rememberHighlightedText(preview),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = PREVIEW_MAX_LINES,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Copies and shares saved texts; each action takes the text's history id. */
internal data class SavedTextActions(
    val copy: (historyId: Int, field: HistoryContentField) -> Unit,
    val share: (historyId: Int, field: HistoryContentField) -> Unit,
)

/** Builds the actions of a list that only holds previews: [loadText] reads the full text when one is used. */
@Composable
internal fun rememberSavedTextActions(
    loadText: suspend (historyId: Int, field: HistoryContentField) -> String,
    shareText: suspend (text: String, title: String, launch: (Intent) -> Unit) -> Boolean,
): SavedTextActions {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    return remember(loadText, shareText, clipboard, context, resources, scope) {
        SavedTextActions(
            copy = { historyId, field ->
                scope.launch {
                    copyTextWithFeedback(context, clipboard, loadText(historyId, field), field.copiedMessage)
                }
            },
            share = { historyId, field ->
                scope.launch {
                    val title = resources.getString(field.shareTitle)
                    if (!shareText(loadText(historyId, field), title, context::startActivity)) {
                        Toast.makeText(context, R.string.text_share_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            },
        )
    }
}

@Composable
internal fun rememberHighlightedText(preview: TextPreview): AnnotatedString {
    val style = matchStyle()
    return remember(preview, style) {
        buildAnnotatedString {
            append(preview.text)
            preview.matches.forEach { addStyle(style, it.first, it.last + 1) }
        }
    }
}

@Composable
internal fun matchStyle(): SpanStyle = SpanStyle(
    background = MaterialTheme.colorScheme.primaryContainer,
    color = MaterialTheme.colorScheme.onPrimaryContainer,
)

@get:StringRes
internal val HistoryContentField.title: Int
    get() = when (this) {
        HistoryContentField.TRANSCRIPT -> R.string.job_transcription_title
        HistoryContentField.SUMMARY -> R.string.job_summary_title
    }

@get:StringRes
internal val HistoryContentField.shareTitle: Int
    get() = when (this) {
        HistoryContentField.TRANSCRIPT -> R.string.share_transcription_title
        HistoryContentField.SUMMARY -> R.string.share_summary_title
    }

@get:StringRes
internal val HistoryContentField.copiedMessage: Int
    get() = when (this) {
        HistoryContentField.TRANSCRIPT -> R.string.main_copied_transcript
        HistoryContentField.SUMMARY -> R.string.main_copied_summary
    }

private const val PREVIEW_MAX_LINES = 3
