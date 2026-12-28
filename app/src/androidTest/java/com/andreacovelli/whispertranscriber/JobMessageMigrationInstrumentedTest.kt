package com.andreacovelli.whispertranscriber

import androidx.core.database.getStringOrNull
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JobMessageMigrationInstrumentedTest {
    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory(),
    )

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "job-message-migration-test.db"

    @After
    fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationToVersion16_movesProgressTextOutOfTheStatusAndKeepsStoredTextReadable() {
        migrationHelper.createDatabase(databaseName, 15).apply {
            insertVersion15Job("running.wav", status = "Uploading audio…", timestamp = 100)
            insertVersion15Job(
                "failed.wav",
                status = JOB_STATUS_ERROR,
                error = "Provider rejected the audio.",
                summaryError = "Summary failed.",
                timestamp = 200,
            )
            insertVersion15Job("queued.wav", status = JOB_STATUS_QUEUED, timestamp = 300)
            close()
        }

        migrationHelper.runMigrationsAndValidate(databaseName, 16, true, *AppDatabase.MIGRATIONS).use { db ->
            val jobs = db.query(
                "SELECT displayName, status, statusMessage, error, summaryError FROM active_jobs",
            ).use { row ->
                buildMap {
                    while (row.moveToNext()) {
                        put(row.getString(0), List(4) { index -> row.getStringOrNull(index + 1) })
                    }
                }
            }

            val (runningStatus, runningMessage) = jobs.getValue("running.wav")
            assertEquals(JOB_STATUS_RUNNING, runningStatus)
            assertEquals(UserMessage.verbatim("Uploading audio…"), StoredMessages.decode(runningMessage))

            val failed = jobs.getValue("failed.wav")
            assertEquals(listOf(JOB_STATUS_ERROR, null), failed.take(2))
            assertEquals(
                listOf("Provider rejected the audio.", "Summary failed.").map(UserMessage::verbatim),
                failed.drop(2).map(StoredMessages::decode),
            )

            assertEquals(listOf(JOB_STATUS_QUEUED, null, null, null), jobs.getValue("queued.wav"))
        }
    }

    private fun SupportSQLiteDatabase.insertVersion15Job(
        displayName: String,
        status: String,
        error: String? = null,
        summaryError: String? = null,
        timestamp: Long,
    ) {
        execSQL(
            """
            INSERT INTO active_jobs(
                uri, displayName, providerName, executionBackend, summarizeAfterTranscription, notifyResult,
                queuedSummarizerProviderName, queuedSummarizerCustomModelName, status, progress, transcript,
                language, model, summary, summaryProviderName, summaryModel, summaryStatus, isRunning,
                isSummarizing, autoSummaryAttempted, executionOwnerId, summaryAttemptId, retryCount,
                speakerDiarizationEnabled, error, summaryError, timestamp, finishedAt
            ) VALUES (?, ?, 'GEMINI_FLASH', 'WORK_MANAGER', 0, 0, '', '', ?, 0, '', '', '', '', '', '', '',
                ?, 0, 0, '', '', 0, 0, ?, ?, ?, 0)
            """.trimIndent(),
            arrayOf<Any?>(
                "content://test/$displayName",
                displayName,
                status,
                if (status == JOB_STATUS_QUEUED || status == JOB_STATUS_ERROR) 0 else 1,
                error,
                summaryError,
                timestamp,
            ),
        )
    }
}
