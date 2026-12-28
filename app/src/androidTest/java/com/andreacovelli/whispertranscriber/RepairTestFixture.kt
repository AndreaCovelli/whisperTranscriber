package com.andreacovelli.whispertranscriber

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.andreacovelli.whispertranscriber.background.BackgroundShareNotifier
import com.andreacovelli.whispertranscriber.background.StoredResultPublisher
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.data.RoomHistoryRepository
import com.andreacovelli.whispertranscriber.queue.JobOperationRegistry
import com.andreacovelli.whispertranscriber.queue.QueueExecutionCoordinator
import com.andreacovelli.whispertranscriber.queue.QueueScheduler
import com.andreacovelli.whispertranscriber.queue.QueuedAudioStore
import com.andreacovelli.whispertranscriber.queue.TranscriptionQueueRunner
import com.andreacovelli.whispertranscriber.security.DefaultGenAiClientFactory
import com.andreacovelli.whispertranscriber.services.SummarizationService
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.settings.ApiKeyManager
import com.andreacovelli.whispertranscriber.summary.TranscriptionSummarizationRepository
import com.andreacovelli.whispertranscriber.transcription.ProviderTranscriberFactory
import com.andreacovelli.whispertranscriber.transcription.TranscriptionAudioPreparer
import com.andreacovelli.whispertranscriber.transcription.TranscriptionExecutionRunner
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import okhttp3.OkHttpClient

/** Real Room, storage, and queue orchestration; only OS scheduling is recorded. */
internal class RepairTestFixture(
    context: Context,
    queryCallback: RoomDatabase.QueryCallback? = null,
    val settings: ApiKeyManager = ApiKeyManager(context),
) : AutoCloseable {
    val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).apply {
        if (queryCallback != null) setQueryCallback(queryCallback, Runnable::run)
    }.build()
    val history = RoomHistoryRepository(db, db.transcriptionHistoryDao(), db.transcriptionJobDao())
    val repository = TranscriptionRepository(db, db.transcriptionJobDao(), db.transcriptionHistoryDao(), history)
    val summaries = TranscriptionSummarizationRepository(db, db.transcriptionJobSummarizationDao(), history)
    val operations = JobOperationRegistry()
    val coordinator = QueueExecutionCoordinator(repository, operations)
    val notifier = BackgroundShareNotifier(context)
    val publisher = StoredResultPublisher(db, notifier)
    val audioStore = QueuedAudioStore(context, Dispatchers.IO)
    val scheduler = FakeQueueScheduler()
    private val httpClient = OkHttpClient()
    private val clients = DefaultGenAiClientFactory(httpClient)
    val summaryService = SummarizationService(
        settings,
        repository,
        summaries,
        clients,
        coordinator,
        operations,
        Dispatchers.IO,
    )
    val runner = TranscriptionExecutionRunner(
        context,
        repository,
        coordinator,
        summaryService,
        notifier,
        publisher,
        audioStore,
        TranscriptionAudioPreparer(context, Dispatchers.IO),
        ProviderTranscriberFactory(settings, clients, httpClient, Dispatchers.IO),
        Dispatchers.IO,
    )
    val queueRunner = TranscriptionQueueRunner(repository, runner, coordinator, operations, scheduler, notifier)
    val queue = TranscriptionQueueService(
        settings,
        repository,
        audioStore,
        queueRunner,
        history,
        notifier,
        coordinator,
        operations,
    )

    override fun close() = db.close()
}

/** Records scheduling requests; [allowed] is false while Android would refuse them. */
internal class FakeQueueScheduler : QueueScheduler {
    @Volatile var allowed = true

    @Volatile var scheduled = false
    val scheduleCount = AtomicInteger()

    override fun isScheduled(): Boolean = scheduled

    override fun schedule(): Boolean {
        if (!allowed) return false
        scheduled = true
        scheduleCount.incrementAndGet()
        return true
    }
}
