package com.andreacovelli.whispertranscriber

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.andreacovelli.whispertranscriber.di.ApplicationScope
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Checks the queue after a restart. Android restores the queue job itself, except one it had delayed after
 * several interruptions. The app cannot schedule a new one from here, so the user is asked to open it.
 */
@AndroidEntryPoint
class QueueRestartReceiver : BroadcastReceiver() {
    @Inject
    lateinit var queueService: TranscriptionQueueService

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val pendingResult = goAsync()
        applicationScope.launch {
            try {
                queueService.resumePendingQueue()
            } finally {
                pendingResult.finish()
            }
        }
    }
}
