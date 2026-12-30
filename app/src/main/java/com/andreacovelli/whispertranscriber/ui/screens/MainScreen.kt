package com.andreacovelli.whispertranscriber.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.recording.RecordingState
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.ui.asString
import com.andreacovelli.whispertranscriber.ui.components.MainActionButtons
import com.andreacovelli.whispertranscriber.ui.components.TranscriptionJobCard
import com.andreacovelli.whispertranscriber.ui.components.TranscriptionJobCardActions
import com.andreacovelli.whispertranscriber.ui.components.providerDisplayLabel
import com.andreacovelli.whispertranscriber.ui.components.rememberSavedTextActions
import com.andreacovelli.whispertranscriber.ui.main.JobRevealRequest
import com.andreacovelli.whispertranscriber.ui.main.MainMsg
import com.andreacovelli.whispertranscriber.ui.main.MainUiState
import com.andreacovelli.whispertranscriber.ui.main.MainViewModel
import com.andreacovelli.whispertranscriber.ui.main.TranscriptionJobState
import com.andreacovelli.whispertranscriber.ui.reader.HistoryUndoViewModel
import com.andreacovelli.whispertranscriber.ui.reader.ListWithReader
import com.andreacovelli.whispertranscriber.ui.reader.rememberReaderNavigator

@Composable
fun MainScreen(
    viewModel: MainViewModel,
    undoViewModel: HistoryUndoViewModel,
    onNavigateToHistory: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.observeJobs() }
    }
    val listState = rememberLazyListState()
    val navigator = rememberReaderNavigator()
    val textActions = rememberSavedTextActions(viewModel::loadText, viewModel::shareText)

    // A file to reveal is in the list, which the reader may cover.
    LaunchedEffect(uiState.jobRevealRequest?.token) { if (uiState.jobRevealRequest != null) navigator.showList() }

    ListWithReader(navigator = navigator, undoViewModel = undoViewModel) { snackbarHost ->
        Scaffold(
            topBar = { MainTopBar(onNavigateToHistory, onNavigateToSettings) },
            snackbarHost = snackbarHost,
            floatingActionButton = { MainActions(uiState.recording, viewModel::dispatch) },
        ) { paddingValues ->
            MainJobList(
                uiState = uiState,
                listState = listState,
                modifier = Modifier.padding(paddingValues),
                onNavigateToSettings = onNavigateToSettings,
                onClearCompleted = { viewModel.dispatch(MainMsg.ClearCompletedJobs) },
                onJobRevealHandled = { requestToken -> viewModel.dispatch(MainMsg.JobRevealHandled(requestToken)) },
            ) { job ->
                TranscriptionJobCard(
                    job = job,
                    selected = job.historyId != null && job.historyId == navigator.selectedId,
                    actions = TranscriptionJobCardActions(
                        open = { job.historyId?.let { navigator.open(it) } },
                        copy = { field -> job.historyId?.let { textActions.copy(it, field) } },
                        share = { field -> job.historyId?.let { textActions.share(it, field) } },
                        retry = { viewModel.dispatch(MainMsg.RetryJob(job.id)) },
                        stop = { viewModel.dispatch(MainMsg.CancelJob(job.id)) },
                        remove = { viewModel.dispatch(MainMsg.RemoveJob(job.id)) },
                    ),
                )
            }
        }
    }
    uiState.removalToConfirm?.let { jobId ->
        RemoveFileDialog(
            onConfirm = { dontAskAgain -> viewModel.dispatch(MainMsg.ConfirmRemoval(jobId, dontAskAgain)) },
            onDismiss = { viewModel.dispatch(MainMsg.CancelRemoval) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainTopBar(onNavigateToHistory: () -> Unit, onNavigateToSettings: () -> Unit) {
    TopAppBar(
        title = { Text(stringResource(R.string.main_title)) },
        actions = {
            IconButton(onClick = onNavigateToHistory) {
                Icon(
                    painterResource(R.drawable.ic_history),
                    contentDescription = stringResource(R.string.main_open_history),
                )
            }
            IconButton(onClick = onNavigateToSettings) {
                Icon(
                    painterResource(R.drawable.ic_settings),
                    contentDescription = stringResource(R.string.main_open_settings),
                )
            }
        },
    )
}

@Composable
private fun MainActions(recording: RecordingState, dispatch: (MainMsg) -> Unit) {
    val context = LocalContext.current
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) dispatch(MainMsg.SharedAudioReceived(uris))
    }
    val canRecord = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
    }
    val recordingPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                dispatch(MainMsg.StartRecording)
            } else {
                Toast.makeText(context, R.string.recording_microphone_permission_denied, Toast.LENGTH_LONG).show()
            }
        }
    MainActionButtons(
        recording = recording,
        canRecord = canRecord,
        onRecord = {
            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (granted) {
                dispatch(MainMsg.StartRecording)
            } else {
                recordingPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        onStopRecording = { dispatch(MainMsg.StopRecording) },
        onDiscardRecording = { dispatch(MainMsg.DiscardRecording) },
        onPickAudio = { audioPicker.launch(arrayOf(AUDIO_MIME_TYPE_FILTER)) },
    )
}

@Composable
internal fun RemoveFileDialog(onConfirm: (dontAskAgain: Boolean) -> Unit, onDismiss: () -> Unit) {
    var dontAskAgain by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.remove_file_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.remove_file_body))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = dontAskAgain, role = Role.Checkbox, onValueChange = { dontAskAgain = it })
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = dontAskAgain, onCheckedChange = null)
                    Text(stringResource(R.string.remove_file_dont_ask_again))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(dontAskAgain) }) {
                Text(stringResource(R.string.remove_file_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
internal fun MainJobList(
    uiState: MainUiState,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    onNavigateToSettings: () -> Unit,
    onClearCompleted: () -> Unit,
    onJobRevealHandled: (Long) -> Unit,
    jobContent: @Composable (TranscriptionJobState) -> Unit,
) {
    val providers = uiState.providerSummary
    val transcriptionProviderLabel =
        providerDisplayLabel(providers.transcriptionProvider, providers.transcriptionCustomModelName)
    val summarizerProviderLabel =
        providerDisplayLabel(providers.summarizerProvider, providers.summarizerCustomModelName)
    val lifecycleOwner = LocalLifecycleOwner.current
    val revealRequest = uiState.jobRevealRequest as? JobRevealRequest.Ready
    val revealItemIndex = revealRequest?.let { resolveMainJobItemIndex(uiState, it.jobId) }

    LaunchedEffect(revealRequest?.token, revealItemIndex, listState, lifecycleOwner) {
        if (revealRequest == null || revealItemIndex == null) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            listState.animateScrollToItem(revealItemIndex, scrollOffset = 0)
            onJobRevealHandled(revealRequest.token)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        // Extra bottom space keeps the last card's actions clear of the stacked floating action buttons.
        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 168.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item {
            ProviderSummaryCard(
                transcriptionProviderLabel = transcriptionProviderLabel,
                summarizerProviderLabel = summarizerProviderLabel,
                onNavigateToSettings = onNavigateToSettings,
            )
        }
        item { StatusCard(uiState.status) }
        if (uiState.batchProgressState != null) {
            item { BatchProgressCard(uiState.batchProgressState) }
        }
        if (uiState.jobs.isEmpty()) {
            item { EmptyJobsState() }
        } else {
            if (uiState.jobs.any(TranscriptionJobState::isClearable)) {
                item { ClearCompletedRow(onClick = onClearCompleted) }
            }
            items(uiState.jobs, key = { it.id }) { job ->
                jobContent(job)
            }
        }
    }
}

internal fun resolveMainJobItemIndex(uiState: MainUiState, jobId: Int): Int? {
    val jobIndex = uiState.jobs.indexOfFirst { it.id == jobId }
    if (jobIndex == -1) return null

    var itemIndex = MAIN_LIST_FIXED_HEADER_COUNT
    if (uiState.batchProgressState != null) {
        itemIndex += 1
    }
    if (uiState.jobs.any(TranscriptionJobState::isClearable)) {
        itemIndex += 1
    }
    return itemIndex + jobIndex
}

// Matches TranscriptionJobDao.getCompletedJobs.
private fun TranscriptionJobState.isClearable(): Boolean = !isRunning && !isQueuedLike() && !losesAudioWhenRemoved

private fun TranscriptionJobState.isQueuedLike(): Boolean =
    status == JOB_STATUS_QUEUED || status == JOB_STATUS_RETRY_SCHEDULED

private const val MAIN_LIST_FIXED_HEADER_COUNT = 2

// Matches the share-intent filters in the manifest.
private const val AUDIO_MIME_TYPE_FILTER = "audio/*"

@Composable
private fun ProviderSummaryCard(
    transcriptionProviderLabel: String,
    summarizerProviderLabel: String,
    onNavigateToSettings: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onNavigateToSettings),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.main_transcription_summary, transcriptionProviderLabel),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = stringResource(R.string.main_summarizer_summary, summarizerProviderLabel),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                painterResource(R.drawable.ic_arrow_forward),
                contentDescription = stringResource(R.string.main_go_to_settings),
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun StatusCard(status: UserMessage) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                stringResource(R.string.main_status_title),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(status.asString(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun BatchProgressCard(state: BatchProgressState) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = pluralStringResource(
                    R.plurals.main_batch_progress,
                    state.totalFiles,
                    state.currentFileNumber,
                    state.totalFiles,
                ),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            LinearProgressIndicator(
                progress = { state.completedFiles.toFloat() / state.totalFiles.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun EmptyJobsState() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_mic),
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                stringResource(R.string.main_empty_jobs),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ClearCompletedRow(onClick: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = onClick) {
            Text(stringResource(R.string.main_clear_completed))
        }
    }
}
