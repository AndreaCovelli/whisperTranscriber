package com.andreacovelli.whispertranscriber.queue

import android.util.Log
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.background.BackgroundShareNotifier
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.transcription.RetryAudio
import com.andreacovelli.whispertranscriber.transcription.TranscriptionExecutionRunner
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val FIRST_RETRY_DELAY_MILLIS = 30_000L

/** Wait before another attempt at a file that has already been retried [retryCount] times: 30, 60, 120 seconds. */
internal fun retryDelayMillis(retryCount: Int): Long =
    FIRST_RETRY_DELAY_MILLIS shl (retryCount - 1).coerceIn(0, MAX_RETRY_DOUBLINGS)

private const val MAX_RETRY_DOUBLINGS = 2

/** Works through the persisted queue in one scheduler job and decides when that job is needed. */
@Singleton
class TranscriptionQueueRunner @Inject constructor(
    private val repository: TranscriptionRepository,
    private val executionRunner: TranscriptionExecutionRunner,
    private val executionCoordinator: QueueExecutionCoordinator,
    private val operations: OperationRegistry,
    private val scheduler: QueueScheduler,
    private val backgroundShareNotifier: BackgroundShareNotifier,
) {
    // A run cancelled by Android may still be releasing its claim when the next one starts.
    private val runMutex = Mutex()

    // Guards the two flags, so a file queued while a run ends is seen either by that run or by a new job.
    private val stateMutex = Mutex()
    private var running = false

    // JobScheduler can still list an entry for a moment after its run reported the end.
    private var entryFinished = false

    /** Makes sure waiting files are being worked through or will be. Returns false when Android refuses. */
    suspend fun ensureScheduled(): Boolean {
        executionCoordinator.awaitRecovery()
        return stateMutex.withLock {
            when {
                running || repository.getOldestWaitingJob() == null -> true

                // Rescheduling would restart the wait, or lose the entry if Android now refuses.
                !entryFinished && scheduler.isScheduled() -> true

                else -> scheduler.schedule().also { scheduled -> if (scheduled) entryFinished = false }
            }
        }
    }

    /** Runs waiting files one at a time, including those queued meanwhile, until none is left. */
    suspend fun runUntilEmpty(
        onProgressNotification: suspend (jobId: Int, displayName: String, progressText: UserMessage) -> Unit,
    ) {
        executionCoordinator.awaitRecovery()
        runMutex.withLock {
            stateMutex.withLock { running = true }
            val retryAudio = RetryAudio()
            var emptied = false
            try {
                while (true) {
                    val job = nextJobOrEnd()
                    if (job == null) {
                        emptied = true
                        break
                    }
                    runJob(job, retryAudio, onProgressNotification)
                }
            } finally {
                retryAudio.close()
                if (!emptied) {
                    // Android keeps the entry of a run it stopped, but not of one that failed.
                    val failed = currentCoroutineContext().isActive
                    withContext(NonCancellable) { endRun(entryFinished = failed) }
                }
            }
        }
    }

    private suspend fun nextJobOrEnd(): TranscriptionJob? = stateMutex.withLock {
        repository.getOldestWaitingJob().also { job ->
            if (job == null) {
                running = false
                entryFinished = true
            }
        }
    }

    private suspend fun endRun(entryFinished: Boolean) = stateMutex.withLock {
        running = false
        this.entryFinished = entryFinished
    }

    @Suppress("TooGenericExceptionCaught") // One file's failure must not keep the others from running.
    private suspend fun runJob(
        job: TranscriptionJob,
        retryAudio: RetryAudio,
        onProgressNotification: suspend (jobId: Int, displayName: String, progressText: UserMessage) -> Unit,
    ) {
        try {
            executionRunner.runJob(job.id, retryAudio, onProgressNotification)
        } catch (_: CancellationException) {
            // Either the whole run was stopped or, if it is still active, only this file was cancelled.
            currentCoroutineContext().ensureActive()
        } catch (e: Exception) {
            Log.w(TAG, "Transcription attempt failed with ${e::class.java.name}")
            repository.failUnfinishedJob(job.id, UserMessage(R.string.transcription_failed_unexpected))
        }
        backgroundShareNotifier.cancelBackgroundProcessing(job.id)
        waitBeforeNextAttempt(job.id)
    }

    /** Waits if the file still needs an attempt; cancelling or deleting it ends the wait early. */
    private suspend fun waitBeforeNextAttempt(jobId: Int) {
        try {
            operations.track(OperationKey.Transcription(jobId)) {
                val job = repository.getWaitingJob(jobId)
                if (job != null) delay(retryDelayMillis(job.retryCount))
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    private companion object {
        const val TAG = "TranscriptionQueueRunner"
    }
}
