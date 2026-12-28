package com.andreacovelli.whispertranscriber

import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.MAX_NONTERMINAL_JOBS
import com.andreacovelli.whispertranscriber.recording.RecordingImporter
import com.andreacovelli.whispertranscriber.recording.RecordingLibrary
import com.andreacovelli.whispertranscriber.recording.RecordingOutcome
import com.andreacovelli.whispertranscriber.recording.recorderFileName
import com.andreacovelli.whispertranscriber.recording.recordingFileName
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A recorder file, complete or cut off, reaches shared storage and the queue exactly once. */
@RunWith(AndroidJUnit4::class)
class RecordingImporterInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val startedAtMillis = System.currentTimeMillis()
    private val recording = File(context.cacheDir, recorderFileName(startedAtMillis))
    private val displayName = recordingFileName(context.getString(R.string.recording_file_label), startedAtMillis)
    private val library = RecordingLibrary(context, Dispatchers.IO)
    private lateinit var settings: IsolatedSettings
    private lateinit var fixture: RepairTestFixture
    private lateinit var importer: RecordingImporter

    @Before
    fun setUp() {
        settings = IsolatedSettings(context)
        fixture = RepairTestFixture(context, settings = settings.manager)
        importer = RecordingImporter(context, library, fixture.repository, fixture.queue, Dispatchers.IO)
        writeEncodedAudio(
            file = recording,
            pcm16 = generateSteppedSine(SAMPLE_RATE, 1, doubleArrayOf(0.2, 0.4, 0.6, 0.8)),
            mimeType = MediaFormat.MIMETYPE_AUDIO_OPUS,
            muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
            sampleRate = SAMPLE_RATE,
            channelCount = 1,
        )
    }

    @After
    fun tearDown() = runBlocking {
        jobs().forEach { job ->
            job.stagedFilePath?.let { File(it).delete() }
            if (job.displayName == displayName) context.contentResolver.delete(job.uri.toUri(), null, null)
        }
        recording.delete()
        fixture.close()
        settings.close()
    }

    @Test
    fun recordingCutOffMidway_isSavedAndQueuedWithItsStartTime() = runBlocking {
        val cutOff = recording.readBytes().let { it.copyOf(it.size * 2 / 3) }
        recording.writeBytes(cutOff)

        val outcome = importer.import(recording, R.string.recording_recovered) as RecordingOutcome.Saved

        val job = jobs().single()
        assertEquals(outcome.queued.firstCreatedJobId, job.id)
        assertEquals(displayName, job.displayName)
        assertEquals(JOB_STATUS_QUEUED, job.status)
        assertEquals(cutOff.size.toLong(), File(checkNotNull(job.stagedFilePath)).length())
        assertFalse(recording.exists())
    }

    @Test
    fun playableM4aFromAnEarlierVersion_isSavedAndQueued() = runBlocking {
        val m4a = File(context.cacheDir, "recording_$startedAtMillis.m4a")
        writeEncodedAudio(
            file = m4a,
            pcm16 = generateSteppedSine(SAMPLE_RATE, 1, doubleArrayOf(0.2, 0.4)),
            mimeType = MediaFormat.MIMETYPE_AUDIO_AAC,
            muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            sampleRate = SAMPLE_RATE,
            channelCount = 1,
        )

        val outcome = importer.import(m4a, R.string.recording_recovered)

        val job = jobs().single()
        context.contentResolver.delete(job.uri.toUri(), null, null)
        assertTrue(outcome is RecordingOutcome.Saved)
        assertEquals(displayName.replace(".ogg", ".m4a"), job.displayName)
        assertFalse(m4a.exists())
    }

    @Test
    fun importRepeatedAfterACrashBeforeTheFileWasDeleted_doesNotQueueItTwice() = runBlocking {
        val bytes = recording.readBytes()
        importer.import(recording, R.string.recording_recovered)
        recording.writeBytes(bytes)

        assertNull(importer.import(recording, R.string.recording_recovered))

        assertEquals(1, jobs().size)
        assertFalse(recording.exists())
    }

    @Test
    fun recordingThatCannotBeQueued_isKeptAndQueuedByTheNextImport() = runBlocking {
        fixture.repository.addJobsWithinCapacity(
            List(MAX_NONTERMINAL_JOBS) { TranscriptionJob(uri = "content://test/$it", displayName = "$it.wav") },
        )

        assertTrue(importer.import(recording, R.string.recording_recovered) is RecordingOutcome.Failed)
        assertTrue(recording.exists())

        fixture.repository.deleteJob(jobs().first().id)
        assertTrue(importer.import(recording, R.string.recording_recovered) is RecordingOutcome.Saved)
        assertEquals(1, jobs().count { it.displayName == displayName })
        assertFalse(recording.exists())
    }

    @Test
    fun recordingThatCannotBeOpened_isKept() = runBlocking {
        assertTrue(recording.setReadable(false))

        val outcome = importer.import(recording, R.string.recording_recovered)

        assertEquals(RecordingOutcome.Failed(UserMessage(R.string.recording_save_failed)), outcome)
        assertTrue(recording.exists())
    }

    @Test
    fun recordingThatCannotBeRead_isKept() = runBlocking {
        // A directory opens like a file, but every read from it fails.
        assertTrue(recording.delete() && recording.mkdir())

        val outcome = importer.import(recording, R.string.recording_recovered)

        assertEquals(RecordingOutcome.Failed(UserMessage(R.string.recording_save_failed)), outcome)
        assertTrue(recording.exists())
    }

    @Test
    fun recordingWithoutAudio_isReportedAndDeleted() = runBlocking {
        recording.writeBytes(ByteArray(0))

        val outcome = importer.import(recording, R.string.recording_recovered)

        assertEquals(RecordingOutcome.Failed(UserMessage(R.string.recording_finish_failed)), outcome)
        assertFalse(recording.exists())
        assertTrue(jobs().isEmpty())
    }

    private suspend fun jobs(): List<TranscriptionJob> = fixture.db.transcriptionJobDao().getAllJobs().first().map {
        it.job
    }

    private companion object {
        const val SAMPLE_RATE = 48_000
    }
}
