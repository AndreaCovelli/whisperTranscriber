package com.andreacovelli.whispertranscriber.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_CLEARED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RETRY_SCHEDULED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import com.andreacovelli.whispertranscriber.transcription.SUMMARY_STATUS_CANCELLED
import com.andreacovelli.whispertranscriber.transcription.SUMMARY_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.SUMMARY_STATUS_GENERATED
import com.andreacovelli.whispertranscriber.transcription.SUMMARY_STATUS_SUMMARIZING

private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN model TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN summary TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN displayName TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `active_jobs` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `uri` TEXT NOT NULL,
                `displayName` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `progress` REAL NOT NULL,
                `transcript` TEXT NOT NULL,
                `language` TEXT NOT NULL,
                `model` TEXT NOT NULL,
                `summary` TEXT NOT NULL,
                `error` TEXT,
                `isRunning` INTEGER NOT NULL,
                `isSummarizing` INTEGER NOT NULL,
                `historyId` INTEGER,
                `timestamp` INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }
}

private val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summaryError TEXT")
    }
}

private val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN sourceMimeType TEXT")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN stagedFilePath TEXT")
        db.execSQL(
            "ALTER TABLE active_jobs ADD COLUMN providerName TEXT NOT NULL DEFAULT 'MICROSOFT_MAI_TRANSCRIBE'",
        )
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN requestedModel TEXT")
    }
}

private val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS `transcription_history_fts`
            USING fts4(
                `text`,
                `summary`,
                `displayName`,
                content=`transcription_history`,
                tokenize=unicode61
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT INTO `transcription_history_fts`(`transcription_history_fts`)
            VALUES('rebuild')
            """.trimIndent(),
        )
    }
}

private val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN summaryModel TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summaryModel TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN batchId TEXT")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN speakerDiarizationEnabled INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summaryStatus TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN autoSummaryAttempted INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN summaryProviderName TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summaryProviderName TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN executionBackend TEXT NOT NULL DEFAULT 'WORK_MANAGER'")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summarizeAfterTranscription INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN notifyResult INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN queuedSummarizerProviderName TEXT NOT NULL DEFAULT ''")
        db.execSQL(
            "ALTER TABLE active_jobs ADD COLUMN queuedSummarizerCustomModelName TEXT NOT NULL DEFAULT ''",
        )
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            UPDATE active_jobs
            SET status = CASE status
                WHEN 'Queued' THEN '$JOB_STATUS_QUEUED'
                WHEN 'Retry scheduled' THEN '$JOB_STATUS_RETRY_SCHEDULED'
                WHEN 'Completed' THEN '$JOB_STATUS_COMPLETED'
                WHEN 'Cleared' THEN '$JOB_STATUS_CLEARED'
                WHEN 'Error' THEN '$JOB_STATUS_ERROR'
                WHEN 'Cancelled' THEN '$JOB_STATUS_CANCELLED'
                ELSE status
            END
            """.trimIndent(),
        )
        db.execSQL(
            """
            UPDATE active_jobs
            SET summaryStatus = CASE summaryStatus
                WHEN 'Summarizing...' THEN '$SUMMARY_STATUS_SUMMARIZING'
                WHEN 'Summary generated' THEN '$SUMMARY_STATUS_GENERATED'
                WHEN 'Error' THEN '$SUMMARY_STATUS_ERROR'
                WHEN 'Cancelled' THEN '$SUMMARY_STATUS_CANCELLED'
                ELSE summaryStatus
            END
            """.trimIndent(),
        )
    }
}

private val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN executionOwnerId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN summaryAttemptId TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN finishedAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """
            UPDATE active_jobs
            SET status = CASE
                    WHEN isRunning = 1 AND historyId IS NULL THEN '$JOB_STATUS_QUEUED'
                    WHEN status = '$JOB_STATUS_RETRY_SCHEDULED' THEN '$JOB_STATUS_QUEUED'
                    WHEN isRunning = 1 AND historyId IS NOT NULL THEN '$JOB_STATUS_COMPLETED'
                    ELSE status
                END,
                summaryStatus = CASE
                    WHEN isSummarizing = 1 THEN '$SUMMARY_STATUS_CANCELLED'
                    ELSE summaryStatus
                END,
                autoSummaryAttempted = CASE
                    WHEN isSummarizing = 1 THEN 0
                    ELSE autoSummaryAttempted
                END,
                isRunning = 0,
                isSummarizing = 0,
                executionOwnerId = '',
                summaryAttemptId = '',
                finishedAt = CASE
                    WHEN status IN (
                        '$JOB_STATUS_COMPLETED',
                        '$JOB_STATUS_ERROR',
                        '$JOB_STATUS_CANCELLED',
                        '$JOB_STATUS_CLEARED'
                    ) OR (isRunning = 1 AND historyId IS NOT NULL)
                    THEN timestamp
                    ELSE 0
                END
            """.trimIndent(),
        )
    }
}

// Stored text becomes encoded messages: progress text moves out of status into statusMessage, and
// legacy error text is wrapped as literal text so it is still shown as written.
private val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN statusMessage TEXT")
        val version15Statuses = setOf(
            JOB_STATUS_QUEUED,
            JOB_STATUS_RETRY_SCHEDULED,
            JOB_STATUS_COMPLETED,
            JOB_STATUS_CLEARED,
            JOB_STATUS_ERROR,
            JOB_STATUS_CANCELLED,
        )
        // Read everything first so the table is not changed while its cursor is open.
        val updates = db.query("SELECT id, status, error, summaryError FROM active_jobs").use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val values = ContentValues()
                    val status = cursor.getString(1)
                    if (status !in version15Statuses) {
                        values.put("status", JOB_STATUS_RUNNING)
                        values.put("statusMessage", StoredMessages.encodeLiteral(status))
                    }
                    if (!cursor.isNull(2)) values.put("error", StoredMessages.encodeLiteral(cursor.getString(2)))
                    if (!cursor.isNull(3)) {
                        values.put("summaryError", StoredMessages.encodeLiteral(cursor.getString(3)))
                    }
                    if (values.size() > 0) add(cursor.getInt(0) to values)
                }
            }
        }
        updates.forEach { (id, values) ->
            db.update("active_jobs", SQLiteDatabase.CONFLICT_NONE, values, "id = ?", arrayOf<Any>(id))
        }
    }
}

private val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_transcription_history_timestamp_id` " +
                "ON `transcription_history` (`timestamp`, `id`)",
        )
    }
}

private val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN languageHint TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN vocabulary TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN providerName TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN durationMs INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN sourceSizeBytes INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE transcription_history ADD COLUMN speakerLabels INTEGER NOT NULL DEFAULT 0")
    }
}

private val MIGRATION_19_20 = object : Migration(19, 20) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN queuedSummaryStyle TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN queuedSummaryCustomPrompt TEXT NOT NULL DEFAULT ''")
    }
}

private val MIGRATION_20_21 = object : Migration(20, 21) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // One scheduler job now runs every file, so rows no longer record which backend runs them.
        db.execSQL("ALTER TABLE active_jobs DROP COLUMN executionBackend")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transcribed_parts (
                jobId INTEGER NOT NULL,
                startSample INTEGER NOT NULL,
                endSample INTEGER NOT NULL,
                text TEXT NOT NULL,
                language TEXT NOT NULL,
                model TEXT NOT NULL,
                speakerLabels INTEGER NOT NULL,
                PRIMARY KEY(jobId, startSample, endSample),
                FOREIGN KEY(jobId) REFERENCES active_jobs(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
    }
}

private val MIGRATION_21_22 = object : Migration(21, 22) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE active_jobs ADD COLUMN cleanTranscriptEnabled INTEGER NOT NULL DEFAULT 0")
    }
}

// A job no longer copies its result: the transcript and summary belong to history, and summary attempts have
// their own table keyed by the history row.
private val MIGRATION_22_23 = object : Migration(22, 23) {
    override fun migrate(db: SupportSQLiteDatabase) {
        val addedResults = moveJobOnlyResultsToHistory(db)
        val addedSummaries = moveJobOnlySummariesToHistory(db)
        // Room removes the triggers that keep the search index current while it migrates.
        if (addedResults + addedSummaries > 0) {
            db.execSQL("INSERT INTO transcription_history_fts(transcription_history_fts) VALUES('rebuild')")
        }
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS summary_attempts (
                historyId INTEGER NOT NULL,
                attemptId TEXT NOT NULL,
                error TEXT,
                PRIMARY KEY(historyId),
                FOREIGN KEY(historyId) REFERENCES transcription_history(id) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            INSERT OR REPLACE INTO summary_attempts(historyId, attemptId, error)
            SELECT historyId, '', summaryError
            FROM active_jobs
            WHERE summaryStatus = '$SUMMARY_STATUS_ERROR'
              AND summaryError IS NOT NULL
              AND historyId IN (SELECT id FROM transcription_history)
            """.trimIndent(),
        )
        // The attempt flag now means the attempt concluded, so an interrupted summary must run again.
        db.execSQL("UPDATE active_jobs SET autoSummaryAttempted = 0 WHERE isSummarizing = 1")
        listOf(
            "transcript",
            "language",
            "model",
            "summary",
            "summaryProviderName",
            "summaryModel",
            "summaryStatus",
            "summaryError",
            "isSummarizing",
            "summaryAttemptId",
        ).forEach { column -> db.execSQL("ALTER TABLE active_jobs DROP COLUMN $column") }
    }

    /** Early versions could keep a transcript and summary only on the job row. */
    private fun moveJobOnlyResultsToHistory(db: SupportSQLiteDatabase): Int {
        val results = db.query(
            """
            SELECT id, transcript, language, model, summary, summaryProviderName, summaryModel, displayName,
                timestamp, providerName
            FROM active_jobs
            WHERE (transcript != '' OR summary != '')
              AND (historyId IS NULL OR historyId NOT IN (SELECT id FROM transcription_history))
            """.trimIndent(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val values = ContentValues().apply {
                        put("text", cursor.getString(1))
                        put("language", cursor.getString(2))
                        put("model", cursor.getString(3))
                        put("summary", cursor.getString(4))
                        put("summaryProviderName", cursor.getString(5))
                        put("summaryModel", cursor.getString(6))
                        put("displayName", cursor.getString(7))
                        put("timestamp", cursor.getLong(8))
                        put("providerName", cursor.getString(9))
                        put("durationMs", 0)
                        put("sourceSizeBytes", 0)
                        put("speakerLabels", 0)
                    }
                    add(cursor.getInt(0) to values)
                }
            }
        }
        results.forEach { (jobId, values) ->
            val historyId = db.insert("transcription_history", SQLiteDatabase.CONFLICT_ABORT, values)
            db.execSQL("UPDATE active_jobs SET historyId = ? WHERE id = ?", arrayOf<Any>(historyId, jobId))
        }
        return results.size
    }

    /** Early versions saved a summary to the job first, so an interruption could keep it out of history. */
    private fun moveJobOnlySummariesToHistory(db: SupportSQLiteDatabase): Int = db.compileStatement(
        """
        UPDATE transcription_history
        SET (summary, summaryProviderName, summaryModel) = (
            SELECT summary, summaryProviderName, summaryModel
            FROM active_jobs
            WHERE historyId = transcription_history.id AND summary != ''
            LIMIT 1
        )
        WHERE summary = ''
          AND id IN (SELECT historyId FROM active_jobs WHERE summary != '')
        """.trimIndent(),
    ).use { it.executeUpdateDelete() }
}

internal val DATABASE_MIGRATIONS = arrayOf(
    MIGRATION_1_2,
    MIGRATION_2_3,
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_9_10,
    MIGRATION_10_11,
    MIGRATION_11_12,
    MIGRATION_12_13,
    MIGRATION_13_14,
    MIGRATION_14_15,
    MIGRATION_15_16,
    MIGRATION_16_17,
    MIGRATION_17_18,
    MIGRATION_18_19,
    MIGRATION_19_20,
    MIGRATION_20_21,
    MIGRATION_21_22,
    MIGRATION_22_23,
)
