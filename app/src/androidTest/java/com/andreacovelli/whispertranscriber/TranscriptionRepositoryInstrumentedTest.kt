package com.andreacovelli.whispertranscriber

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.data.HistoryJobCleanup
import com.andreacovelli.whispertranscriber.data.RoomHistoryRepository
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.QueueExecutionCoordinator
import com.andreacovelli.whispertranscriber.queue.RetryResult
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.SummaryRepository
import com.andreacovelli.whispertranscriber.transcription.CompletedJobCleanup
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CLEARED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import com.andreacovelli.whispertranscriber.transcription.TranscriptionData
import com.andreacovelli.whispertranscriber.transcription.TranscriptionHints
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptionRepositoryInstrumentedTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: TranscriptionRepository
    private lateinit var historyRepository: RoomHistoryRepository
    private lateinit var summaryRepository: SummaryRepository

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        historyRepository = RoomHistoryRepository(
            db = db,
            historyDao = db.transcriptionHistoryDao(),
            jobDao = db.transcriptionJobDao(),
            summaryAttemptDao = db.summaryAttemptDao(),
        )
        summaryRepository = SummaryRepository(
            db = db,
            attemptDao = db.summaryAttemptDao(),
            historyDao = db.transcriptionHistoryDao(),
            jobDao = db.transcriptionJobDao(),
        )
        repository = TranscriptionRepository(
            db = db,
            jobDao = db.transcriptionJobDao(),
            historyRepository = historyRepository,
            summaryAttemptDao = db.summaryAttemptDao(),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun deletedHistoryAndTerminalCard_areNotRecreatedByLateSummaryCompletion() = runBlocking {
        val originalHistoryId = historyRepository.insert(
            TranscriptionHistory(
                text = "Transcript text",
                language = "en",
                model = "whisper-1",
                displayName = "meeting.wav",
            ),
        )
        val jobId = db.transcriptionJobDao().insert(
            TranscriptionJob(
                uri = "content://test/meeting.wav",
                displayName = "meeting.wav",
                historyId = originalHistoryId,
                status = JOB_STATUS_COMPLETED,
            ),
        ).toInt()
        val claim = checkNotNull(summaryRepository.claimManual(originalHistoryId, "attempt-1"))
        historyRepository.deleteById(originalHistoryId)

        assertFalse(summaryRepository.succeed(claim, "New summary", "GEMINI_FLASH", "gemini-2.5-flash"))
        assertNull(db.summaryAttemptDao().get(originalHistoryId))
        assertNull(db.transcriptionHistoryDao().getById(originalHistoryId))
        assertNull(repository.getJob(jobId))
    }

    @Test
    fun deletingHistory_removesRecoveredPostTranscriptionJob() = runBlocking {
        val historyId = historyRepository.insert(
            TranscriptionHistory(
                text = "Durable transcript",
                language = "en",
                model = "gemini-2.5-flash",
                displayName = "recovered.wav",
            ),
        )
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/recovered.wav",
                displayName = "recovered.wav",
                stagedFilePath = "/tmp/recovered.wav",
                status = JOB_STATUS_QUEUED,
                historyId = historyId,
            ),
        ).toInt()

        val removedJobs = historyRepository.deleteById(historyId)

        assertEquals(listOf(HistoryJobCleanup(jobId, "/tmp/recovered.wav")), removedJobs)
        assertNull(db.transcriptionHistoryDao().getById(historyId))
        assertNull(repository.getJob(jobId))
    }

    @Test
    fun jobProjection_limitsPreviewsAndIncludesTheSummaryAttempt() = runBlocking {
        val historyId = historyRepository.insert(
            TranscriptionHistory(
                text = "\n  " + "x".repeat(10_000),
                language = "en",
                model = "gemini-2.5-flash",
                summary = "s".repeat(5_000),
                displayName = "meeting.wav",
            ),
        )
        val jobId = db.transcriptionJobDao().insert(
            TranscriptionJob(
                uri = "content://test/meeting.wav",
                displayName = "meeting.wav",
                status = JOB_STATUS_COMPLETED,
                historyId = historyId,
                finishedAt = 100,
            ),
        ).toInt()

        val claim = checkNotNull(summaryRepository.claimManual(historyId, "attempt-1"))
        summaryRepository.fail(claim, UserMessage(R.string.provider_request_failed))

        val projected = repository.jobsState.first().single { it.job.id == jobId }

        assertEquals("x".repeat(400), projected.history?.text)
        assertEquals("s".repeat(400), projected.history?.summary)
        assertEquals(10_003, historyRepository.getById(historyId)?.text?.length)
        assertEquals("attempt-1", projected.summaryAttempt?.attemptId)
        assertFalse(checkNotNull(projected.summaryAttempt).isRunning)
    }

    @Test
    fun executionOwner_rejectsConcurrentClaimsAndStaleCompletionWrites() = runBlocking {
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/owned.wav",
                displayName = "owned.wav",
            ),
        ).toInt()

        assertNotNull(repository.claimJobForExecution(jobId, "owner-1", UserMessage.verbatim("Starting")))
        assertNull(repository.claimJobForExecution(jobId, "owner-2", UserMessage.verbatim("Starting")))
        assertFalse(repository.updateStatus(jobId, "owner-2", UserMessage.verbatim("Stale status")))
        assertFalse(
            repository.persistCompletedTranscription(
                jobId,
                "owner-2",
                "owned.wav",
                TranscriptionData("Stale transcript", "en", "model"),
            ),
        )
        assertFalse(db.transcriptionHistoryDao().hasHistory())

        assertTrue(
            repository.persistCompletedTranscription(
                jobId,
                "owner-1",
                "owned.wav",
                TranscriptionData("Durable transcript", "en", "model"),
            ),
        )
        assertEquals("Durable transcript", savedTranscript(jobId))
        assertNull(repository.claimJobForExecution(jobId, "owner-1", UserMessage.verbatim("Duplicate")))
    }

    @Test
    fun markRetryScheduled_keepsTheFileNextInTheQueue() = runBlocking {
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/retry.wav",
                displayName = "retry.wav",
                status = JOB_STATUS_QUEUED,
                isRunning = false,
            ),
        ).toInt()

        val ownerId = "owner-1"
        assertNotNull(repository.claimJobForExecution(jobId, ownerId, UserMessage.verbatim("Starting...")))
        repository.markRetryScheduled(jobId, ownerId)

        val updatedJob = repository.getJob(jobId)

        assertEquals(JOB_STATUS_RETRY_SCHEDULED, updatedJob?.status)
        assertFalse(updatedJob?.isRunning ?: true)
        assertEquals(1, updatedJob?.retryCount)
        assertEquals(jobId, repository.getOldestWaitingJob()?.id)
    }

    @Test
    fun orphanRecovery_requeuesOnlyTheMatchingExecutionOwner() = runBlocking {
        val staleJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/stale.wav",
                displayName = "stale.wav",
                status = JOB_STATUS_RUNNING,
                isRunning = true,
                executionOwnerId = "owner-1",
            ),
        ).toInt()
        val retryScheduledJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/retry-scheduled.wav",
                displayName = "retry-scheduled.wav",
                status = JOB_STATUS_RETRY_SCHEDULED,
                isRunning = false,
                executionOwnerId = "owner-2",
            ),
        ).toInt()
        val queuedJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/queued.wav",
                displayName = "queued.wav",
                status = JOB_STATUS_QUEUED,
                isRunning = false,
            ),
        ).toInt()

        val wrongOwnerReset = repository.requeueOrphanedExecution(staleJobId, "owner-2")
        val staleReset = repository.requeueOrphanedExecution(staleJobId, "owner-1")
        val retryReset = repository.requeueOrphanedExecution(retryScheduledJobId, "owner-2")
        val staleJob = repository.getJob(staleJobId)
        val retryScheduledJob = repository.getJob(retryScheduledJobId)
        val untouchedQueuedJob = repository.getJob(queuedJobId)

        assertFalse(wrongOwnerReset)
        assertTrue(staleReset)
        assertTrue(retryReset)
        assertEquals(JOB_STATUS_QUEUED, staleJob?.status)
        assertFalse(staleJob?.isRunning ?: true)
        assertEquals(JOB_STATUS_QUEUED, retryScheduledJob?.status)
        assertFalse(retryScheduledJob?.isRunning ?: true)
        assertEquals(JOB_STATUS_QUEUED, untouchedQueuedJob?.status)
        assertFalse(untouchedQueuedJob?.isRunning ?: true)
        assertEquals(staleJobId, repository.getOldestWaitingJob()?.id)
        assertNotNull(repository.claimJobForExecution(staleJobId, "new-owner-1", UserMessage.verbatim("Starting...")))
        assertNull(
            repository.claimJobForExecution(retryScheduledJobId, "new-owner-2", UserMessage.verbatim("Starting...")),
        )
        repository.resetRunningToQueued(staleJobId, "new-owner-1")
        assertNotNull(
            repository.claimJobForExecution(retryScheduledJobId, "new-owner-2", UserMessage.verbatim("Starting...")),
        )
    }

    @Test
    fun retry_requiresTerminalFailureAndAudio_andKeepsMicrosoftSpeakerDiarization() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File.createTempFile("retry-test", ".wav", context.cacheDir).apply { writeText("audio") }
        try {
            val jobId = repository.addJob(
                TranscriptionJob(
                    uri = "content://test/audio",
                    displayName = "audio.wav",
                    stagedFilePath = audio.path,
                    status = JOB_STATUS_ERROR,
                    retryCount = 3,
                    speakerDiarizationEnabled = true,
                ),
            ).toInt()
            assertEquals(RetryResult.ACCEPTED, retryWithMicrosoft(jobId))
            val retried = requireNotNull(repository.getJob(jobId))
            assertEquals(JOB_STATUS_QUEUED, retried.status)
            assertEquals(0, retried.retryCount)
            assertTrue(retried.speakerDiarizationEnabled)
            assertEquals("it", retried.languageHint)
            assertEquals("Covelli\nKotlin", retried.vocabulary)
            assertTrue(retried.cleanTranscriptEnabled)
            assertEquals(RetryResult.INELIGIBLE_STATUS, retryWithMicrosoft(jobId))
            repository.cancelJob(jobId, UserMessage.verbatim("Cancelled"))
            audio.delete()
            assertEquals(RetryResult.UNAVAILABLE_AUDIO, retryWithMicrosoft(jobId))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun retry_atCapacity_keepsFailedJobUnchanged() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = File.createTempFile("retry-capacity", ".wav", context.cacheDir).apply { writeText("audio") }
        try {
            val jobId = repository.addJob(
                TranscriptionJob(
                    uri = "unused",
                    displayName = "retry.wav",
                    stagedFilePath = audio.path,
                    status = JOB_STATUS_CANCELLED,
                    speakerDiarizationEnabled = true,
                ),
            ).toInt()
            repository.addJobsWithinCapacity((1..50).map { TranscriptionJob(uri = "unused", displayName = "$it.wav") })
            val before = repository.getJob(jobId)
            assertEquals(RetryResult.QUEUE_FULL, retryWithMicrosoft(jobId))
            assertEquals(before, repository.getJob(jobId))
        } finally {
            audio.delete()
        }
    }

    @Test
    fun retry_completedJob_preservesTranscriptAndHistoryLink() = runBlocking {
        val historyId = historyRepository.insert(TranscriptionHistory(text = "Keep transcript", language = "en"))
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "unused",
                displayName = "completed.wav",
                status = JOB_STATUS_COMPLETED,
                historyId = historyId,
            ),
        ).toInt()
        assertEquals(RetryResult.INELIGIBLE_STATUS, retryWithMicrosoft(jobId))
        assertEquals(historyId, repository.getJob(jobId)?.historyId)
        assertEquals("Keep transcript", savedTranscript(jobId))
    }

    @Test
    fun processRecovery_doesNotDependOnSchedulerEntries_andPreservesCompletedTranscript() = runBlocking {
        val historyId = historyRepository.insert(TranscriptionHistory(text = "Durable transcript", language = "en"))
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "unused",
                displayName = "interrupted.wav",
                status = JOB_STATUS_COMPLETED,
                isRunning = true,
                executionOwnerId = "previous-process:worker-id",
                historyId = historyId,
            ),
        ).toInt()
        val interrupted =
            checkNotNull(
                summaryRepository.claimAutomatic(jobId, "previous-process:worker-id", "previous-process:summary"),
            )
        val coordinator = QueueExecutionCoordinator(repository)
        coordinator.awaitRecovery()
        val recovered = requireNotNull(repository.getJob(jobId))
        assertEquals(JOB_STATUS_QUEUED, recovered.status)
        assertEquals("Durable transcript", savedTranscript(jobId))
        assertNull(db.summaryAttemptDao().get(historyId))
        assertFalse(recovered.autoSummaryAttempted)
        val owner = coordinator.ownerId("surviving-worker-id")
        assertNotNull(repository.claimJobForExecution(jobId, owner, UserMessage.verbatim("Starting")))
        coordinator.awaitRecovery()
        assertEquals(owner, repository.getJob(jobId)?.executionOwnerId)
        assertFalse(summaryRepository.succeed(interrupted, "Late", "GEMINI_FLASH", "model"))
        // The rerun of the interrupted automatic summary can claim it again.
        assertNotNull(summaryRepository.claimAutomatic(jobId, owner, coordinator.ownerId("rerun")))
    }

    private suspend fun savedTranscript(jobId: Int): String? =
        repository.getJob(jobId)?.historyId?.let { db.transcriptionHistoryDao().getById(it)?.text }

    private suspend fun retryWithMicrosoft(jobId: Int): RetryResult = repository.retryJob(
        jobId, TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE.name,
        TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE.modelName,
        false, false, "", "", speakerDiarizationEnabled = true,
        hints = TranscriptionHints("it", listOf("Covelli", "Kotlin"), cleanTranscript = true),
    )

    @Test
    fun clearCompletedJobs_returnsCleanupInfoForDeletedSnapshotOnly() = runBlocking {
        val completedJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/completed.wav",
                displayName = "completed.wav",
                stagedFilePath = "/tmp/completed.wav",
                historyId = 1,
                status = JOB_STATUS_COMPLETED,
                isRunning = false,
            ),
        ).toInt()
        val cancelledJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/cancelled.wav",
                displayName = "cancelled.wav",
                stagedFilePath = "/tmp/cancelled.wav",
                status = JOB_STATUS_CANCELLED,
                isRunning = false,
            ),
        ).toInt()
        val queuedJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/queued.wav",
                displayName = "queued.wav",
                status = JOB_STATUS_QUEUED,
                isRunning = false,
            ),
        ).toInt()
        val errorJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/error.wav",
                displayName = "error.wav",
                status = JOB_STATUS_ERROR,
            ),
        ).toInt()
        val clearedJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/cleared.wav",
                displayName = "cleared.wav",
                status = JOB_STATUS_CLEARED,
            ),
        ).toInt()
        val runningTerminalId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/running-terminal.wav",
                displayName = "running-terminal.wav",
                status = JOB_STATUS_COMPLETED,
                isRunning = true,
                executionOwnerId = "owner",
            ),
        ).toInt()
        val retryJobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/retry.wav",
                displayName = "retry.wav",
                status = JOB_STATUS_RETRY_SCHEDULED,
            ),
        ).toInt()

        val clearedJobs = repository.clearCompletedJobs()

        assertEquals(
            listOf(
                CompletedJobCleanup(jobId = completedJobId, stagedFilePath = "/tmp/completed.wav"),
                CompletedJobCleanup(jobId = errorJobId, stagedFilePath = null),
                CompletedJobCleanup(jobId = clearedJobId, stagedFilePath = null),
            ),
            clearedJobs.sortedBy(CompletedJobCleanup::jobId),
        )
        assertEquals(queuedJobId, repository.getJob(queuedJobId)?.id)
        assertEquals(retryJobId, repository.getJob(retryJobId)?.id)
        assertEquals(runningTerminalId, repository.getJob(runningTerminalId)?.id)
        assertNull(repository.getJob(completedJobId))
        assertEquals(cancelledJobId, repository.getJob(cancelledJobId)?.id)
    }

    @Test
    fun terminalRetention_removesOldCardButPreservesHistory() = runBlocking {
        val now = 40L * 24L * 60L * 60L * 1_000L
        val historyId = historyRepository.insert(
            TranscriptionHistory(
                text = "Keep this transcript",
                language = "en",
                displayName = "old.wav",
            ),
        )
        val jobId = repository.addJob(
            TranscriptionJob(
                uri = "content://test/old.wav",
                displayName = "old.wav",
                status = JOB_STATUS_COMPLETED,
                historyId = historyId,
                finishedAt = 1,
            ),
        ).toInt()

        assertEquals(listOf(jobId), repository.deleteExpiredTerminalCards(now).map { it.jobId })
        assertNull(repository.getJob(jobId))
        assertNotNull(db.transcriptionHistoryDao().getById(historyId))
    }

    @Test
    fun mainJobProjection_limitsTerminalCardsButIncludesEveryNonterminalJob() = runBlocking {
        db.transcriptionJobDao().insertAll(
            (1..105).map { index ->
                TranscriptionJob(
                    uri = "content://test/terminal-$index.wav",
                    displayName = "terminal-$index.wav",
                    status = JOB_STATUS_COMPLETED,
                    finishedAt = index.toLong(),
                )
            } + TranscriptionJob(
                uri = "content://test/queued.wav",
                displayName = "queued.wav",
                status = JOB_STATUS_QUEUED,
            ),
        )

        val projected = repository.jobsState.first()

        assertEquals(101, projected.size)
        assertTrue(projected.any { it.job.status == JOB_STATUS_QUEUED })
        assertEquals(100, projected.count { it.job.status == JOB_STATUS_COMPLETED })
    }

    @Test
    fun addingJobsBeyondQueueCapacity_isRejectedAtomically() = runBlocking {
        val jobs = (1..50).map { index ->
            TranscriptionJob(
                uri = "content://test/$index.wav",
                displayName = "$index.wav",
            )
        }
        repository.addJobsWithinCapacity(jobs)

        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                repository.addJobsWithinCapacity(
                    listOf(
                        TranscriptionJob(
                            uri = "content://test/overflow.wav",
                            displayName = "overflow.wav",
                        ),
                    ),
                )
            }
        }
        assertEquals(50, db.transcriptionJobDao().countNonterminalJobs())
    }
}
