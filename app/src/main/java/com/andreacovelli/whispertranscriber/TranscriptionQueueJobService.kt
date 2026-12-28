package com.andreacovelli.whispertranscriber

import android.app.Notification
import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import com.andreacovelli.whispertranscriber.background.BackgroundShareNotifier
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.queue.QUEUE_JOB_ID
import com.andreacovelli.whispertranscriber.queue.TranscriptionQueueRunner
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** The app's single user-initiated job: one run works through every waiting file. */
@AndroidEntryPoint
class TranscriptionQueueJobService : JobService() {
    @Inject
    lateinit var queueRunner: TranscriptionQueueRunner

    @Inject
    lateinit var backgroundShareNotifier: BackgroundShareNotifier

    @Inject
    @IoDispatcher
    lateinit var ioDispatcher: CoroutineDispatcher

    // Lazy because Hilt injects the dispatcher in onCreate, after property initialization.
    private val serviceScope by lazy { CoroutineScope(SupervisorJob() + ioDispatcher) }
    private var run: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        showNotification(params, backgroundShareNotifier.buildQueueStartingNotification())
        run = serviceScope.launch { runQueue(params) }
        return true
    }

    // Uncaught failures must not crash the process, and any escaped failure must still finish the job.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun runQueue(params: JobParameters) {
        try {
            queueRunner.runUntilEmpty { jobId, displayName, progressText ->
                showNotification(
                    params,
                    backgroundShareNotifier.buildProcessingNotification(jobId, displayName, progressText),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Transcription queue stopped with ${e::class.java.name}")
        }
        jobFinished(params, false)
    }

    /** Android stopped the run, for example because the network was lost; it restarts the job later. */
    override fun onStopJob(params: JobParameters): Boolean {
        run?.cancel()
        return true
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun showNotification(params: JobParameters, notification: Notification) {
        setNotification(params, QUEUE_JOB_ID, notification, JOB_END_NOTIFICATION_POLICY_REMOVE)
    }

    private companion object {
        const val TAG = "TranscriptionQueueJob"
    }
}
