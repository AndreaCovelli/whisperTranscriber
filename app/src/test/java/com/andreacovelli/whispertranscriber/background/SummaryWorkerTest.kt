package com.andreacovelli.whispertranscriber.background

import androidx.work.ListenableWorker
import androidx.work.workDataOf
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.SummaryStyle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SummaryWorkerTest {
    @Test
    fun enqueuedInput_summarizesTheTranscriptWithTheRequestedSettings() = runBlocking {
        val settings = SummarizationSettings(
            provider = TranscriptionProvider.GEMINI_CUSTOM,
            customModelName = "models/custom",
            style = SummaryStyle.CUSTOM,
            customPrompt = "Only decisions",
        )
        val calls = mutableListOf<Pair<Int, SummarizationSettings>>()

        val result = runSummaryWork(summaryWorkInput(42, settings)) { historyId, requested ->
            calls += historyId to requested
        }

        assertEquals(listOf(42 to settings), calls)
        assertEquals(ListenableWorker.Result.success(), result)
    }

    @Test
    fun missingHistoryId_failsWithoutSummarizing() = runBlocking {
        var summarized = false

        // Work queued by an earlier version names a queue job instead of a saved transcript.
        val input = workDataOf("summary_job_id" to 3, SummaryWorker.PROVIDER_INPUT to "GEMINI_PRO")
        val result = runSummaryWork(input) { _, _ -> summarized = true }

        assertEquals(ListenableWorker.Result.failure(), result)
        assertFalse(summarized)
    }

    @Test
    fun unknownProvider_fallsBackToGeminiFlash() = runBlocking {
        var requested: SummarizationSettings? = null
        val input =
            workDataOf(SummaryWorker.HISTORY_ID_INPUT to 3, SummaryWorker.PROVIDER_INPUT to "REMOVED_PROVIDER")

        runSummaryWork(input) { _, settings -> requested = settings }

        assertEquals(SummarizationSettings(TranscriptionProvider.GEMINI_FLASH, ""), requested)
    }
}
