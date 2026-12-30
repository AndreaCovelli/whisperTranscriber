package com.andreacovelli.whispertranscriber.ui.reader

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.history.formatRecordingDuration
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.settings.decodeHistoricalSummarizerProvider
import com.andreacovelli.whispertranscriber.ui.asString
import com.andreacovelli.whispertranscriber.ui.components.SummaryStyleMenu
import com.andreacovelli.whispertranscriber.ui.components.matchStyle
import com.andreacovelli.whispertranscriber.ui.components.providerFamilyLabel
import com.andreacovelli.whispertranscriber.ui.components.rememberFormattedDate
import kotlinx.coroutines.flow.first

/** Keeps lines short enough to read on wide windows. */
internal val READER_MAX_WIDTH = 680.dp

/** The shown text below its details and summary controls, scrolled to the current match when there is one. */
@Composable
internal fun ReaderText(
    content: ReaderContent,
    field: HistoryContentField,
    find: ReaderFind?,
    dispatch: (ReaderMsg) -> Unit,
) {
    val transcriptListState = rememberLazyListState()
    val summaryListState = rememberLazyListState()
    val listState = if (field == HistoryContentField.TRANSCRIPT) transcriptListState else summaryListState
    val layouts = remember(field) { mutableStateMapOf<Int, TextLayoutResult>() }
    val blocks = content.blocks(field)
    // Untrimmed, so that the lines of adjacent blocks are as far apart as the lines within one.
    val blockStyle = MaterialTheme.typography.bodyLarge.copy(
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    val matchesByBlock = remember(find?.matches) { find?.matches.orEmpty().groupBy(TextMatch::blockIndex) }

    LaunchedEffect(listState, find?.currentMatch) {
        find?.currentMatch?.let { listState.scrollToMatch(it, layouts) }
    }
    SelectionContainer {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "header") {
                DisableSelection {
                    Column(
                        modifier = Modifier
                            .widthIn(max = READER_MAX_WIDTH)
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        when (field) {
                            HistoryContentField.TRANSCRIPT -> TranscriptHeader(content, dispatch)
                            HistoryContentField.SUMMARY -> SummaryHeader(content, dispatch)
                        }
                    }
                }
            }
            itemsIndexed(blocks, key = { _, block -> block.start }) { index, block ->
                DisposableEffect(index) { onDispose { layouts.remove(index) } }
                Text(
                    text = rememberBlockText(block.text, matchesByBlock[index].orEmpty(), find?.currentMatch),
                    style = blockStyle,
                    onTextLayout = { layouts[index] = it },
                    modifier = Modifier
                        .widthIn(max = READER_MAX_WIDTH)
                        .fillMaxWidth(),
                )
            }
        }
    }
}

// A block can be taller than the window, so its position alone does not bring the match into view.
private suspend fun LazyListState.scrollToMatch(match: TextMatch, layouts: Map<Int, TextLayoutResult>) {
    val itemIndex = match.blockIndex + 1
    if (layoutInfo.visibleItemsInfo.none { it.index == itemIndex }) scrollToItem(itemIndex)
    val layout = snapshotFlow { layouts[match.blockIndex] }.first { it != null } ?: return
    val lineTop = layout.getLineTop(layout.getLineForOffset(match.range.first)).toInt()
    scrollToItem(itemIndex, lineTop - layoutInfo.viewportSize.height / 3)
}

@Composable
private fun rememberBlockText(text: String, matches: List<TextMatch>, current: TextMatch?): AnnotatedString {
    val matchStyle = matchStyle()
    val currentStyle = SpanStyle(
        background = MaterialTheme.colorScheme.primary,
        color = MaterialTheme.colorScheme.onPrimary,
    )
    val currentHere = current?.takeIf { it in matches }
    return remember(text, matches, currentHere, matchStyle, currentStyle) {
        buildAnnotatedString {
            append(text)
            matches.forEach { match ->
                addStyle(
                    if (match == currentHere) currentStyle else matchStyle,
                    match.range.first,
                    match.range.last + 1,
                )
            }
        }
    }
}

@Composable
private fun TranscriptHeader(content: ReaderContent, dispatch: (ReaderMsg) -> Unit) {
    ItemDetails(content.item)
    if (content.fields.isEmpty()) {
        Text(stringResource(R.string.reader_empty), style = MaterialTheme.typography.bodyLarge)
    }
    if (content.transcript.isNotEmpty() && HistoryContentField.SUMMARY !in content.fields) {
        SummarizeButton(content, R.string.summarize, dispatch)
    }
}

/** Everything recorded about the transcription, as far as it is known. */
@Composable
private fun ItemDetails(item: TranscriptionHistory) {
    val context = LocalContext.current
    val details = listOfNotNull(
        rememberFormattedDate(item.timestamp),
        item.durationMs.takeIf { it > 0 }?.let(::formatRecordingDuration),
        item.sourceSizeBytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) },
        stringResource(R.string.history_item_language, item.language),
        // Older items have no provider, and an unrecognized name is hidden rather than guessed.
        TranscriptionProvider.entries.find { it.name == item.providerName }
            ?.let { stringResource(providerFamilyLabel(it, item.model)) },
        item.model.takeIf(String::isNotBlank)?.let { stringResource(R.string.history_item_model, it) },
        stringResource(R.string.history_item_speaker_labels).takeIf { item.speakerLabels },
    )
    DetailText(details.joinToString(" · "))
}

@Composable
private fun SummaryHeader(content: ReaderContent, dispatch: (ReaderMsg) -> Unit) {
    val item = content.item
    if (content.summary.isNotEmpty() && item.summaryModel.isNotBlank()) {
        val provider = item.summaryProviderName.takeIf(String::isNotBlank)?.let(::decodeHistoricalSummarizerProvider)
        val providerLabel = stringResource(providerFamilyLabel(provider, item.summaryModel))
        DetailText(stringResource(R.string.job_summary_provider_model, providerLabel, item.summaryModel))
    }
    when (val progress = content.summaryProgress) {
        SummaryProgress.Idle -> Unit

        SummaryProgress.Running -> PendingSummary(R.string.summary_running, dispatch)

        SummaryProgress.WaitingForNetwork -> PendingSummary(R.string.summary_waiting_for_network, dispatch)

        is SummaryProgress.Failed -> Text(
            stringResource(R.string.job_summarization_error, progress.error.asString()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (content.transcript.isNotEmpty() && !content.isSummaryPending) {
        SummarizeButton(content, R.string.summarize_again, dispatch)
    }
}

@Composable
private fun PendingSummary(label: Int, dispatch: (ReaderMsg) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = { dispatch(ReaderMsg.StopSummary) }) { Text(stringResource(R.string.stop_summary)) }
    }
    LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun SummarizeButton(content: ReaderContent, label: Int, dispatch: (ReaderMsg) -> Unit) {
    var styleMenuExpanded by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { dispatch(ReaderMsg.Summarize()) }, enabled = content.canSummarize) {
            Text(stringResource(label))
        }
        SummaryStyleMenu(
            choices = content.summaryStyleChoices,
            expanded = styleMenuExpanded,
            onDismiss = { styleMenuExpanded = false },
            onSelect = { style -> dispatch(ReaderMsg.Summarize(style)) },
        ) {
            IconButton(onClick = { styleMenuExpanded = true }, enabled = content.canSummarize) {
                Icon(
                    painterResource(R.drawable.ic_arrow_drop_down),
                    stringResource(R.string.summary_style_menu_description),
                )
            }
        }
    }
    if (!content.canSummarize) DetailText(stringResource(R.string.summary_needs_gemini_key))
}

@Composable
private fun DetailText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
