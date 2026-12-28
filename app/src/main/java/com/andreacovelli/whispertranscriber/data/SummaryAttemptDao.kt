package com.andreacovelli.whispertranscriber.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SummaryAttemptDao {
    @Query("SELECT * FROM summary_attempts WHERE historyId = :historyId")
    fun observe(historyId: Int): Flow<SummaryAttempt?>

    @Query("SELECT * FROM summary_attempts WHERE historyId = :historyId")
    suspend fun get(historyId: Int): SummaryAttempt?

    /** Starts [attempt], replacing the last failure. Callers check first that no attempt is running. */
    @Upsert
    suspend fun start(attempt: SummaryAttempt)

    @Query(
        """
        UPDATE summary_attempts
        SET error = :error
        WHERE historyId = :historyId
          AND attemptId = :attemptId
          AND error IS NULL
        """,
    )
    suspend fun fail(historyId: Int, attemptId: String, error: String): Int

    /** Ends a running attempt. Returns 0 if [attemptId] no longer runs. */
    @Query(
        """
        DELETE FROM summary_attempts
        WHERE historyId = :historyId
          AND attemptId = :attemptId
          AND error IS NULL
        """,
    )
    suspend fun finish(historyId: Int, attemptId: String): Int

    /** Removes the attempt if it is still running, wherever it was claimed. */
    @Query("DELETE FROM summary_attempts WHERE attemptId = :attemptId AND error IS NULL")
    suspend fun release(attemptId: String): Int

    @Query("DELETE FROM summary_attempts WHERE historyId = :historyId")
    suspend fun delete(historyId: Int): Int

    /** Removes attempts that were running when an earlier process ended. */
    @Query("DELETE FROM summary_attempts WHERE error IS NULL AND attemptId NOT LIKE :sessionPrefix || '%'")
    suspend fun deleteInterrupted(sessionPrefix: String): Int
}
