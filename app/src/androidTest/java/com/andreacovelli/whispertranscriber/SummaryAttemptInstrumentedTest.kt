package com.andreacovelli.whispertranscriber

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.SummaryAttempt
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** At most one attempt at a time may write the summary of a transcript, whoever asked for it. */
@RunWith(AndroidJUnit4::class)
class SummaryAttemptInstrumentedTest {
    private lateinit var fixture: RepairTestFixture

    @Before
    fun setUp() {
        fixture = RepairTestFixture(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun automaticClaim_belongsToTheOwningExecutionAndIsNotRepeated() = runBlocking {
        val historyId = insertHistory()
        val jobId = insertJob(historyId, owner = "owner")

        assertNull(fixture.summaries.claimAutomatic(jobId, "other-owner", "attempt-0"))
        val claim = checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "attempt-1"))
        assertEquals("Transcript text", claim.transcript)
        assertNull(fixture.summaries.claimAutomatic(jobId, "owner", "attempt-2"))

        assertTrue(fixture.summaries.succeed(claim, "Summary", "GEMINI_FLASH", "model"))

        assertNull(attempt(historyId))
        assertNull(fixture.summaries.claimAutomatic(jobId, "owner", "attempt-3"))
        val history = checkNotNull(fixture.history.getById(historyId))
        assertEquals(
            listOf("Summary", "GEMINI_FLASH", "model"),
            history.run {
                listOf(summary, summaryProviderName, summaryModel)
            },
        )
    }

    @Test
    fun releasedAutomaticClaim_canRunAgainButAFailedOneCannot() = runBlocking {
        val historyId = insertHistory()
        val jobId = insertJob(historyId, owner = "owner")
        checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "interrupted"))

        fixture.summaries.release("interrupted")
        val rerun = checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "rerun"))
        val error = UserMessage(R.string.provider_request_failed)
        assertTrue(fixture.summaries.fail(rerun, error))

        // Releasing after the end must not remove the stored failure.
        fixture.summaries.release("rerun")
        assertEquals(error, StoredMessages.decode(attempt(historyId)?.error))
        assertNull(fixture.summaries.claimAutomatic(jobId, "owner", "again"))
    }

    @Test
    fun manualClaim_replacesAFailureOrSummaryButNotARunningAttempt() = runBlocking {
        val historyId = insertHistory(summary = "Existing summary")
        val failed = checkNotNull(fixture.summaries.claimManual(historyId, "attempt-1"))
        assertNull(fixture.summaries.claimManual(historyId, "attempt-2"))
        fixture.summaries.fail(failed, UserMessage(R.string.provider_request_failed))

        val retried = checkNotNull(fixture.summaries.claimManual(historyId, "attempt-3"))

        assertEquals(SummaryAttempt(historyId, "attempt-3"), attempt(historyId))
        assertFalse(fixture.summaries.succeed(failed, "Late", "GEMINI_FLASH", "model"))
        assertEquals("Existing summary", fixture.history.getById(historyId)?.summary)
        assertTrue(fixture.summaries.succeed(retried, "New", "GEMINI_FLASH", "model"))
        assertEquals("New", fixture.history.getById(historyId)?.summary)
    }

    @Test
    fun manualClaim_replacesTheAutomaticSummaryOfAnUnfinishedFile() = runBlocking {
        val historyId = insertHistory()
        val jobId = insertJob(historyId, owner = "owner")
        val automatic = checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "automatic"))
        assertNull(fixture.summaries.claimManual(historyId, "too early"))
        fixture.queue.updateHistoryTranscript(historyId, "Edited transcript")

        val manual = checkNotNull(fixture.summaries.claimManual(historyId, "manual"))

        assertEquals("Edited transcript", manual.transcript)
        assertFalse(fixture.summaries.succeed(automatic, "Late", "GEMINI_FLASH", "model"))
        assertTrue(fixture.summaries.succeed(manual, "New", "GEMINI_FLASH", "model"))
        assertNull(fixture.summaries.claimAutomatic(jobId, "owner", "again"))
    }

    @Test
    fun manualClaim_isRefusedWithoutATranscript() = runBlocking {
        assertNull(fixture.summaries.claimManual(insertHistory(text = ""), "attempt"))
        assertNull(fixture.summaries.claimManual(-1, "attempt"))
    }

    @Test
    fun cancelledAttempt_rejectsItsLateResult() = runBlocking {
        val historyId = insertHistory()
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "attempt"))

        fixture.summaries.cancel(historyId)

        assertFalse(fixture.summaries.succeed(claim, "Late", "GEMINI_FLASH", "model"))
        assertFalse(fixture.summaries.fail(claim, UserMessage(R.string.provider_request_failed)))
        assertEquals("", fixture.history.getById(historyId)?.summary)
        assertNull(attempt(historyId))
    }

    @Test
    fun recovery_removesOnlyAttemptsInterruptedInAnEarlierSession() = runBlocking {
        val interrupted = insertHistory()
        val failed = insertHistory()
        val running = insertHistory()
        checkNotNull(fixture.summaries.claimManual(interrupted, "old-session:1"))
        val failedClaim = checkNotNull(fixture.summaries.claimManual(failed, "old-session:2"))
        fixture.summaries.fail(failedClaim, UserMessage(R.string.provider_request_failed))
        checkNotNull(fixture.summaries.claimManual(running, "session:1"))

        fixture.repository.recoverPreviousSession("session:")

        assertNull(attempt(interrupted))
        assertNotNull(attempt(failed)?.error)
        assertTrue(attempt(running)?.isRunning == true)
    }

    @Test
    fun changedAutomaticSummarySettings_reachOnlyJobsThatMayStillSummarize() = runBlocking {
        val finished = insertJob(insertHistory())
        val queued = insertJob(historyId = null)
        val running = insertJob(insertHistory(), owner = "owner")
        val dao = fixture.db.transcriptionJobDao()

        assertEquals(2, dao.updateQueuedAutoSummary(true, "GEMINI_CUSTOM", "custom-model", "CUSTOM", "Only decisions"))

        assertFalse(checkNotNull(dao.getJobById(finished)).summarizeAfterTranscription)
        listOf(queued, running).forEach { jobId ->
            val job = checkNotNull(dao.getJobById(jobId))
            assertTrue(job.summarizeAfterTranscription)
            assertEquals("GEMINI_CUSTOM", job.queuedSummarizerProviderName)
            assertEquals("custom-model", job.queuedSummarizerCustomModelName)
            assertEquals("CUSTOM", job.queuedSummaryStyle)
            assertEquals("Only decisions", job.queuedSummaryCustomPrompt)
        }

        dao.updateQueuedAutoSummary(false, "", "", "", "")

        listOf(queued, running).forEach { jobId ->
            assertFalse(checkNotNull(dao.getJobById(jobId)).summarizeAfterTranscription)
        }
    }

    private suspend fun attempt(historyId: Int): SummaryAttempt? = fixture.db.summaryAttemptDao().get(historyId)

    private suspend fun insertHistory(text: String = "Transcript text", summary: String = ""): Int =
        fixture.history.insert(TranscriptionHistory(text = text, summary = summary, language = "en"))

    /** Inserts a job run by [owner], or without one a finished job, or a queued one if it has no [historyId]. */
    private suspend fun insertJob(historyId: Int?, owner: String = ""): Int {
        val job = TranscriptionJob(uri = "content://test/audio.wav", displayName = "audio.wav", historyId = historyId)
        return fixture.repository.addJob(
            job.copy(
                status = if (historyId == null) job.status else JOB_STATUS_COMPLETED,
                isRunning = owner.isNotEmpty(),
                executionOwnerId = owner,
            ),
        ).toInt()
    }
}
