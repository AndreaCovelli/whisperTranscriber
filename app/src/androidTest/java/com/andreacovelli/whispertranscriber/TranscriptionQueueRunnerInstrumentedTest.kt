package com.andreacovelli.whispertranscriber

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.transcription.TransientWorkException
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** One scheduler entry works through the whole queue. Files fail on the missing API key, before any request. */
@RunWith(AndroidJUnit4::class)
class TranscriptionQueueRunnerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val started = Collections.synchronizedList(mutableListOf<Int>())
    private lateinit var settings: IsolatedSettings
    private lateinit var fixture: RepairTestFixture

    @Before
    fun setUp() {
        settings = IsolatedSettings(context)
        fixture = RepairTestFixture(context, settings = settings.manager)
    }

    @After
    fun tearDown() {
        fixture.close()
        settings.close()
    }

    @Test
    fun run_worksThroughEveryWaitingFileInOrder() = runQueueTest {
        val files = List(3) { insertJob() }

        runQueue()

        assertEquals(files, started)
        files.forEach { assertEquals(JOB_STATUS_ERROR, statusOf(it)) }
    }

    @Test
    fun fileQueuedDuringARun_isHandledByThatRun() = runQueueTest {
        val first = insertJob()
        var second = 0

        runQueue { jobId ->
            if (jobId == first) {
                second = insertJob()
                assertTrue(fixture.queueRunner.ensureScheduled())
            }
        }

        assertEquals(listOf(first, second), started)
        assertEquals(0, fixture.scheduler.scheduleCount.get())
    }

    @Test
    fun fileQueuedAfterARunEnded_isScheduledEvenWhileAndroidStillListsTheOldEntry() = runQueueTest {
        fixture.scheduler.scheduled = true
        insertJob()
        runQueue()

        insertJob()
        assertTrue(fixture.queueRunner.ensureScheduled())

        assertEquals(1, fixture.scheduler.scheduleCount.get())
    }

    @Test
    fun cancellingTheRunningFile_letsTheRunContinueWithTheNext() = runQueueTest {
        val cancelled = insertJob()
        val next = insertJob()
        val entered = CompletableDeferred<Unit>()
        val run = launch {
            runQueue { jobId ->
                if (jobId == cancelled) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        entered.await()

        fixture.queue.cancelJob(cancelled)
        run.join()

        assertEquals(listOf(cancelled, next), started)
        assertEquals(JOB_STATUS_CANCELLED, statusOf(cancelled))
        assertEquals(JOB_STATUS_ERROR, statusOf(next))
    }

    @Test
    fun temporaryFailure_keepsTheFileNextAndCancellingItEndsTheWait() = runQueueTest {
        val retried = insertJob()
        val next = insertJob()
        var failed = false
        val run = launch {
            runQueue { jobId ->
                if (jobId == retried && !failed) {
                    failed = true
                    throw TransientWorkException(UserMessage(R.string.provider_request_failed))
                }
            }
        }
        fixture.db.transcriptionJobDao().getAllJobs().first { jobs ->
            jobs.map { it.job }.single { it.id == retried }.status == JOB_STATUS_RETRY_SCHEDULED
        }
        assertEquals(1, fixture.repository.getJob(retried)?.retryCount)
        assertFalse(next in started)

        fixture.queue.cancelJob(retried)
        run.join()

        assertEquals(JOB_STATUS_CANCELLED, statusOf(retried))
        assertTrue(next in started)
    }

    @Test
    fun runStoppedByAndroid_requeuesTheFileAndKeepsTheEntryAndroidWillRestart() = runQueueTest {
        fixture.scheduler.scheduled = true
        val file = insertJob()
        val entered = CompletableDeferred<Unit>()
        val run = launch {
            runQueue {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()

        run.cancelAndJoin()

        assertEquals(JOB_STATUS_QUEUED, statusOf(file))
        assertTrue(fixture.queueRunner.ensureScheduled())
        assertEquals(0, fixture.scheduler.scheduleCount.get())
        runQueue()
        assertEquals(JOB_STATUS_ERROR, statusOf(file))
    }

    @Test
    fun refusedScheduling_keepsFilesQueuedUntilAndroidAllowsIt() = runQueueTest {
        val file = insertJob()
        fixture.scheduler.allowed = false

        fixture.queue.resumePendingQueue()

        assertFalse(fixture.queueRunner.ensureScheduled())
        assertEquals(JOB_STATUS_QUEUED, statusOf(file))

        fixture.scheduler.allowed = true
        fixture.queue.resumePendingQueue()

        assertEquals(1, fixture.scheduler.scheduleCount.get())
    }

    @Test
    fun emptyQueue_isNotScheduled() = runQueueTest {
        assertTrue(fixture.queueRunner.ensureScheduled())
        assertEquals(0, fixture.scheduler.scheduleCount.get())
    }

    private fun runQueueTest(block: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.IO) {
        withTimeout(TIMEOUT_MILLIS) { block() }
    }

    /** Runs the queue; [onProgress] runs inside the claimed attempt, before the provider is resolved. */
    private suspend fun runQueue(onProgress: suspend (jobId: Int) -> Unit = {}) {
        fixture.queueRunner.runUntilEmpty { jobId, _, _ ->
            started += jobId
            onProgress(jobId)
        }
    }

    private suspend fun insertJob(): Int = fixture.db.transcriptionJobDao().insert(
        TranscriptionJob(uri = "content://test/audio.wav", displayName = "audio.wav", status = JOB_STATUS_QUEUED),
    ).toInt()

    private suspend fun statusOf(jobId: Int): String? = fixture.repository.getJob(jobId)?.status

    private companion object {
        const val TIMEOUT_MILLIS = 20_000L
    }
}
