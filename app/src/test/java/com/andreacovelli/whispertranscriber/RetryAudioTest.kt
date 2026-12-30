package com.andreacovelli.whispertranscriber

import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.media.AudioChunk
import com.andreacovelli.whispertranscriber.queue.MIN_FREE_BYTES_AFTER_COPY
import com.andreacovelli.whispertranscriber.transcription.PreparedAudioInput
import com.andreacovelli.whispertranscriber.transcription.RetryAudio
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetryAudioTest {
    @get:Rule val folder = TemporaryFolder()

    private val job = TranscriptionJob(id = 1, uri = "file:///audio", displayName = "audio", retryCount = 1)

    @Test
    fun automaticRetry_takesTheWholeRecordingAndItsChunkBoundaries() {
        val input = conversion()
        RetryAudio().use { audio ->
            assertTrue(audio.keep(job.id, input))
            assertSame(input, audio.take(job))
            assertNull(audio.take(job))
        }
        assertTrue(input.file.isFile)
    }

    @Test
    fun exitWhileWaiting_deletesTheConversion() {
        val input = conversion()
        RetryAudio().use { assertTrue(it.keep(job.id, input)) }
        assertFalse(input.file.exists())
    }

    @Test
    fun manualRetryOrDifferentJob_discardsThePreviousConversion() {
        listOf(job.copy(retryCount = 0), job.copy(id = 2)).forEach { next ->
            val input = conversion()
            RetryAudio().use { audio ->
                assertTrue(audio.keep(job.id, input))
                assertNull(audio.take(next))
                assertFalse(input.file.exists())
            }
        }
    }

    @Test
    fun storagePressure_preventsRetentionAndInvalidatesSavedAudio() {
        val input = conversion()
        var available = MIN_FREE_BYTES_AFTER_COPY - 1
        RetryAudio { available }.use { audio ->
            assertFalse(audio.keep(job.id, input))
            available++
            assertTrue(audio.keep(job.id, input))
            available--
            assertNull(audio.take(job))
            assertFalse(input.file.exists())
        }
    }

    @Test
    fun cacheFileReclaimedDuringWait_requiresFreshConversion() {
        val input = conversion()
        RetryAudio().use { audio ->
            assertTrue(audio.keep(job.id, input))
            assertTrue(input.file.delete())
            assertNull(audio.take(job))
        }
    }

    private fun conversion(): PreparedAudioInput.Chunked {
        val file = folder.newFile("converted.wav").apply { writeBytes(ByteArray(100)) }
        return PreparedAudioInput.Chunked(file, listOf(AudioChunk(0, 10), AudioChunk(10, 28)), file)
    }
}
