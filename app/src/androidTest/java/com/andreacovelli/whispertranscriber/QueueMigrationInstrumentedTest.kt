package com.andreacovelli.whispertranscriber

import androidx.core.database.getStringOrNull
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QueueMigrationInstrumentedTest {
    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    private val databaseName = "queue-migration-test.db"

    @After
    fun tearDown() {
        InstrumentationRegistry.getInstrumentation().targetContext.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToVersion21_dropsTheSchedulerColumnAndKeepsQueuedJobs() {
        migrationHelper.createDatabase(databaseName, 20).use { db ->
            db.execSQL(
                """
                INSERT INTO active_jobs(id, uri, displayName, sourceMimeType, stagedFilePath, providerName,
                    executionBackend, summarizeAfterTranscription, notifyResult, queuedSummarizerProviderName,
                    queuedSummarizerCustomModelName, queuedSummaryStyle, queuedSummaryCustomPrompt, status, progress,
                    transcript, language, model, summary, summaryProviderName, summaryModel, summaryStatus, isRunning,
                    isSummarizing, autoSummaryAttempted, executionOwnerId, summaryAttemptId, retryCount,
                    speakerDiarizationEnabled, languageHint, vocabulary, timestamp, finishedAt)
                VALUES (6, 'content://queued', 'queued.wav', 'audio/wav', '/staged.wav', 'GEMINI_PRO',
                    'USER_INITIATED_JOB', 1, 1, 'GEMINI_FLASH', '', 'BULLET_POINTS', '', '$JOB_STATUS_QUEUED', 0,
                    '', '', '', '', '', '', '', 0, 0, 0, '', '', 2, 1, 'it', 'Kotlin', 100, 0)
                """.trimIndent(),
            )
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 21, true, *AppDatabase.MIGRATIONS).use { db ->
            db.query(
                "SELECT displayName, stagedFilePath, providerName, status, retryCount, vocabulary " +
                    "FROM active_jobs WHERE id = 6",
            ).use { row ->
                assertTrue(row.moveToNext())
                assertEquals(
                    listOf("queued.wav", "/staged.wav", "GEMINI_PRO", JOB_STATUS_QUEUED, "2", "Kotlin"),
                    List(row.columnCount, row::getString),
                )
            }
        }
    }

    @Test
    fun migrationToVersion22_keepsQueuedJobsVerbatim() {
        migrationHelper.createDatabase(databaseName, 21).use { db ->
            db.execSQL(
                """
                INSERT INTO active_jobs(id, uri, displayName, sourceMimeType, stagedFilePath, providerName,
                    summarizeAfterTranscription, notifyResult, queuedSummarizerProviderName,
                    queuedSummarizerCustomModelName, queuedSummaryStyle, queuedSummaryCustomPrompt, status, progress,
                    transcript, language, model, summary, summaryProviderName, summaryModel, summaryStatus, isRunning,
                    isSummarizing, autoSummaryAttempted, executionOwnerId, summaryAttemptId, retryCount,
                    speakerDiarizationEnabled, languageHint, vocabulary, timestamp, finishedAt)
                VALUES (7, 'content://queued', 'queued.ogg', 'audio/ogg', '/staged.ogg', 'MICROSOFT_MAI_TRANSCRIBE',
                    0, 0, '', '', '', '', '$JOB_STATUS_QUEUED', 0,
                    '', '', '', '', '', '', '', 0, 0, 0, '', '', 0, 1, 'it', 'Kotlin', 100, 0)
                """.trimIndent(),
            )
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 22, true, *AppDatabase.MIGRATIONS).use { db ->
            db.query(
                "SELECT displayName, status, speakerDiarizationEnabled, vocabulary, cleanTranscriptEnabled " +
                    "FROM active_jobs WHERE id = 7",
            ).use { row ->
                assertTrue(row.moveToNext())
                assertEquals(
                    listOf("queued.ogg", JOB_STATUS_QUEUED, "1", "Kotlin", "0"),
                    List(row.columnCount, row::getString),
                )
            }
        }
    }

    @Test
    fun migrationToVersion23_keepsEveryResultInHistoryAndMovesFailedSummariesToAttempts() {
        migrationHelper.createDatabase(databaseName, 22).use { db ->
            db.execSQL(
                """
                INSERT INTO transcription_history(id, text, language, model, summary, summaryProviderName, summaryModel,
                    displayName, timestamp, providerName, durationMs, sourceSizeBytes, speakerLabels)
                VALUES (1, 'saved transcript', 'en', 'model', '', '', '', 'saved.wav', 100, '', 0, 0, 0),
                    (2, 'interrupted transcript', 'en', 'model', '', '', '', 'interrupted.wav', 200, '', 0, 0, 0),
                    (5, 'summarized transcript', 'en', 'model', 'kept', '', '', 'kept.wav', 500, '', 0, 0, 0),
                    (6, 'unsaved transcript', 'en', 'model', '', '', '', 'unsaved.wav', 600, '', 0, 0, 0)
                """.trimIndent(),
            )
            db.insertVersion22Job(id = 1, historyId = 1, summaryStatus = "ERROR", summaryError = "Quota exceeded")
            db.insertVersion22Job(id = 2, historyId = 2, summaryStatus = "SUMMARIZING", isSummarizing = true)
            db.insertVersion22Job(id = 3, transcript = "orphan transcript", summary = "orphan summary")
            db.insertVersion22Job(id = 4)
            db.insertVersion22Job(id = 5, historyId = 5, summary = "older")
            db.insertVersion22Job(id = 6, historyId = 6, summary = "rescued")
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 23, true, *AppDatabase.MIGRATIONS).use { db ->
            assertEquals(
                listOf(listOf("1", "1", "1"), listOf("2", "2", "0"), listOf("3", "7", "1"), listOf("4", null, "1")),
                db.rows("SELECT id, historyId, autoSummaryAttempted FROM active_jobs WHERE id < 5 ORDER BY id"),
            )
            assertEquals(
                listOf(listOf("5", "kept"), listOf("6", "rescued")),
                db.rows("SELECT id, summary FROM transcription_history WHERE id IN (5, 6) ORDER BY id"),
            )
            assertEquals(
                listOf(listOf("orphan transcript", "it", "job-model", "orphan summary", "3.wav", "GEMINI_PRO", "300")),
                db.rows(
                    "SELECT text, language, model, summary, displayName, providerName, timestamp " +
                        "FROM transcription_history WHERE id = 7",
                ),
            )
            assertEquals(
                listOf(listOf("6"), listOf("7")),
                db.rows(
                    "SELECT rowid FROM transcription_history_fts " +
                        "WHERE transcription_history_fts MATCH 'orphan OR rescued' ORDER BY rowid",
                ),
            )
            assertEquals(
                listOf(listOf("1", "Quota exceeded")),
                db.rows("SELECT historyId, error FROM summary_attempts"),
            )
        }
    }

    private fun SupportSQLiteDatabase.insertVersion22Job(
        id: Int,
        historyId: Int? = null,
        transcript: String = "",
        summary: String = "",
        summaryStatus: String = "",
        summaryError: String? = null,
        isSummarizing: Boolean = false,
    ) = execSQL(
        """
        INSERT INTO active_jobs(id, uri, displayName, providerName, summarizeAfterTranscription, notifyResult,
            queuedSummarizerProviderName, queuedSummarizerCustomModelName, queuedSummaryStyle,
            queuedSummaryCustomPrompt, status, progress, transcript, language, model, summary, summaryProviderName,
            summaryModel, summaryStatus, summaryError, isRunning, isSummarizing, autoSummaryAttempted,
            executionOwnerId, summaryAttemptId, retryCount, speakerDiarizationEnabled, languageHint, vocabulary,
            cleanTranscriptEnabled, historyId, timestamp, finishedAt)
        VALUES (?, 'content://job', ?, 'GEMINI_PRO', 0, 0, '', '', '', '', '$JOB_STATUS_COMPLETED', 1, ?, 'it',
            'job-model', ?, '', '', ?, ?, 0, ?, 1, '', '', 0, 0, '', '', 0, ?, ?, 0)
        """.trimIndent(),
        arrayOf<Any?>(
            id,
            "$id.wav",
            transcript,
            summary,
            summaryStatus,
            summaryError,
            if (isSummarizing) 1 else 0,
            historyId,
            id * 100,
        ),
    )

    private fun SupportSQLiteDatabase.rows(sql: String): List<List<String?>> = query(sql).use { row ->
        buildList { while (row.moveToNext()) add(List(row.columnCount, row::getStringOrNull)) }
    }
}
