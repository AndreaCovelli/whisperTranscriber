package com.andreacovelli.whispertranscriber.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.andreacovelli.whispertranscriber.history.PREVIEW_LENGTH
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CLEARED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import kotlinx.coroutines.flow.Flow

@Dao
// This DAO keeps owner-checked queue state transitions together so each SQL update stays atomic.
@Suppress("TooManyFunctions")
interface TranscriptionJobDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(job: TranscriptionJob): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(jobs: List<TranscriptionJob>): List<Long>

    @Query(
        """
        UPDATE active_jobs
        SET status = '$JOB_STATUS_RUNNING',
            statusMessage = :statusMessage,
            progress = :progress
        WHERE id = :id
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun updateStatusAndProgress(id: Int, ownerId: String, statusMessage: String, progress: Float): Int

    @Query(
        """
        UPDATE active_jobs
        SET historyId = :historyId,
            progress = 1,
            status = '$JOB_STATUS_COMPLETED',
            error = NULL,
            retryCount = 0
        WHERE id = :id
          AND executionOwnerId = :ownerId
          AND isRunning = 1
        """,
    )
    suspend fun updateResult(id: Int, ownerId: String, historyId: Int?): Int

    @Query(
        """
        UPDATE active_jobs
        SET error = :error,
            isRunning = 0,
            executionOwnerId = '',
            status = :status,
            retryCount = 0,
            finishedAt = :finishedAt
        WHERE id = :id
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun updateError(id: Int, ownerId: String, error: String, status: String, finishedAt: Long): Int

    @Query(
        """
        UPDATE active_jobs
        SET error = NULL,
            isRunning = 0,
            executionOwnerId = '',
            status = '$JOB_STATUS_RETRY_SCHEDULED',
            retryCount = retryCount + 1
        WHERE id = :id
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun markRetryScheduled(id: Int, ownerId: String): Int

    @Query(
        """
        UPDATE active_jobs
        SET status = '$JOB_STATUS_RUNNING',
            statusMessage = :statusMessage
        WHERE id = :id
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun updateStatus(id: Int, ownerId: String, statusMessage: String): Int

    @Query(
        """
        UPDATE active_jobs SET status = '$JOB_STATUS_ERROR', error = :message,
            finishedAt = :finishedAt, executionOwnerId = '', isRunning = 0, retryCount = 0
        WHERE id = :id
          AND (isRunning = 1 OR status IN ('$JOB_STATUS_QUEUED', '$JOB_STATUS_RETRY_SCHEDULED'))
        """,
    )
    suspend fun failUnfinishedJob(id: Int, message: String, finishedAt: Long): Int

    @Query(
        """
        UPDATE active_jobs
        SET stagedFilePath = NULL
        WHERE id = :id
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun clearStagedFilePath(id: Int, ownerId: String): Int

    @Query(
        """
        UPDATE active_jobs
        SET isRunning = 0,
            executionOwnerId = '',
            status = '$JOB_STATUS_QUEUED'
        WHERE id = :id
          AND isRunning = 1
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun resetRunningToQueued(id: Int, ownerId: String): Int

    @Query(
        """
        UPDATE active_jobs
        SET isRunning = 0,
            executionOwnerId = '',
            status = '$JOB_STATUS_COMPLETED',
            progress = 1,
            error = NULL,
            finishedAt = :finishedAt
        WHERE id = :id
          AND isRunning = 1
          AND executionOwnerId = :ownerId
        """,
    )
    suspend fun markRunningAsCompleted(id: Int, ownerId: String, finishedAt: Long): Int

    @Query(
        """
        UPDATE active_jobs
        SET isRunning = 0,
            executionOwnerId = '',
            status = '$JOB_STATUS_QUEUED'
        WHERE id = :id
          AND executionOwnerId = :ownerId
          AND (isRunning = 1 OR status = '$JOB_STATUS_RETRY_SCHEDULED')
        """,
    )
    suspend fun requeueOrphanedExecution(id: Int, ownerId: String): Int

    /** Marks jobs whose transcript was cleared; their result is no longer published. */
    @Query(
        """
        UPDATE active_jobs
        SET error = NULL,
            progress = 0,
            status = '$JOB_STATUS_CLEARED',
            executionOwnerId = '',
            isRunning = 0,
            autoSummaryAttempted = 1,
            notifyResult = 0,
            finishedAt = :finishedAt
        WHERE historyId = :historyId
        """,
    )
    suspend fun markTranscriptCleared(historyId: Int, finishedAt: Long): Int

    @Query(
        """
        UPDATE active_jobs
        SET status = '$JOB_STATUS_COMPLETED',
            progress = 1
        WHERE historyId = :historyId
          AND status = '$JOB_STATUS_CLEARED'
        """,
    )
    suspend fun markTranscriptRestored(historyId: Int): Int

    /** Ends jobs whose summary was cleared, including one still summarizing; their result is no longer published. */
    @Query(
        """
        UPDATE active_jobs
        SET autoSummaryAttempted = 1,
            isRunning = 0,
            executionOwnerId = '',
            notifyResult = 0,
            status = CASE WHEN status = '$JOB_STATUS_CLEARED' THEN status ELSE '$JOB_STATUS_COMPLETED' END,
            finishedAt = :finishedAt
        WHERE historyId = :historyId
        """,
    )
    suspend fun markSummaryCleared(historyId: Int, finishedAt: Long): Int

    @Query(
        """
        WITH recent_terminal AS (
            SELECT id
            FROM active_jobs
            WHERE status IN (
                '$JOB_STATUS_COMPLETED',
                '$JOB_STATUS_ERROR',
                '$JOB_STATUS_CANCELLED',
                '$JOB_STATUS_CLEARED'
            )
              AND isRunning = 0
            ORDER BY finishedAt DESC, id DESC
            LIMIT 100
        )
        SELECT j.*, h.id AS result_id, h.language AS result_language, h.model AS result_model,
               substr(ltrim(h.text, char(9,10,11,12,13,32)), 1, $PREVIEW_LENGTH) AS result_text,
               substr(ltrim(h.summary, char(9,10,11,12,13,32)), 1, $PREVIEW_LENGTH) AS result_summary,
               a.historyId AS attempt_historyId, a.attemptId AS attempt_attemptId, a.error AS attempt_error
        FROM active_jobs AS j
        LEFT JOIN transcription_history AS h ON h.id = j.historyId
        LEFT JOIN summary_attempts AS a ON a.historyId = j.historyId
        WHERE status NOT IN (
            '$JOB_STATUS_COMPLETED',
            '$JOB_STATUS_ERROR',
            '$JOB_STATUS_CANCELLED',
            '$JOB_STATUS_CLEARED'
        )
           OR isRunning = 1
           OR j.id IN (SELECT id FROM recent_terminal)
        ORDER BY j.timestamp ASC, j.id ASC
        """,
    )
    fun getAllJobs(): Flow<List<JobWithResult>>

    @Query("SELECT * FROM active_jobs WHERE id = :id")
    suspend fun getJobById(id: Int): TranscriptionJob?

    @Query("SELECT EXISTS(SELECT 1 FROM active_jobs WHERE uri = :uri)")
    suspend fun existsWithUri(uri: String): Boolean

    @Query("SELECT id AS jobId, stagedFilePath FROM active_jobs WHERE historyId = :historyId")
    suspend fun getJobCleanupByHistoryId(historyId: Int): List<HistoryJobCleanup>

    /** The unfinished job of a saved transcript, which may still summarize it automatically. */
    @Query(
        """
        SELECT *
        FROM active_jobs
        WHERE historyId = :historyId
          AND (isRunning = 1 OR status IN ('$JOB_STATUS_QUEUED', '$JOB_STATUS_RETRY_SCHEDULED'))
        LIMIT 1
        """,
    )
    suspend fun getUnfinishedJobByHistoryId(historyId: Int): TranscriptionJob?

    @Query("UPDATE active_jobs SET autoSummaryAttempted = 1 WHERE historyId = :historyId")
    suspend fun markAutoSummaryAttempted(historyId: Int): Int

    @Query("SELECT id AS jobId, stagedFilePath FROM active_jobs WHERE historyId IS NOT NULL")
    suspend fun getAllHistoryLinkedJobCleanup(): List<HistoryJobCleanup>

    @Query(
        """
        SELECT *
        FROM active_jobs
        WHERE isRunning = 1
           OR status = '$JOB_STATUS_RETRY_SCHEDULED'
        """,
    )
    suspend fun getRecoverableJobs(): List<TranscriptionJob>

    @Query(
        """
        SELECT *
        FROM active_jobs
        WHERE status IN ('$JOB_STATUS_QUEUED', '$JOB_STATUS_RETRY_SCHEDULED')
        ORDER BY timestamp ASC, id ASC
        LIMIT 1
        """,
    )
    suspend fun getOldestWaitingJob(): TranscriptionJob?

    @Query(
        """
        SELECT COUNT(*)
        FROM active_jobs
        WHERE status NOT IN (
            '$JOB_STATUS_COMPLETED',
            '$JOB_STATUS_ERROR',
            '$JOB_STATUS_CANCELLED',
            '$JOB_STATUS_CLEARED'
        )
           OR isRunning = 1
        """,
    )
    suspend fun countNonterminalJobs(): Int

    @Query(
        """
        UPDATE active_jobs
        SET isRunning = 1,
            executionOwnerId = :ownerId,
            status = '$JOB_STATUS_RUNNING',
            statusMessage = :statusMessage
        WHERE id = :jobId
          AND isRunning = 0
          AND status IN ('$JOB_STATUS_QUEUED', '$JOB_STATUS_RETRY_SCHEDULED')
          AND NOT EXISTS (SELECT 1 FROM active_jobs WHERE id != :jobId AND isRunning = 1)
        """,
    )
    suspend fun claimJobForExecution(jobId: Int, ownerId: String, statusMessage: String): Int

    @Query(
        """
        UPDATE active_jobs
        SET status = '$JOB_STATUS_QUEUED',
            progress = 0,
            error = NULL,
            isRunning = 0,
            autoSummaryAttempted = 0,
            executionOwnerId = '',
            retryCount = 0,
            finishedAt = 0,
            historyId = NULL,
            providerName = :providerName,
            requestedModel = :requestedModel,
            summarizeAfterTranscription = :summarizeAfterTranscription,
            notifyResult = :notifyResult,
            queuedSummarizerProviderName = :queuedSummarizerProviderName,
            queuedSummarizerCustomModelName = :queuedSummarizerCustomModelName,
            speakerDiarizationEnabled = :speakerDiarizationEnabled,
            languageHint = :languageHint,
            vocabulary = :vocabulary,
            cleanTranscriptEnabled = :cleanTranscriptEnabled
        WHERE id = :jobId
          AND status IN ('$JOB_STATUS_ERROR', '$JOB_STATUS_CANCELLED')
          AND isRunning = 0
        """,
    )
    suspend fun retryById(
        jobId: Int,
        providerName: String,
        requestedModel: String?,
        summarizeAfterTranscription: Boolean,
        notifyResult: Boolean,
        queuedSummarizerProviderName: String,
        queuedSummarizerCustomModelName: String,
        speakerDiarizationEnabled: Boolean,
        languageHint: String,
        vocabulary: String,
        cleanTranscriptEnabled: Boolean,
    ): Int

    /** Finished files that "Clear completed" removes; failed ones that still hold audio stay for a retry. */
    @Query(
        """
        SELECT *
        FROM active_jobs
        WHERE status IN (
            '$JOB_STATUS_COMPLETED',
            '$JOB_STATUS_ERROR',
            '$JOB_STATUS_CANCELLED',
            '$JOB_STATUS_CLEARED'
        )
          AND isRunning = 0
          AND (historyId IS NOT NULL OR COALESCE(stagedFilePath, '') = '')
        """,
    )
    suspend fun getCompletedJobs(): List<TranscriptionJob>

    @Query(
        """
        SELECT *
        FROM active_jobs
        WHERE finishedAt > 0
          AND finishedAt < :cutoff
          AND status IN (
              '$JOB_STATUS_COMPLETED',
              '$JOB_STATUS_ERROR',
              '$JOB_STATUS_CANCELLED',
              '$JOB_STATUS_CLEARED'
          )
          AND isRunning = 0
        """,
    )
    suspend fun getExpiredTerminalJobs(cutoff: Long): List<TranscriptionJob>

    @Query(
        """
        DELETE FROM active_jobs
        WHERE id = :jobId
          AND executionOwnerId = ''
        """,
    )
    suspend fun deleteById(jobId: Int): Int

    @Query(
        """
        DELETE FROM active_jobs
        WHERE historyId = :historyId
        """,
    )
    suspend fun deleteByHistoryId(historyId: Int): Int

    @Query(
        """
        DELETE FROM active_jobs
        WHERE historyId IS NOT NULL
        """,
    )
    suspend fun deleteAllWithHistory(): Int

    @Query(
        """
        DELETE FROM active_jobs
        WHERE id IN (:jobIds)
          AND status IN (
              '$JOB_STATUS_COMPLETED',
              '$JOB_STATUS_ERROR',
              '$JOB_STATUS_CANCELLED',
              '$JOB_STATUS_CLEARED'
          )
          AND isRunning = 0
          AND executionOwnerId = ''
        """,
    )
    suspend fun deleteCompletedByIds(jobIds: List<Int>): Int

    @Query(
        """
        UPDATE active_jobs
        SET executionOwnerId = '',
            isRunning = 0
        WHERE id = :jobId
        """,
    )
    suspend fun invalidateOwners(jobId: Int): Int

    @Query(
        """
        UPDATE active_jobs
        SET executionOwnerId = '',
            isRunning = 0,
            status = CASE WHEN historyId IS NULL THEN '$JOB_STATUS_CANCELLED' ELSE '$JOB_STATUS_COMPLETED' END,
            error = CASE WHEN historyId IS NULL THEN :cancelledMessage ELSE NULL END,
            finishedAt = :finishedAt
        WHERE id = :jobId
        """,
    )
    suspend fun cancelJob(jobId: Int, cancelledMessage: String, finishedAt: Long): Int

    @Query(
        """
        DELETE FROM active_jobs
        WHERE finishedAt > 0
          AND finishedAt < :cutoff
          AND status IN (
              '$JOB_STATUS_COMPLETED',
              '$JOB_STATUS_ERROR',
              '$JOB_STATUS_CANCELLED',
              '$JOB_STATUS_CLEARED'
          )
          AND isRunning = 0
        """,
    )
    suspend fun deleteExpiredTerminalJobs(cutoff: Long): Int

    @Query(
        """
        SELECT stagedFilePath
        FROM active_jobs
        WHERE stagedFilePath IS NOT NULL
          AND (
              status IN (
                  '$JOB_STATUS_QUEUED',
                  '$JOB_STATUS_RETRY_SCHEDULED',
                  '$JOB_STATUS_ERROR',
                  '$JOB_STATUS_CANCELLED'
              )
              OR isRunning = 1
          )
        """,
    )
    suspend fun getReferencedStagedFilePaths(): List<String>

    /** Rewrites the post-transcription summary choice of jobs whose automatic summary has not concluded. */
    @Query(
        """
        UPDATE active_jobs
        SET summarizeAfterTranscription = :summarizeAfterTranscription,
            queuedSummarizerProviderName = :queuedSummarizerProviderName,
            queuedSummarizerCustomModelName = :queuedSummarizerCustomModelName,
            queuedSummaryStyle = :queuedSummaryStyle,
            queuedSummaryCustomPrompt = :queuedSummaryCustomPrompt
        WHERE autoSummaryAttempted = 0
          AND (historyId IS NULL OR isRunning = 1)
        """,
    )
    suspend fun updateQueuedAutoSummary(
        summarizeAfterTranscription: Boolean,
        queuedSummarizerProviderName: String,
        queuedSummarizerCustomModelName: String,
        queuedSummaryStyle: String,
        queuedSummaryCustomPrompt: String,
    ): Int

    /** Sets the automatic-summary style of a job that [retryById] has just requeued. */
    @Query(
        """
        UPDATE active_jobs
        SET queuedSummaryStyle = :queuedSummaryStyle,
            queuedSummaryCustomPrompt = :queuedSummaryCustomPrompt
        WHERE id = :jobId
        """,
    )
    suspend fun updateQueuedSummaryStyle(jobId: Int, queuedSummaryStyle: String, queuedSummaryCustomPrompt: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTranscribedPart(part: TranscribedPart)

    @Query("SELECT * FROM transcribed_parts WHERE jobId = :jobId ORDER BY startSample")
    suspend fun getTranscribedParts(jobId: Int): List<TranscribedPart>

    @Query("DELETE FROM transcribed_parts WHERE jobId = :jobId")
    suspend fun deleteTranscribedParts(jobId: Int)
}
