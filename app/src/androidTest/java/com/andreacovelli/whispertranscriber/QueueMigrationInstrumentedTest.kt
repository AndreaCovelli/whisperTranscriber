package com.andreacovelli.whispertranscriber

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.AppDatabase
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
}
