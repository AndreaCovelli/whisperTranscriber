package com.andreacovelli.whispertranscriber.services

import android.net.Uri
import com.andreacovelli.whispertranscriber.QuantityText
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.background.BackgroundShareNotifier
import com.andreacovelli.whispertranscriber.background.PostTranscriptionWorkSpec
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.HistoryJobCleanup
import com.andreacovelli.whispertranscriber.data.HistoryRepository
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.JobOperationRegistry
import com.andreacovelli.whispertranscriber.queue.PersistedPostTranscriptionConfig
import com.andreacovelli.whispertranscriber.queue.QueueExecutionCoordinator
import com.andreacovelli.whispertranscriber.queue.QueuedAudioStore
import com.andreacovelli.whispertranscriber.queue.RetryResult
import com.andreacovelli.whispertranscriber.queue.SharedAudioIntake
import com.andreacovelli.whispertranscriber.queue.TranscriptionQueueRunner
import com.andreacovelli.whispertranscriber.queue.toPersistedConfig
import com.andreacovelli.whispertranscriber.settings.ApiKeyManager
import com.andreacovelli.whispertranscriber.settings.ApiKeyState
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.TranscriptionHints
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import com.andreacovelli.whispertranscriber.transcription.encodeVocabulary
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class QueuedShareResult(val jobsCreated: Int, val statusMessage: UserMessage, val firstCreatedJobId: Int? = null)

@Singleton
class TranscriptionQueueService @Inject constructor(
    private val settings: ApiKeyManager,
    private val repository: TranscriptionRepository,
    private val queuedAudioStore: QueuedAudioStore,
    private val queueRunner: TranscriptionQueueRunner,
    private val historyRepository: HistoryRepository,
    private val backgroundShareNotifier: BackgroundShareNotifier,
    private val executionCoordinator: QueueExecutionCoordinator,
    private val operations: JobOperationRegistry,
) {
    /** Queues audio picked or recorded in the app with the saved provider and automatic summary settings. */
    suspend fun enqueueWithCurrentSettings(uris: List<Uri>): QueuedShareResult {
        val queueSettings = settings.getTranscriptionQueueSettings()
        return enqueueSharedAudio(
            uris = uris,
            provider = queueSettings.provider,
            customModelName = queueSettings.customModelName,
            speakerDiarizationEnabled = queueSettings.speakerDiarizationEnabled,
            hints = queueSettings.hints(),
            postTranscriptionWorkSpec = resolveAutomaticSummarizationWorkSpec(),
        )
    }

    suspend fun enqueueSharedAudio(
        uris: List<Uri>,
        provider: TranscriptionProvider,
        customModelName: String,
        speakerDiarizationEnabled: Boolean,
        hints: TranscriptionHints = TranscriptionHints(),
        postTranscriptionWorkSpec: PostTranscriptionWorkSpec? = null,
        onJobsCommitted: () -> Unit = {},
    ): QueuedShareResult {
        repository.requireQueueCapacity(uris.size)
        return queuedAudioStore.withPreparedAudio(uris) { intake ->
            enqueuePreparedSharedAudio(
                intake,
                provider,
                customModelName,
                speakerDiarizationEnabled,
                hints,
                postTranscriptionWorkSpec,
                onJobsCommitted,
            )
        }
    }

    private suspend fun enqueuePreparedSharedAudio(
        intake: SharedAudioIntake,
        provider: TranscriptionProvider,
        customModelName: String,
        speakerDiarizationEnabled: Boolean,
        hints: TranscriptionHints,
        postTranscriptionWorkSpec: PostTranscriptionWorkSpec? = null,
        onJobsCommitted: () -> Unit = {},
    ): QueuedShareResult {
        val preparedAudio = intake.preparedAudio
        if (preparedAudio.isEmpty()) {
            return QueuedShareResult(
                jobsCreated = 0,
                statusMessage = UserMessage(R.string.main_waiting_for_audios),
            )
        }

        val batchId = UUID.randomUUID().toString()
        val requestedModel = resolveRequestedModel(provider, customModelName)
        val persistedPostTranscriptionConfig = postTranscriptionWorkSpec?.toPersistedConfig()
            ?: PersistedPostTranscriptionConfig(
                summarizeAfterTranscription = false,
                notifyResult = false,
                queuedSummarizerProviderName = "",
                queuedSummarizerCustomModelName = "",
            )

        val jobs = preparedAudio.map { prepared ->
            TranscriptionJob(
                uri = prepared.originalUri.toString(),
                displayName = prepared.displayName,
                sourceMimeType = prepared.mimeType,
                stagedFilePath = prepared.stagedFile.absolutePath,
                providerName = provider.name,
                requestedModel = requestedModel,
                summarizeAfterTranscription = persistedPostTranscriptionConfig.summarizeAfterTranscription,
                notifyResult = persistedPostTranscriptionConfig.notifyResult,
                queuedSummarizerProviderName = persistedPostTranscriptionConfig.queuedSummarizerProviderName,
                queuedSummarizerCustomModelName =
                    persistedPostTranscriptionConfig.queuedSummarizerCustomModelName,
                queuedSummaryStyle = persistedPostTranscriptionConfig.queuedSummaryStyle,
                queuedSummaryCustomPrompt = persistedPostTranscriptionConfig.queuedSummaryCustomPrompt,
                batchId = batchId,
                speakerDiarizationEnabled = speakerDiarizationEnabled,
                languageHint = hints.languageCode,
                vocabulary = encodeVocabulary(hints.vocabulary),
                cleanTranscriptEnabled = hints.cleanTranscript,
                status = JOB_STATUS_QUEUED,
                progress = 0f,
                isRunning = false,
            )
        }
        // Finish the short database handoff even if the receiving Activity stops.
        // Ownership must move before crossing a cancellable suspension boundary.
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val jobIds = repository.addJobsWithinCapacity(jobs)
            intake.transferOwnership()
            // The caller may still observe cancellation after this point, but the jobs exist.
            onJobsCommitted()
            preparedAudio.zip(jobIds).forEach { (prepared, rawJobId) ->
                try {
                    backgroundShareNotifier.showBackgroundProcessing(
                        jobId = rawJobId.toInt(),
                        displayName = prepared.displayName,
                        message = UserMessage(R.string.background_share_waiting_to_start_notification_body),
                    )
                } catch (_: RuntimeException) {
                    // Notification failures must not prevent scheduling committed jobs.
                }
            }
            ensureQueueRuns()
            QueuedShareResult(
                jobsCreated = preparedAudio.size,
                statusMessage = UserMessage.verbatim(QuantityText(R.plurals.main_queued_files, preparedAudio.size)),
                firstCreatedJobId = jobIds.firstOrNull()?.toInt(),
            )
        }
    }

    suspend fun cancelJob(jobId: Int) {
        repository.cancelJob(jobId, UserMessage(R.string.job_cancelled_error))
        operations.cancel(jobId)
        backgroundShareNotifier.cancelResult(jobId)
        backgroundShareNotifier.cancelBackgroundProcessing(jobId)
        ensureQueueRuns()
    }

    suspend fun clearCompletedJobs() {
        repository.clearCompletedJobs().forEach { completedJob ->
            backgroundShareNotifier.cancelResult(completedJob.jobId)
            backgroundShareNotifier.cancelBackgroundProcessing(completedJob.jobId)
            completedJob.stagedFilePath?.let(queuedAudioStore::deleteStagedFile)
        }
    }

    suspend fun deleteJob(jobId: Int) {
        repository.invalidateOwners(jobId)
        operations.cancel(jobId)
        backgroundShareNotifier.cancelResult(jobId)
        backgroundShareNotifier.cancelBackgroundProcessing(jobId)
        queuedAudioStore.deleteStagedFile(repository.deleteJob(jobId))
        ensureQueueRuns()
    }

    suspend fun cancelRemovedHistoryJobs(jobs: List<HistoryJobCleanup>) {
        jobs.forEach { job ->
            operations.cancel(job.jobId)
            backgroundShareNotifier.cancelResult(job.jobId)
            backgroundShareNotifier.cancelBackgroundProcessing(job.jobId)
            queuedAudioStore.deleteStagedFile(job.stagedFilePath)
        }
        ensureQueueRuns()
    }

    suspend fun clearJobTranscription(jobId: Int) = clearJobContent(jobId, HistoryContentField.TRANSCRIPT)

    suspend fun clearJobContent(jobId: Int, field: HistoryContentField) = operations.withClaimLock {
        val job = repository.getJob(jobId) ?: return@withClaimLock
        if (repository.clearJobContent(jobId, field)) {
            cancelRemovedHistoryJobs(listOf(HistoryJobCleanup(jobId, job.stagedFilePath)))
        }
    }

    suspend fun clearHistoryContent(historyId: Int, field: HistoryContentField) = operations.withClaimLock {
        cancelRemovedHistoryJobs(historyRepository.clearContent(historyId, field))
    }

    // A summary already running inside a transcription is only invalidated: cancelling its operation would stop
    // the transcription that owns it.
    suspend fun updateHistoryTranscript(historyId: Int, text: String) = operations.withClaimLock {
        historyRepository.updateTranscript(historyId, text).forEach(operations::cancel)
    }

    suspend fun retryJob(jobId: Int): RetryResult {
        executionCoordinator.awaitRecovery()
        val snapshot = settings.getTranscriptionQueueSettings()
        val persistedConfig = resolveAutomaticSummarizationWorkSpec()?.toPersistedConfig()
            ?: PersistedPostTranscriptionConfig(false, false, "", "")
        val result = repository.retryJob(
            jobId = jobId,
            providerName = snapshot.provider.name,
            requestedModel = resolveRequestedModel(snapshot.provider, snapshot.customModelName),
            summarizeAfterTranscription = persistedConfig.summarizeAfterTranscription,
            notifyResult = persistedConfig.notifyResult,
            queuedSummarizerProviderName = persistedConfig.queuedSummarizerProviderName,
            queuedSummarizerCustomModelName = persistedConfig.queuedSummarizerCustomModelName,
            speakerDiarizationEnabled = snapshot.speakerDiarizationEnabled,
            hints = snapshot.hints(),
            queuedSummaryStyle = persistedConfig.queuedSummaryStyle,
            queuedSummaryCustomPrompt = persistedConfig.queuedSummaryCustomPrompt,
        )
        if (result == RetryResult.ACCEPTED) {
            backgroundShareNotifier.cancelResult(jobId)
            backgroundShareNotifier.cancelBackgroundProcessing(jobId)
            ensureQueueRuns()
        }
        return result
    }

    private fun resolveRequestedModel(provider: TranscriptionProvider, customModelName: String): String? =
        when (provider) {
            TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE,
            TranscriptionProvider.GEMINI_FLASH_LITE,
            TranscriptionProvider.GEMINI_FLASH,
            TranscriptionProvider.GEMINI_PRO,
            -> provider.modelName

            TranscriptionProvider.GEMINI_CUSTOM -> customModelName.ifBlank { null }
        }

    suspend fun resumePendingQueue() {
        ensureQueueRuns()
    }

    suspend fun recoverAndMaintainQueue() {
        executionCoordinator.awaitRecovery()
        val expiredCards = repository.deleteExpiredTerminalCards()
        expiredCards.forEach { expired ->
            backgroundShareNotifier.cancelResult(expired.jobId)
            queuedAudioStore.deleteStagedFile(expired.stagedFilePath)
        }

        val referencedPaths = repository.getReferencedStagedFilePaths()
        val cleanup = queuedAudioStore.cleanupManagedFiles(referencedPaths)
        android.util.Log.i(
            "QueueMaintenance",
            "Queue maintenance removed ${expiredCards.size} expired terminal cards, " +
                "${cleanup.tempFilesDeleted} temporary and " +
                "${cleanup.orphanFilesDeleted} orphaned staged files.",
        )
        ensureQueueRuns()
    }

    /** Keeps unfinished jobs on the current auto-summary settings for as long as the process lives. */
    suspend fun keepQueuedAutoSummaryInSync() {
        combine(
            settings.automaticSummarizationFlow,
            settings.geminiApiKeyStateFlow.map { state -> state is ApiKeyState.Present },
            settings.summarizationSettingsFlow,
        ) { enabled, hasGeminiKey, summarizationSettings ->
            summarizationSettings.takeIf { enabled && hasGeminiKey }
        }
            .distinctUntilChanged()
            .collect { summarizationSettings ->
                executionCoordinator.awaitRecovery()
                repository.applyQueuedAutoSummary(summarizationSettings)
            }
    }

    suspend fun cancelBackgroundSummaryIfRunning(jobId: Int): Boolean {
        val job = repository.getJob(jobId) ?: return false
        if (!job.isRunning || !job.isSummarizing) return false
        repository.cancelJob(jobId, UserMessage(R.string.job_cancelled_error))
        operations.cancel(jobId)
        backgroundShareNotifier.cancelBackgroundProcessing(jobId)
        ensureQueueRuns()
        return true
    }

    /** Returns the auto-summary spec for newly queued jobs, or null when it is off or no Gemini key exists. */
    suspend fun resolveAutomaticSummarizationWorkSpec(): PostTranscriptionWorkSpec? {
        if (!settings.automaticSummarizationFlow.first()) return null

        val keyChars = settings.getGeminiApiKey() ?: return null
        val hasGeminiKey = try {
            keyChars.isNotEmpty()
        } finally {
            keyChars.fill('\u0000')
        }
        if (!hasGeminiKey) return null

        return PostTranscriptionWorkSpec(
            summarizeAfterTranscription = true,
            notifyResult = false,
            summarizationSettings = settings.getSummarizationSettings(),
        )
    }

    /** Starts the queue job when files wait; if Android refuses, a notification asks the user to open the app. */
    private suspend fun ensureQueueRuns() {
        if (queueRunner.ensureScheduled()) return
        val waitingJob = repository.getOldestWaitingJob() ?: return
        backgroundShareNotifier.showBackgroundProcessing(
            waitingJob.id,
            waitingJob.displayName,
            UserMessage(R.string.transcription_foreground_denied_reopen),
        )
    }
}
