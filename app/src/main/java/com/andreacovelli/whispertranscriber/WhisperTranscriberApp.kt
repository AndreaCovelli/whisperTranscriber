package com.andreacovelli.whispertranscriber

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.andreacovelli.whispertranscriber.di.ApplicationScope
import com.andreacovelli.whispertranscriber.queue.WORK_MANAGER_JOB_ID_RANGE_MAX
import com.andreacovelli.whispertranscriber.queue.WORK_MANAGER_JOB_ID_RANGE_MIN
import com.andreacovelli.whispertranscriber.recording.AudioRecordingController
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@HiltAndroidApp
class WhisperTranscriberApp :
    Application(),
    Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var queueService: TranscriptionQueueService

    @Inject
    lateinit var recordingController: AudioRecordingController

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        applicationScope.launch {
            queueService.recoverAndMaintainQueue()
        }
        applicationScope.launch {
            recordingController.recoverInterruptedRecordings()
        }
        applicationScope.launch {
            queueService.keepQueuedAutoSummaryInSync()
        }
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setJobSchedulerJobIdRange(
                WORK_MANAGER_JOB_ID_RANGE_MIN,
                WORK_MANAGER_JOB_ID_RANGE_MAX,
            )
            .build()
}
