package com.andreacovelli.whispertranscriber.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.history.TextPreview
import com.andreacovelli.whispertranscriber.transcription.displayJobStatus
import com.andreacovelli.whispertranscriber.ui.asString
import com.andreacovelli.whispertranscriber.ui.main.TranscriptionJobState

@Composable
internal fun TranscriptionJobCard(job: TranscriptionJobState, selected: Boolean, actions: TranscriptionJobCardActions) {
    ReadableCard(
        onOpen = actions.open.takeIf { job.historyId != null },
        selected = selected,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 8.dp)) {
            JobHeader(job = job, onRemove = actions.remove)
            JobSecondaryText(job)
            Text(
                job.statusMessage?.asString() ?: displayJobStatus(job.status)?.let { stringResource(it) } ?: job.status,
                style = MaterialTheme.typography.bodySmall,
            )
            JobErrorSection(job = job, onRetry = actions.retry)
            JobProgressSection(job)
            job.transcriptPreview?.let { preview ->
                JobTextPreview(HistoryContentField.TRANSCRIPT, preview, actions)
            }
            JobSummarySection(job = job, actions = actions)
            JobBottomActions(job = job, actions = actions)
        }
    }
}

internal data class TranscriptionJobCardActions(
    val open: () -> Unit,
    val copy: (HistoryContentField) -> Unit,
    val share: (HistoryContentField) -> Unit,
    val retry: () -> Unit,
    val stop: () -> Unit,
    val remove: () -> Unit,
)

@Composable
private fun JobHeader(job: TranscriptionJobState, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = job.displayName.ifBlank { stringResource(R.string.job_audio_file) },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 12.dp),
        )
        if (!job.isRunning && !job.isTranscribed) {
            IconButton(onClick = onRemove) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete),
                    contentDescription = stringResource(R.string.remove_file_description),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun JobSecondaryText(job: TranscriptionJobState) {
    val details = listOfNotNull(
        stringResource(
            R.string.job_provider_label,
            stringResource(providerFamilyLabel(job.provider, job.model.ifBlank { job.requestedModel })),
        ),
        job.language.takeIf(String::isNotBlank)?.let { stringResource(R.string.job_language_label, it) },
        if (job.model.isNotBlank()) {
            stringResource(R.string.job_model_label, job.model)
        } else {
            job.requestedModel.takeIf(String::isNotBlank)?.let { stringResource(R.string.job_queued_model_label, it) }
        },
    )
    Text(
        text = details.joinToString(" • "),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun JobErrorSection(job: TranscriptionJobState, onRetry: () -> Unit) {
    val error = job.error ?: return
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = error.asString(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f),
        )
        // Only a file without a transcript has something left to try again.
        if (!job.isTranscribed) {
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onRetry, enabled = job.canRetry) {
                Icon(
                    painterResource(R.drawable.ic_refresh),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.retry))
            }
        }
    }
}

@Composable
private fun JobProgressSection(job: TranscriptionJobState) {
    if (!job.isRunning || job.isTranscribed) return
    Spacer(Modifier.height(8.dp))
    if (job.statusMessage?.id == R.string.transcription_status_converting_progress) {
        LinearProgressIndicator(
            progress = { job.progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun JobSummarySection(job: TranscriptionJobState, actions: TranscriptionJobCardActions) {
    job.summaryPreview?.let { preview -> JobTextPreview(HistoryContentField.SUMMARY, preview, actions) }
    if (job.isSummarizing) {
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.summary_running), style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    job.summaryError?.let { error ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.job_summarization_error, error.asString()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun JobTextPreview(field: HistoryContentField, preview: String, actions: TranscriptionJobCardActions) {
    SavedTextPreview(
        field = field,
        preview = TextPreview(preview),
        onCopy = { actions.copy(field) },
        onShare = { actions.share(field) },
    )
}

@Composable
private fun JobBottomActions(job: TranscriptionJobState, actions: TranscriptionJobCardActions) {
    if (!job.isRunning && !job.isTranscribed) return
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        if (job.isRunning) {
            Button(onClick = actions.stop) {
                Text(stringResource(if (job.isTranscribed) R.string.stop_summary else R.string.stop_transcription))
            }
        } else {
            TextButton(onClick = actions.remove) { Text(stringResource(R.string.remove_from_list)) }
        }
    }
}
