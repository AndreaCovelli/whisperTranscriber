package com.andreacovelli.whispertranscriber.ui.main

import android.content.Intent
import android.database.SQLException
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.andreacovelli.whispertranscriber.QuantityText
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.HistoryRepository
import com.andreacovelli.whispertranscriber.data.JobWithResult
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.history.buildTextPreview
import com.andreacovelli.whispertranscriber.queue.RetryResult
import com.andreacovelli.whispertranscriber.recording.AudioRecordingController
import com.andreacovelli.whispertranscriber.recording.RecordingOutcome
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.services.UndoableHistoryService
import com.andreacovelli.whispertranscriber.settings.ApiKeyManager
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.settings.decodeTranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import com.andreacovelli.whispertranscriber.ui.TextTransfer
import com.andreacovelli.whispertranscriber.ui.screens.BatchProgressState
import com.andreacovelli.whispertranscriber.ui.screens.buildBatchProgressState
import com.andreacovelli.whispertranscriber.userMessageOr
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

data class TranscriptionJobState(
    val id: Int = 0,
    val timestamp: Long = 0L,
    val displayName: String = "",
    val provider: TranscriptionProvider = TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE,
    val requestedModel: String = "",
    val status: String = JOB_STATUS_QUEUED,
    // Progress text while running; null otherwise.
    val statusMessage: UserMessage? = null,
    val progress: Float = 0f, // 0..1 conversion progress
    val batchId: String = "",
    val error: UserMessage? = null,
    val isRunning: Boolean = false,
    val canRetry: Boolean = false,
    // The app's copy of the audio is deleted together with the file.
    val holdsAudio: Boolean = false,
    // The saved transcript that the file produced.
    val historyId: Int? = null,
    val language: String = "",
    val model: String = "",
    val transcriptPreview: String? = null,
    val summaryPreview: String? = null,
    val isSummarizing: Boolean = false,
    val summaryError: UserMessage? = null,
) {
    val isTranscribed: Boolean get() = historyId != null

    /** Removing the file would delete audio that has no transcript yet. */
    val losesAudioWhenRemoved: Boolean get() = holdsAudio && !isTranscribed
}

fun JobWithResult.toUiState(): TranscriptionJobState {
    val holdsAudio = !job.stagedFilePath.isNullOrBlank()
    return TranscriptionJobState(
        id = job.id,
        timestamp = job.timestamp,
        displayName = job.displayName,
        provider = decodeTranscriptionProvider(job.providerName),
        requestedModel = job.requestedModel.orEmpty(),
        status = job.status,
        statusMessage = if (job.status == JOB_STATUS_RUNNING) StoredMessages.decode(job.statusMessage) else null,
        progress = job.progress,
        batchId = job.batchId.orEmpty(),
        error = StoredMessages.decode(job.error),
        isRunning = job.isRunning,
        canRetry = job.status in setOf(JOB_STATUS_ERROR, JOB_STATUS_CANCELLED) && !job.isRunning && holdsAudio,
        holdsAudio = holdsAudio,
        historyId = history?.id,
        language = history?.language.orEmpty(),
        model = history?.model.orEmpty(),
        transcriptPreview = history?.let { buildTextPreview(it.text)?.text },
        summaryPreview = history?.let { buildTextPreview(it.summary)?.text },
        isSummarizing = summaryAttempt?.isRunning == true,
        summaryError = StoredMessages.decode(summaryAttempt?.error),
    )
}

internal data class JobPresentationState(
    val jobs: List<TranscriptionJobState>,
    val batchProgressState: BatchProgressState?,
)

/** Leaves out files whose transcript is in [deletedHistoryIds]; they are deleted with it. */
internal fun buildJobPresentationState(jobs: List<JobWithResult>, deletedHistoryIds: Set<Int>): JobPresentationState {
    val jobStates = jobs.filter { it.job.historyId !in deletedHistoryIds }.map(JobWithResult::toUiState)
    return JobPresentationState(
        jobs = jobStates,
        batchProgressState = buildBatchProgressState(jobStates),
    )
}

@HiltViewModel
class MainViewModel @Inject constructor(
    private val settings: ApiKeyManager,
    private val repository: TranscriptionRepository,
    private val queueService: TranscriptionQueueService,
    private val textTransfer: TextTransfer,
    private val historyRepository: HistoryRepository,
    private val undoableHistory: UndoableHistoryService,
    private val audioRecorder: AudioRecordingController,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ViewModel() {
    suspend fun shareText(text: String, title: String, launch: (Intent) -> Unit): Boolean =
        textTransfer.share(text, title, launch)

    suspend fun loadText(historyId: Int, field: HistoryContentField): String =
        historyRepository.getContent(historyId, field)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState = _uiState.asStateFlow()
    private val _events = Channel<Int>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        viewModelScope.launch {
            launch {
                combine(
                    settings.transcriptionQueueSettingsFlow,
                    settings.summarizationSettingsFlow,
                ) { transcription, summarization ->
                    ProviderSummary(
                        transcriptionProvider = transcription.provider,
                        transcriptionCustomModelName = transcription.customModelName,
                        summarizerProvider = summarization.provider,
                        summarizerCustomModelName = summarization.customModelName,
                    )
                }.collect { summary -> reduce(MainMsg.ProviderSummaryChanged(summary)) }
            }
            launch {
                settings.confirmFileRemovalFlow.collect { reduce(MainMsg.ConfirmFileRemovalChanged(it)) }
            }
            launch {
                audioRecorder.state.collect { state -> reduce(MainMsg.RecordingStateChanged(state)) }
            }
            launch {
                audioRecorder.outcomes.collect(::handleRecordingOutcome)
            }
        }
    }

    internal suspend fun observeJobs() {
        try {
            combine(
                repository.jobsState,
                undoableHistory.deletedIds,
                ::buildJobPresentationState,
            ).flowOn(ioDispatcher).collect { presentationState ->
                reduce(
                    MainMsg.JobPresentationChanged(
                        jobs = presentationState.jobs,
                        batchProgressState = presentationState.batchProgressState,
                    ),
                )
            }
        } finally {
            // A notification may open a job created while the screen was stopped.
            reduce(MainMsg.JobObservationStopped)
        }
    }

    /** Starts a queue that Android refused to run earlier; it accepts the job while the app is visible. */
    fun resumePendingQueue() {
        viewModelScope.launch { queueService.resumePendingQueue() }
    }

    fun dispatch(msg: MainMsg) {
        val reducedState = reduce(msg)
        when (msg) {
            is MainMsg.SharedAudioReceived -> {
                val requestToken = (reducedState.jobRevealRequest as? JobRevealRequest.AwaitingCreation)?.token
                if (requestToken != null) {
                    enqueueSharedAudio(msg.uris, requestToken)
                }
            }

            MainMsg.ClearCompletedJobs -> viewModelScope.launch { queueService.clearCompletedJobs() }

            is MainMsg.RetryJob -> retryJob(msg.jobId)

            is MainMsg.CancelJob -> viewModelScope.launch { queueService.cancelJob(msg.jobId) }

            is MainMsg.RemoveJob -> if (reducedState.removalToConfirm != msg.jobId) removeJob(msg.jobId)

            is MainMsg.ConfirmRemoval -> {
                removeJob(msg.jobId)
                if (msg.dontAskAgain) saveConfirmFileRemoval(false)
            }

            MainMsg.StartRecording -> audioRecorder.start()

            MainMsg.StopRecording -> audioRecorder.stop()

            MainMsg.DiscardRecording -> {
                audioRecorder.discard()
                viewModelScope.launch { _events.send(R.string.recording_discarded) }
            }

            else -> Unit
        }
    }

    private fun enqueueSharedAudio(uris: List<Uri>, requestToken: Long) {
        if (uris.isEmpty()) return

        viewModelScope.launch {
            reduce(MainMsg.StatusChanged(UserMessage.verbatim(QuantityText(R.plurals.main_queuing_files, uris.size))))
            val firstCreatedJobId = try {
                val result = queueService.enqueueWithCurrentSettings(uris)
                reduce(MainMsg.StatusChanged(result.statusMessage))
                result.firstCreatedJobId
            } catch (e: IOException) {
                reportShareQueueFailure(e)
            } catch (e: SecurityException) {
                reportShareQueueFailure(e)
            } catch (e: SQLException) {
                reportShareQueueFailure(e)
            } catch (e: IllegalArgumentException) {
                reportShareQueueFailure(e)
            } catch (e: IllegalStateException) {
                reportShareQueueFailure(e)
            }
            reduce(MainMsg.SharedAudioQueueFinished(requestToken, firstCreatedJobId))
        }
    }

    private suspend fun handleRecordingOutcome(outcome: RecordingOutcome) {
        when (outcome) {
            is RecordingOutcome.Saved -> {
                _events.send(outcome.savedMessage)
                reduce(MainMsg.RecordingQueued(outcome.queued))
            }

            is RecordingOutcome.Failed -> reduce(MainMsg.StatusChanged(outcome.message))
        }
    }

    private fun reportShareQueueFailure(error: Exception): Int? {
        reduce(MainMsg.StatusChanged(error.userMessageOr(R.string.background_share_queue_failed_body)))
        return null
    }

    private fun retryJob(jobId: Int) {
        viewModelScope.launch {
            val result = queueService.retryJob(jobId)
            val messageId = when (result) {
                RetryResult.ACCEPTED -> null
                RetryResult.QUEUE_FULL -> R.string.retry_queue_full
                RetryResult.UNAVAILABLE_AUDIO -> R.string.queued_audio_unavailable
                RetryResult.INELIGIBLE_STATUS -> R.string.retry_ineligible
            }
            if (messageId != null) {
                _events.send(messageId)
            }
        }
    }

    private fun removeJob(jobId: Int) {
        viewModelScope.launch { queueService.deleteJob(jobId) }
    }

    private fun saveConfirmFileRemoval(enabled: Boolean) {
        viewModelScope.launch {
            try {
                settings.saveConfirmFileRemoval(enabled)
            } catch (_: IOException) {
                _events.send(R.string.settings_persistence_failed)
            }
        }
    }

    private fun reduce(msg: MainMsg): MainUiState = _uiState.updateAndGet { state -> MainReducer.reduce(state, msg) }
}
