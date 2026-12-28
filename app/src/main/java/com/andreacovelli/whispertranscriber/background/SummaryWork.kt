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
import com.andreacovelli.whispertranscriber.services.SummarizationService
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.decodeSummaryStyle
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Runs a user-requested summary outside any screen; the summary claim in Room prevents duplicates. */
@HiltWorker
class SummaryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val summarizationService: SummarizationService,
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result = runSummaryWork(inputData, summarizationService::summarizeTranscript)

    internal companion object {
        const val HISTORY_ID_INPUT = "summary_history_id"
        const val PROVIDER_INPUT = "summary_provider"
        const val CUSTOM_MODEL_INPUT = "summary_custom_model"
        const val STYLE_INPUT = "summary_style"
        const val CUSTOM_PROMPT_INPUT = "summary_custom_prompt"
    }
}

internal fun summaryWorkInput(historyId: Int, settings: SummarizationSettings): Data = workDataOf(
    SummaryWorker.HISTORY_ID_INPUT to historyId,
    SummaryWorker.PROVIDER_INPUT to settings.provider.name,
    SummaryWorker.CUSTOM_MODEL_INPUT to settings.customModelName,
    SummaryWorker.STYLE_INPUT to settings.style.name,
    SummaryWorker.CUSTOM_PROMPT_INPUT to settings.customPrompt,
)

/** Summarizes the transcript named in [input]; failures are stored on the attempt, so the work still succeeds. */
internal suspend fun runSummaryWork(
    input: Data,
    summarize: suspend (historyId: Int, settings: SummarizationSettings) -> Unit,
): ListenableWorker.Result {
    val historyId = input.getInt(SummaryWorker.HISTORY_ID_INPUT, -1)
    if (historyId < 0) return ListenableWorker.Result.failure()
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
    summarize(historyId, settings)
    return ListenableWorker.Result.success()
}

/** Where a summary the user asked for stands; its result is stored on the transcript or its summary attempt. */
enum class SummaryRequestState { NONE, WAITING_FOR_NETWORK, RUNNING }

/** Schedules user-requested summaries; [SummaryWorkScheduler] runs them through WorkManager. */
interface SummaryScheduler {
    /** Requests a summary unless one is already pending for this transcript. */
    suspend fun enqueue(historyId: Int, settings: SummarizationSettings)

    fun requestState(historyId: Int): Flow<SummaryRequestState>

    /** Stops the transcript's requested summary. */
    suspend fun cancel(historyId: Int)
}

/** Enqueues and cancels user-requested summaries, one unique work entry per transcript. */
@Singleton
class SummaryWorkScheduler @Inject constructor(
    private val workManager: WorkManager,
    private val summarizationService: SummarizationService,
) : SummaryScheduler {
    override suspend fun enqueue(historyId: Int, settings: SummarizationSettings) {
        val request = OneTimeWorkRequestBuilder<SummaryWorker>()
            .setInputData(summaryWorkInput(historyId, settings))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        // KEEP: a request racing a pending one would lose the summary claim anyway.
        workManager.enqueueUniqueWork(workName(historyId), ExistingWorkPolicy.KEEP, request).await()
    }

    override fun requestState(historyId: Int): Flow<SummaryRequestState> =
        workManager.getWorkInfosForUniqueWorkFlow(workName(historyId)).map { infos ->
            when {
                infos.any { it.state == WorkInfo.State.RUNNING } -> SummaryRequestState.RUNNING
                infos.any { !it.state.isFinished } -> SummaryRequestState.WAITING_FOR_NETWORK
                else -> SummaryRequestState.NONE
            }
        }

    /** Cancels the stored attempt first so a late provider response cannot be saved. */
    override suspend fun cancel(historyId: Int) {
        summarizationService.cancelSummary(historyId)
        workManager.cancelUniqueWork(workName(historyId)).await()
    }

    private fun workName(historyId: Int): String = "TranscriptSummary_$historyId"
}
