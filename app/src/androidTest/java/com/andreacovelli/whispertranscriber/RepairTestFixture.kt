package com.andreacovelli.whispertranscriber

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.andreacovelli.whispertranscriber.background.BackgroundShareNotifier
import com.andreacovelli.whispertranscriber.background.StoredResultPublisher
import com.andreacovelli.whispertranscriber.background.SummaryRequestState
import com.andreacovelli.whispertranscriber.background.SummaryScheduler
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.data.RoomHistoryRepository
import com.andreacovelli.whispertranscriber.queue.OperationRegistry
import com.andreacovelli.whispertranscriber.queue.QueueExecutionCoordinator
import com.andreacovelli.whispertranscriber.queue.QueueScheduler
import com.andreacovelli.whispertranscriber.queue.QueuedAudioStore
import com.andreacovelli.whispertranscriber.queue.TranscriptionQueueRunner
import com.andreacovelli.whispertranscriber.security.DefaultGenAiClientFactory
import com.andreacovelli.whispertranscriber.services.SummarizationService
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.services.UndoableHistoryService
import com.andreacovelli.whispertranscriber.settings.ApiKeyManager
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.summary.SummaryRepository
import com.andreacovelli.whispertranscriber.transcription.ProviderTranscriberFactory
import com.andreacovelli.whispertranscriber.transcription.TranscriptionAudioPreparer
import com.andreacovelli.whispertranscriber.transcription.TranscriptionExecutionRunner
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** Real Room, storage, and queue orchestration; only OS scheduling is recorded. */
internal class RepairTestFixture(
    context: Context,
    queryCallback: RoomDatabase.QueryCallback? = null,
    val settings: ApiKeyManager = ApiKeyManager(context),
    httpClient: OkHttpClient = OkHttpClient(),
) : AutoCloseable {
    val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).apply {
        if (queryCallback != null) setQueryCallback(queryCallback, Runnable::run)
    }.build()
    val history =
        RoomHistoryRepository(db, db.transcriptionHistoryDao(), db.transcriptionJobDao(), db.summaryAttemptDao())
    val repository = TranscriptionRepository(db, db.transcriptionJobDao(), history, db.summaryAttemptDao())
    val summaries =
        SummaryRepository(db, db.summaryAttemptDao(), db.transcriptionHistoryDao(), db.transcriptionJobDao())
    val operations = OperationRegistry()
    val coordinator = QueueExecutionCoordinator(repository, operations)
    val notifier = BackgroundShareNotifier(context)
    val publisher = StoredResultPublisher(db, notifier)
    val audioStore = QueuedAudioStore(context, Dispatchers.IO)
    val scheduler = FakeQueueScheduler()
    private val clients = DefaultGenAiClientFactory(httpClient)
    val summaryService = SummarizationService(
        settings,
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
    val summaryScheduler = FakeSummaryScheduler()
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val undoableHistory = UndoableHistoryService(history, queue, summaryScheduler, applicationScope)

    /** Waits for the changes [undoableHistory] started, which outlive the screen that made them. */
    suspend fun awaitHistoryChanges() {
        val changes = applicationScope.coroutineContext.job.children
        // A finished change may have started another one.
        while (changes.any()) changes.forEach { it.join() }
    }

    override fun close() {
        runBlocking { awaitHistoryChanges() }
        db.close()
    }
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

/** Records summary requests; a test sets their [state]. */
internal class FakeSummaryScheduler : SummaryScheduler {
    val requests = MutableStateFlow<List<Pair<Int, SummarizationSettings>>>(emptyList())
    val cancelled = MutableStateFlow<Int?>(null)
    val state = MutableStateFlow(SummaryRequestState.NONE)

    override suspend fun enqueue(historyId: Int, settings: SummarizationSettings) {
        requests.value += historyId to settings
    }

    override fun requestState(historyId: Int): Flow<SummaryRequestState> = state

    override suspend fun cancel(historyId: Int) {
        cancelled.value = historyId
    }
}
