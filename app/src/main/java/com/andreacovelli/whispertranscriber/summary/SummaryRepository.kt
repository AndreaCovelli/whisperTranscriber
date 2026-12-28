package com.andreacovelli.whispertranscriber.summary

import androidx.room.withTransaction
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.data.SummaryAttempt
import com.andreacovelli.whispertranscriber.data.SummaryAttemptDao
import com.andreacovelli.whispertranscriber.data.TranscriptionHistoryDao
import com.andreacovelli.whispertranscriber.data.TranscriptionJobDao
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

/** The right to write the summary of [transcript], held until the attempt ends or is cancelled. */
data class SummaryClaim(val historyId: Int, val attemptId: String, val transcript: String)

/** Lets at most one attempt at a time summarize a transcript, whether the user or the queue asked for it. */
@Singleton
class SummaryRepository @Inject constructor(
    private val db: AppDatabase,
    private val attemptDao: SummaryAttemptDao,
    private val historyDao: TranscriptionHistoryDao,
    private val jobDao: TranscriptionJobDao,
) {
    fun observeAttempt(historyId: Int): Flow<SummaryAttempt?> = attemptDao.observe(historyId)

    /** Claims a summary the user asked for. It also stands in for the automatic one of a file still in the queue. */
    suspend fun claimManual(historyId: Int, attemptId: String): SummaryClaim? = db.withTransaction {
        start(historyId, attemptId)
    }

    /** Claims the automatic summary for the execution that owns the running job. */
    suspend fun claimAutomatic(jobId: Int, executionOwnerId: String, attemptId: String): SummaryClaim? =
        db.withTransaction {
            val job = jobDao.getJobById(jobId)
            val historyId = job?.historyId
            if (
                historyId == null || !job.isRunning || job.executionOwnerId != executionOwnerId ||
                job.autoSummaryAttempted
            ) {
                null
            } else {
                start(historyId, attemptId)
            }
        }

    private suspend fun start(historyId: Int, attemptId: String): SummaryClaim? {
        val transcript = historyDao.getById(historyId)?.text.orEmpty()
        if (transcript.isBlank() || attemptDao.get(historyId)?.isRunning == true) return null
        attemptDao.start(SummaryAttempt(historyId, attemptId))
        return SummaryClaim(historyId, attemptId, transcript)
    }

    suspend fun succeed(claim: SummaryClaim, summary: String, providerName: String, modelName: String): Boolean =
        db.withTransaction {
            val finished = attemptDao.finish(claim.historyId, claim.attemptId) > 0
            if (finished) {
                historyDao.updateSummary(claim.historyId, summary, providerName, modelName)
                jobDao.markAutoSummaryAttempted(claim.historyId)
            }
            finished
        }

    suspend fun fail(claim: SummaryClaim, error: UserMessage): Boolean = db.withTransaction {
        val failed = attemptDao.fail(claim.historyId, claim.attemptId, StoredMessages.encode(error)) > 0
        if (failed) jobDao.markAutoSummaryAttempted(claim.historyId)
        failed
    }

    /** Gives up an interrupted attempt without a result, so it can run again. */
    suspend fun release(attemptId: String) {
        attemptDao.release(attemptId)
    }

    /** Ends the running attempt, or dismisses the failed one; a late result is then rejected. */
    suspend fun cancel(historyId: Int) {
        attemptDao.delete(historyId)
    }
}
