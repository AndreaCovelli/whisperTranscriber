package com.andreacovelli.whispertranscriber

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.media.AudioChunk
import com.andreacovelli.whispertranscriber.queue.RetryResult
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import com.andreacovelli.whispertranscriber.transcription.TranscriptionData
import com.andreacovelli.whispertranscriber.transcription.TranscriptionHints
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Transcribed parts of a long recording outlive a failed attempt, but never the settings they were made with. */
@RunWith(AndroidJUnit4::class)
class TranscribedPartsInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val firstPart = AudioChunk(0, 1_000)
    private val secondPart = AudioChunk(1_000, 2_000)
    private val firstData = TranscriptionData("First", "it", "model", speakerLabels = true)
    private val secondData = TranscriptionData("Second", "en", "model")
    private lateinit var fixture: RepairTestFixture
    private lateinit var audio: File

    @Before
    fun setUp() {
        fixture = RepairTestFixture(context)
        audio = File.createTempFile("parts-test", ".wav", context.cacheDir).apply { writeText("audio") }
    }

    @After
    fun tearDown() {
        fixture.close()
        audio.delete()
    }

    @Test
    fun savedParts_surviveAFailedAttemptAndARetryWithTheSameSettings() = runBlocking {
        val jobId = jobWithSavedParts()
        assertTrue(fixture.repository.updateError(jobId, OWNER, UserMessage(R.string.retry), JOB_STATUS_ERROR))

        assertEquals(RetryResult.ACCEPTED, retry(jobId))

        assertEquals(mapOf(firstPart to firstData, secondPart to secondData), savedParts(jobId))
    }

    @Test
    fun retryWithChangedTranscriptionSettings_discardsSavedParts() = runBlocking {
        val changes = listOf<suspend (Int) -> RetryResult>(
            { retry(it, provider = TranscriptionProvider.GEMINI_FLASH) },
            { retry(it, model = "another-model") },
            { retry(it, diarization = true) },
            { retry(it, hints = TranscriptionHints("it", listOf("Kotlin"))) },
            { retry(it, hints = TranscriptionHints("en", listOf("Room"))) },
            { retry(it, hints = TranscriptionHints("en", listOf("Kotlin"), cleanTranscript = true)) },
        )
        changes.forEachIndexed { index, retryWithChange ->
            val jobId = jobWithSavedParts()
            fixture.repository.updateError(jobId, OWNER, UserMessage(R.string.retry), JOB_STATUS_ERROR)

            assertEquals(RetryResult.ACCEPTED, retryWithChange(jobId))

            assertTrue("change $index", savedParts(jobId).isEmpty())
        }
    }

    @Test
    fun savedParts_areDeletedWithTheirPurpose() = runBlocking {
        val completed = jobWithSavedParts()
        assertTrue(
            fixture.repository.persistCompletedTranscription(completed, OWNER, "audio.wav", firstData),
        )
        assertTrue(savedParts(completed).isEmpty())
        fixture.repository.markRunningAsCompleted(completed, OWNER)

        val cleared = jobWithSavedParts()
        fixture.repository.clearJobContent(cleared, HistoryContentField.TRANSCRIPT)
        assertTrue(savedParts(cleared).isEmpty())

        val deleted = jobWithSavedParts()
        fixture.repository.deleteJob(deleted)
        assertTrue(savedParts(deleted).isEmpty())
    }

    @Test
    fun partFromASupersededAttempt_isRejected() = runBlocking {
        val jobId = jobWithSavedParts()
        fixture.repository.resetRunningToQueued(jobId, OWNER)

        assertFalse(fixture.repository.saveTranscribedPart(jobId, OWNER, AudioChunk(2_000, 3_000), secondData))

        assertEquals(setOf(firstPart, secondPart), savedParts(jobId).keys)
    }

    private suspend fun jobWithSavedParts(): Int {
        val jobId = fixture.repository.addJob(
            TranscriptionJob(
                uri = "content://test/audio.wav",
                displayName = "audio.wav",
                stagedFilePath = audio.path,
                providerName = TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE.name,
                requestedModel = "model",
                languageHint = "en",
                vocabulary = "Kotlin",
                status = JOB_STATUS_QUEUED,
            ),
        ).toInt()
        assertNotNull(fixture.repository.claimJobForExecution(jobId, OWNER, UserMessage(R.string.retry)))
        assertTrue(fixture.repository.saveTranscribedPart(jobId, OWNER, firstPart, firstData))
        assertTrue(fixture.repository.saveTranscribedPart(jobId, OWNER, secondPart, secondData))
        return jobId
    }

    private suspend fun savedParts(jobId: Int) = fixture.repository.getTranscribedParts(jobId)

    private suspend fun retry(
        jobId: Int,
        provider: TranscriptionProvider = TranscriptionProvider.MICROSOFT_MAI_TRANSCRIBE,
        model: String = "model",
        diarization: Boolean = false,
        hints: TranscriptionHints = TranscriptionHints("en", listOf("Kotlin")),
    ): RetryResult = fixture.repository.retryJob(
        jobId = jobId,
        providerName = provider.name,
        requestedModel = model,
        summarizeAfterTranscription = false,
        notifyResult = false,
        queuedSummarizerProviderName = "",
        queuedSummarizerCustomModelName = "",
        speakerDiarizationEnabled = diarization,
        hints = hints,
    )

    private companion object {
        const val OWNER = "owner"
    }
}
