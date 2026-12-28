package com.andreacovelli.whispertranscriber.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.room.withTransaction
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.history.HistoryExportFormat
import com.andreacovelli.whispertranscriber.history.HistoryExportWriter
import com.andreacovelli.whispertranscriber.history.buildHistorySearchQuery
import java.io.File
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

interface HistoryRepository {
    fun getPagedHistory(rawQuery: String): Flow<PagingData<TranscriptionHistory>>

    suspend fun hasHistory(): Boolean

    suspend fun getById(id: Int): TranscriptionHistory?

    fun observeById(id: Int): Flow<TranscriptionHistory?>

    /** The saved transcript or summary, or "" when there is none. */
    suspend fun getContent(id: Int, field: HistoryContentField): String

    suspend fun exportHistory(
        format: HistoryExportFormat,
        temporaryDirectory: File,
        openDestination: () -> OutputStream,
    )

    suspend fun insert(historyItem: TranscriptionHistory): Int

    /** Replaces the transcript and drops summary attempts made from the old text. */
    suspend fun updateTranscript(id: Int, text: String)

    /** Clears [field], ends the work that could still fill it, and returns what an undo needs. */
    suspend fun clearContent(id: Int, field: HistoryContentField): ClearedContent?

    /** Puts [cleared] back unless the field was filled again. */
    suspend fun restoreContent(cleared: ClearedContent): Boolean

    suspend fun deleteById(id: Int): List<HistoryJobCleanup>

    suspend fun deleteAll(): List<HistoryJobCleanup>
}

enum class HistoryContentField { TRANSCRIPT, SUMMARY }

/** Text removed from [historyId]; the provider and model are kept only for summaries. */
data class ClearedContent(
    val historyId: Int,
    val field: HistoryContentField,
    val text: String,
    val summaryProviderName: String = "",
    val summaryModel: String = "",
    val linkedJobs: List<HistoryJobCleanup> = emptyList(),
)

data class HistoryJobCleanup(val jobId: Int, val stagedFilePath: String?)

private fun Long.toHistoryId(): Int {
    require(this in 0..Int.MAX_VALUE.toLong()) { "History id out of Int range: $this" }
    return toInt()
}

@Singleton
class RoomHistoryRepository @Inject constructor(
    private val db: AppDatabase,
    private val historyDao: TranscriptionHistoryDao,
    private val jobDao: TranscriptionJobDao,
    private val summaryAttemptDao: SummaryAttemptDao,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HistoryRepository {
    override fun getPagedHistory(rawQuery: String): Flow<PagingData<TranscriptionHistory>> {
        val ftsQuery = buildHistorySearchQuery(rawQuery)
        return Pager(
            config = PagingConfig(pageSize = 20, enablePlaceholders = true),
            pagingSourceFactory = {
                if (ftsQuery.isBlank()) {
                    historyDao.getAllHistoryPaged()
                } else {
                    historyDao.searchHistoryPaged(ftsQuery)
                }
            },
        ).flow
    }

    override suspend fun hasHistory(): Boolean = historyDao.hasHistory()

    override suspend fun getById(id: Int): TranscriptionHistory? = historyDao.getById(id)

    override fun observeById(id: Int): Flow<TranscriptionHistory?> = historyDao.observeById(id)

    override suspend fun getContent(id: Int, field: HistoryContentField): String {
        val item = historyDao.getById(id) ?: return ""
        return when (field) {
            HistoryContentField.TRANSCRIPT -> item.text
            HistoryContentField.SUMMARY -> item.summary
        }
    }

    override suspend fun exportHistory(
        format: HistoryExportFormat,
        temporaryDirectory: File,
        openDestination: () -> OutputStream,
    ) = withContext(ioDispatcher) {
        val temporaryFile = File.createTempFile("history-export-", ".tmp", temporaryDirectory)
        try {
            temporaryFile.bufferedWriter(Charsets.UTF_8).use { writer ->
                // A deferred read-only transaction reads one consistent WAL snapshot without taking the
                // write lock, so queue and history writes are not blocked for the whole export. It is
                // bound to this thread, so nothing in this block may suspend.
                val database = db.openHelper.writableDatabase
                database.beginTransactionReadOnly()
                try {
                    val export = HistoryExportWriter(writer, format)
                    var previous: TranscriptionHistory? = null
                    while (true) {
                        ensureActive()
                        val page = historyDao.getHistoryExportPage(100, previous?.timestamp, previous?.id)
                        if (page.isEmpty()) break
                        page.forEach(export::append)
                        previous = page.last()
                    }
                    export.finish()
                    database.setTransactionSuccessful()
                } finally {
                    database.endTransaction()
                }
            }
            currentCoroutineContext().ensureActive()
            openDestination().use { output ->
                temporaryFile.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            temporaryFile.delete()
        }
    }

    override suspend fun insert(historyItem: TranscriptionHistory): Int = historyDao.insert(historyItem).toHistoryId()

    override suspend fun updateTranscript(id: Int, text: String) = db.withTransaction {
        summaryAttemptDao.delete(id)
        historyDao.updateText(id, text)
    }

    override suspend fun clearContent(id: Int, field: HistoryContentField): ClearedContent? = db.withTransaction {
        val item = historyDao.getById(id) ?: return@withTransaction null
        val linkedJobs = jobDao.getJobCleanupByHistoryId(id)
        summaryAttemptDao.delete(id)
        when (field) {
            HistoryContentField.TRANSCRIPT -> {
                jobDao.markTranscriptCleared(id, System.currentTimeMillis())
                historyDao.updateText(id, "")
                ClearedContent(id, field, item.text, linkedJobs = linkedJobs)
            }

            HistoryContentField.SUMMARY -> {
                jobDao.markSummaryCleared(id, System.currentTimeMillis())
                historyDao.updateSummary(id, "", "", "")
                ClearedContent(id, field, item.summary, item.summaryProviderName, item.summaryModel, linkedJobs)
            }
        }
    }

    override suspend fun restoreContent(cleared: ClearedContent): Boolean = db.withTransaction {
        when (cleared.field) {
            HistoryContentField.TRANSCRIPT -> {
                val restored = historyDao.restoreText(cleared.historyId, cleared.text) > 0
                if (restored) jobDao.markTranscriptRestored(cleared.historyId)
                restored
            }

            HistoryContentField.SUMMARY -> historyDao.restoreSummary(
                cleared.historyId,
                cleared.text,
                cleared.summaryProviderName,
                cleared.summaryModel,
            ) > 0
        }
    }

    // Deleting a history row also deletes its summary attempt.
    override suspend fun deleteById(id: Int): List<HistoryJobCleanup> = db.withTransaction {
        val linkedJobs = jobDao.getJobCleanupByHistoryId(id)
        jobDao.deleteByHistoryId(id)
        historyDao.deleteById(id)
        linkedJobs
    }

    override suspend fun deleteAll(): List<HistoryJobCleanup> = db.withTransaction {
        val linkedJobs = jobDao.getAllHistoryLinkedJobCleanup()
        jobDao.deleteAllWithHistory()
        historyDao.deleteAllHistory()
        linkedJobs
    }
}
