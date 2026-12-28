package com.andreacovelli.whispertranscriber.queue

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.andreacovelli.whispertranscriber.TranscriptionQueueJobService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// WorkManager runs user-requested summaries and shares the app's JobScheduler ID space with the queue job.
const val WORK_MANAGER_JOB_ID_RANGE_MIN = 100_000
const val WORK_MANAGER_JOB_ID_RANGE_MAX = 199_999

/** JobScheduler ID of the queue job, which also identifies its notification. */
const val QUEUE_JOB_ID = 200_000

private const val INTERRUPTION_BACKOFF_MILLIS = 30_000L

/** Asks Android to run the one job that works through the transcription queue. */
interface QueueScheduler {
    /** Whether the queue job is waiting to start or running. */
    fun isScheduled(): Boolean

    /**
     * Schedules the queue job, replacing an existing entry and stopping it if it is running. Returns false
     * when Android refuses, which it does unless the app is visible or was when it started a foreground service.
     */
    fun schedule(): Boolean
}

@Singleton
class AndroidQueueScheduler @Inject constructor(@param:ApplicationContext private val context: Context) :
    QueueScheduler {
    private val jobScheduler get() = context.getSystemService(JobScheduler::class.java)

    override fun isScheduled(): Boolean = jobScheduler.getPendingJob(QUEUE_JOB_ID) != null

    override fun schedule(): Boolean {
        val jobInfo = JobInfo.Builder(QUEUE_JOB_ID, ComponentName(context, TranscriptionQueueJobService::class.java))
            .setUserInitiated(true)
            .setPersisted(true)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            // Applies only when Android interrupts a run; provider retries are timed inside the run.
            .setBackoffCriteria(INTERRUPTION_BACKOFF_MILLIS, JobInfo.BACKOFF_POLICY_LINEAR)
            .build()
        return try {
            jobScheduler.schedule(jobInfo) == JobScheduler.RESULT_SUCCESS
        } catch (_: RuntimeException) {
            // JobScheduler can reject permission checks or scheduling.
            false
        }
    }
}
