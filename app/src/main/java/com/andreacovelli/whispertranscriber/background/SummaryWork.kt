package com.andreacovelli.whispertranscriber.background

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.services.SummarizationResult
import com.andreacovelli.whispertranscriber.services.SummarizationService
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.decodeSummaryStyle
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take

/** Runs a user-requested summary outside any screen; the summary claim in Room prevents duplicates. */
@HiltWorker
class SummaryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val summarizationService: SummarizationService,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result = runSummaryWork(inputData) { jobId, settings ->
        summarizationService.summarize(jobId = jobId, settings = settings)
    }

    internal companion object {
        const val JOB_ID_INPUT = "summary_job_id"
        const val PROVIDER_INPUT = "summary_provider"
        const val CUSTOM_MODEL_INPUT = "summary_custom_model"
        const val STYLE_INPUT = "summary_style"
        const val CUSTOM_PROMPT_INPUT = "summary_custom_prompt"
        const val STATUS_MESSAGE_OUTPUT = "summary_status_message"
    }
}

internal fun summaryWorkInput(jobId: Int, settings: SummarizationSettings): Data = workDataOf(
    SummaryWorker.JOB_ID_INPUT to jobId,
    SummaryWorker.PROVIDER_INPUT to settings.provider.name,
    SummaryWorker.CUSTOM_MODEL_INPUT to settings.customModelName,
    SummaryWorker.STYLE_INPUT to settings.style.name,
    SummaryWorker.CUSTOM_PROMPT_INPUT to settings.customPrompt,
)

/** Summarizes the job named in [input]; failures are already stored on the job, so the work still succeeds. */
internal suspend fun runSummaryWork(
    input: Data,
    summarize: suspend (jobId: Int, settings: SummarizationSettings) -> SummarizationResult,
): ListenableWorker.Result {
    val jobId = input.getInt(SummaryWorker.JOB_ID_INPUT, -1)
    if (jobId < 0) return ListenableWorker.Result.failure()
    val provider = runCatching {
        TranscriptionProvider.valueOf(input.getString(SummaryWorker.PROVIDER_INPUT).orEmpty())
    }
        .getOrDefault(TranscriptionProvider.GEMINI_FLASH)
    val settings = SummarizationSettings(
        provider = provider,
        customModelName = input.getString(SummaryWorker.CUSTOM_MODEL_INPUT).orEmpty(),
        style = decodeSummaryStyle(input.getString(SummaryWorker.STYLE_INPUT)),
        customPrompt = input.getString(SummaryWorker.CUSTOM_PROMPT_INPUT).orEmpty(),
    )
    val result = summarize(jobId, settings)
    return ListenableWorker.Result.success(
        workDataOf(SummaryWorker.STATUS_MESSAGE_OUTPUT to result.statusMessage?.let(StoredMessages::encode)),
    )
}

/** Schedules user-requested summaries; [SummaryWorkScheduler] runs them through WorkManager. */
interface SummaryScheduler {
    /** Returns the id of the new work, or of the pending work already summarizing this job. */
    suspend fun enqueue(jobId: Int, settings: SummarizationSettings): UUID

    /** Emits the status message (null when there is none) once the summary work finishes, then completes. */
    fun statusMessages(workId: UUID): Flow<UserMessage?>

    /** Stops the job's summary and returns the message to show. */
    suspend fun cancel(jobId: Int): UserMessage
}

/** Enqueues and cancels user-requested summaries, one unique work entry per job. */
@Singleton
class SummaryWorkScheduler @Inject constructor(
    private val workManager: WorkManager,
    private val summarizationService: SummarizationService,
) : SummaryScheduler {
    override suspend fun enqueue(jobId: Int, settings: SummarizationSettings): UUID {
        val request = OneTimeWorkRequestBuilder<SummaryWorker>()
            .setInputData(summaryWorkInput(jobId, settings))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        // KEEP: a request racing a pending one would lose the summary claim anyway.
        workManager.enqueueUniqueWork(workName(jobId), ExistingWorkPolicy.KEEP, request).await()
        // KEEP drops this request when other work is pending, so report the work that was kept.
        return retainedSummaryWorkId(request.id, workManager.getWorkInfosForUniqueWorkFlow(workName(jobId)).first())
    }

    /** Work that no longer exists counts as finished, so the flow cannot wait forever. */
    override fun statusMessages(workId: UUID): Flow<UserMessage?> = workManager.getWorkInfoByIdFlow(workId)
        .filter { info -> info == null || info.state.isFinished }
        .take(1)
        .map { info ->
            info?.takeIf { it.state == WorkInfo.State.SUCCEEDED }
                ?.outputData
                ?.getString(SummaryWorker.STATUS_MESSAGE_OUTPUT)
                .let(StoredMessages::decode)
        }

    /** Cancels the stored attempt first so a late provider response cannot be saved. */
    override suspend fun cancel(jobId: Int): UserMessage {
        val statusMessage = summarizationService.cancelSummary(jobId)
        workManager.cancelUniqueWork(workName(jobId)).await()
        return statusMessage
    }

    private fun workName(jobId: Int): String = "SummaryWork_$jobId"
}

/** The work kept for a job's unique summary name: this request if it was inserted, else the pending one. */
internal fun retainedSummaryWorkId(requestId: UUID, uniqueWork: List<WorkInfo>): UUID =
    uniqueWork.firstOrNull { info -> info.id == requestId }?.id
        ?: uniqueWork.firstOrNull { info -> !info.state.isFinished }?.id
        ?: uniqueWork.firstOrNull()?.id
        ?: requestId
