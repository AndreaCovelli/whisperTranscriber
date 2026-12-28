package com.andreacovelli.whispertranscriber

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.background.BackgroundShareResultKind
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.OperationKey
import com.andreacovelli.whispertranscriber.security.DefaultGenAiClientFactory
import com.andreacovelli.whispertranscriber.services.SummarizationService
import com.andreacovelli.whispertranscriber.services.UndoOffer
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CLEARED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContentMutationInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val geminiFlash = SummarizationSettings(TranscriptionProvider.GEMINI_FLASH, "")
    private lateinit var settings: IsolatedSettings
    private lateinit var fixture: RepairTestFixture

    @Before
    fun setUp() {
        settings = IsolatedSettings(context)
        fixture = RepairTestFixture(context, settings = settings.manager)
        runBlocking { fixture.coordinator.awaitRecovery() }
    }

    @After
    fun tearDown() {
        fixture.close()
        settings.close()
    }

    @Test
    fun clearSummary_cancelsAnAttemptWaitingToAcquireItsClaim() = runBlocking {
        val (historyId, jobId) = linkedJob()
        val (clear, pending) = fixture.operations.withClaimLock {
            val clear = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.queue.clearHistoryContent(historyId, HistoryContentField.SUMMARY)
            }
            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                fixture.summaryService.summarizeTranscript(historyId, geminiFlash)
            }
            clear to pending
        }
        withTimeout(10_000) {
            clear.await()
            pending.join()
        }
        assertTrue(pending.isCancelled)
        assertEquals("", fixture.history.getById(historyId)?.summary)
        assertTrue(checkNotNull(fixture.repository.getJob(jobId)).autoSummaryAttempted)
        assertNull(fixture.db.summaryAttemptDao().get(historyId))
    }

    @Test
    fun invalidSummaryResponse_preservesPreviousSummaryAndStoresASanitizedFailure() = runBlocking {
        val (historyId, _) = linkedJob()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = """
                {"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"private content"}]}}]}
            """.trimIndent().toResponseBody()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body).build()
        }.build()
        val service = SummarizationService(
            fixture.settings,
            fixture.summaries,
            DefaultGenAiClientFactory(http),
            fixture.coordinator,
            fixture.operations,
            Dispatchers.IO,
        )
        fixture.settings.saveGeminiApiKey("test-credential")

        service.summarizeTranscript(historyId, geminiFlash)

        val attempt = checkNotNull(fixture.db.summaryAttemptDao().get(historyId))
        assertEquals(UserMessage(R.string.provider_response_truncated), StoredMessages.decode(attempt.error))
        assertEquals("Existing summary", fixture.history.getById(historyId)?.summary)
    }

    @Test
    fun clearTranscript_preservesTheSummaryAndEndsPendingWork() = runBlocking {
        val (historyId, jobId) = linkedJob()
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "pending"))

        fixture.queue.clearHistoryContent(historyId, HistoryContentField.TRANSCRIPT)

        assertFalse(fixture.summaries.succeed(claim, "late content", "GEMINI_FLASH", "new-model"))
        val history = checkNotNull(fixture.history.getById(historyId))
        assertEquals("", history.text)
        assertEquals("Existing summary", history.summary)
        assertEquals("summary-model", history.summaryModel)
        assertEquals("en", history.language)
        assertEquals("transcriber", history.model)
        val job = checkNotNull(fixture.repository.getJob(jobId))
        assertEquals(JOB_STATUS_CLEARED, job.status)
        assertEquals(0f, job.progress)
        fixture.publisher.publish(jobId, BackgroundShareResultKind.SUMMARY)
        assertFalse(fixture.notifier.showCachedResultPage(jobId, BackgroundShareResultKind.SUMMARY, 0))
    }

    @Test
    fun clearSummary_preventsLateResultAndOldNotificationPageFromRestoringContent() = runBlocking {
        val (historyId, jobId) = linkedJob()
        fixture.publisher.publish(jobId, BackgroundShareResultKind.SUMMARY)
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "pending"))

        fixture.queue.clearHistoryContent(historyId, HistoryContentField.SUMMARY)

        assertFalse(fixture.summaries.succeed(claim, "late content", "GEMINI_FLASH", "new-model"))
        fixture.publisher.publish(jobId, BackgroundShareResultKind.SUMMARY, 1)
        val history = checkNotNull(fixture.history.getById(historyId))
        assertEquals("Transcript", history.text)
        assertEquals("", history.summary)
        assertFalse(fixture.notifier.showCachedResultPage(jobId, BackgroundShareResultKind.SUMMARY, 0))
    }

    @Test
    fun undoingAClearing_restoresTheTextItsDetailsAndTheFile() = runBlocking {
        val (historyId, jobId) = linkedJob()
        val before = fixture.history.getById(historyId)

        HistoryContentField.entries.forEach { field ->
            fixture.undoableHistory.clear(historyId, field)
            fixture.awaitHistoryChanges()
            assertEquals("", fixture.history.getContent(historyId, field))
            assertEquals(historyId, fixture.summaryScheduler.cancelled.getAndUpdate { null })

            fixture.undoableHistory.undo(checkNotNull(fixture.undoableHistory.offer.value))
            fixture.awaitHistoryChanges()

            assertNull(fixture.undoableHistory.offer.value)
            assertEquals(before, fixture.history.getById(historyId))
            assertEquals(JOB_STATUS_COMPLETED, fixture.repository.getJob(jobId)?.status)
        }
    }

    @Test
    fun undoingAClearing_doesNotReplaceANewerSummary() = runBlocking {
        val (historyId, _) = linkedJob()
        val cleared = checkNotNull(fixture.queue.clearHistoryContent(historyId, HistoryContentField.SUMMARY))
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "new"))
        fixture.summaries.succeed(claim, "Newer summary", "GEMINI_FLASH", "new-model")

        assertFalse(fixture.queue.restoreHistoryContent(cleared))

        assertEquals("Newer summary", fixture.history.getById(historyId)?.summary)
    }

    @Test
    fun aNewChange_finishesThePendingDeletionAndReplacesItsOffer() = runBlocking {
        val (deletedId, deletedJobId) = linkedJob()
        val (clearedId, _) = linkedJob()

        fixture.undoableHistory.delete(deletedId)
        assertEquals(setOf(deletedId), fixture.undoableHistory.deletedIds.value)
        val deletion = checkNotNull(fixture.undoableHistory.offer.value)
        assertEquals("Transcript", fixture.history.getById(deletedId)?.text)
        fixture.undoableHistory.clear(clearedId, HistoryContentField.SUMMARY)
        fixture.awaitHistoryChanges()

        assertNull(fixture.history.getById(deletedId))
        assertNull(fixture.repository.getJob(deletedJobId))
        assertEquals(emptySet<Int>(), fixture.undoableHistory.deletedIds.value)
        // The snackbar of the replaced offer may still answer.
        fixture.undoableHistory.undo(deletion)
        assertTrue(fixture.undoableHistory.offer.value is UndoOffer.Clearing)
    }

    @Test
    fun undoneDeletion_keepsTheItemAndADismissedOneDeletesIt() = runBlocking {
        val (historyId, jobId) = linkedJob()

        fixture.undoableHistory.delete(historyId)
        val undone = checkNotNull(fixture.undoableHistory.offer.value)
        fixture.undoableHistory.undo(undone)
        fixture.undoableHistory.dismiss(undone)
        fixture.awaitHistoryChanges()
        assertEquals(emptySet<Int>(), fixture.undoableHistory.deletedIds.value)
        assertEquals(historyId, fixture.repository.getJob(jobId)?.historyId)

        fixture.undoableHistory.delete(historyId)
        fixture.undoableHistory.dismissCurrent()
        fixture.awaitHistoryChanges()
        assertNull(fixture.history.getById(historyId))
    }

    @Test
    fun editTranscript_preventsALateSummaryOfTheOldTextAndKeepsTheExistingOne() = runBlocking {
        val (historyId, _) = linkedJob()
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "pending"))

        fixture.queue.updateHistoryTranscript(historyId, "Edited transcript")

        assertFalse(fixture.summaries.succeed(claim, "late content", "GEMINI_FLASH", "new-model"))
        val history = checkNotNull(fixture.history.getById(historyId))
        assertEquals("Edited transcript", history.text)
        assertEquals("Existing summary", history.summary)
        assertNull(fixture.db.summaryAttemptDao().get(historyId))
    }

    @Test
    fun editTranscript_stopsAManualSummaryButNotTheTranscriptionThatOwnsAnAutoSummary() = runBlocking {
        val (manualHistoryId, _) = linkedJob()
        val (autoHistoryId, autoJobId) = linkedJob()
        val autoJob = checkNotNull(fixture.repository.getJob(autoJobId))
        fixture.db.transcriptionJobDao().insert(autoJob.copy(isRunning = true, executionOwnerId = "owner"))
        checkNotNull(fixture.summaries.claimAutomatic(autoJobId, "owner", "auto"))
        val manualWork = async(start = CoroutineStart.UNDISPATCHED) {
            fixture.operations.track(OperationKey.Summary(manualHistoryId)) { awaitCancellation() }
        }
        val transcription = async(start = CoroutineStart.UNDISPATCHED) {
            fixture.operations.track(OperationKey.Transcription(autoJobId)) { awaitCancellation() }
        }

        fixture.queue.updateHistoryTranscript(manualHistoryId, "Edited manual")
        fixture.queue.updateHistoryTranscript(autoHistoryId, "Edited auto")

        withTimeout(10_000) { manualWork.join() }
        assertTrue(manualWork.isCancelled)
        assertTrue(transcription.isActive)
        assertNull(fixture.db.summaryAttemptDao().get(autoHistoryId))
        transcription.cancel()
    }

    private suspend fun linkedJob(): Pair<Int, Int> {
        val historyId = fixture.history.insert(
            TranscriptionHistory(
                text = "Transcript",
                summary = "Existing summary",
                summaryProviderName = "GEMINI_FLASH",
                language = "en",
                model = "transcriber",
                summaryModel = "summary-model",
                displayName = "audio.wav",
            ),
        )
        val jobId = fixture.db.transcriptionJobDao().insert(
            TranscriptionJob(
                uri = "content://test/audio.wav",
                displayName = "audio.wav",
                historyId = historyId,
                status = JOB_STATUS_COMPLETED,
                notifyResult = true,
            ),
        ).toInt()
        return historyId to jobId
    }
}
