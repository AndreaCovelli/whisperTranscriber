package com.andreacovelli.whispertranscriber

import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.media.AudioChunk
import com.andreacovelli.whispertranscriber.media.CONVERTED_AUDIO_SAMPLE_RATE
import com.andreacovelli.whispertranscriber.media.PCM16_BYTES_PER_SAMPLE
import com.andreacovelli.whispertranscriber.media.Pcm16WavWriter
import com.andreacovelli.whispertranscriber.transcription.AudioPreparationListener
import com.andreacovelli.whispertranscriber.transcription.PreparedAudioInput
import com.andreacovelli.whispertranscriber.transcription.TranscriptionAudioPreparer
import com.andreacovelli.whispertranscriber.transcription.deleteTemporaryFile
import com.andreacovelli.whispertranscriber.transcription.inspectAudioFile
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AudioChunkPreparationInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preparer = TranscriptionAudioPreparer(context, Dispatchers.IO)
    private val second = CONVERTED_AUDIO_SAMPLE_RATE.toLong()

    @Test
    fun preparePart_writesPlayableWavForMicrosoftSpeech() = runBlocking {
        val source = File.createTempFile("chunk_source_", ".wav", context.cacheDir)
        var part: PreparedAudioInput? = null
        try {
            writeSilentWav(source, sampleCount = 3 * second)
            val chunked = PreparedAudioInput.Chunked(
                file = source,
                chunks = listOf(AudioChunk(0, second), AudioChunk(second, 3 * second)),
                tempFileToClean = source,
            )

            part = preparer.preparePart(jobId = 7, input = chunked, index = 1, usingMicrosoftSpeech = true)

            val microsoftPart = part as PreparedAudioInput.MicrosoftSpeech
            assertEquals("audio/wav", microsoftPart.mimeType)
            assertEquals(2_000_000L, microsoftPart.inspection.durationUs)
            assertEquals(44L + 2 * second * PCM16_BYTES_PER_SAMPLE, microsoftPart.file.length())
            assertTrue(inspectAudioFile(microsoftPart.file).durationUs in 1_900_000L..2_100_000L)
            assertEquals(microsoftPart.file, microsoftPart.tempFileToClean)
        } finally {
            part?.tempFileToClean?.let(::deleteTemporaryFile)
            source.delete()
        }
        assertFalse(part.tempFileToClean?.exists() ?: false)
    }

    @Test
    fun preparePart_returnsGeminiInputForGemini() = runBlocking {
        val source = File.createTempFile("chunk_source_", ".wav", context.cacheDir)
        var part: PreparedAudioInput? = null
        try {
            writeSilentWav(source, sampleCount = 2 * second)
            val chunked = PreparedAudioInput.Chunked(
                file = source,
                chunks = listOf(AudioChunk(0, second), AudioChunk(second, 2 * second)),
                tempFileToClean = source,
            )

            part = preparer.preparePart(jobId = 7, input = chunked, index = 0, usingMicrosoftSpeech = false)

            assertTrue(part is PreparedAudioInput.Gemini)
            assertEquals(44L + second * PCM16_BYTES_PER_SAMPLE, (part as PreparedAudioInput.Gemini).file.length())
        } finally {
            part?.tempFileToClean?.let(::deleteTemporaryFile)
            source.delete()
        }
    }

    @Test
    fun prepare_usesDetectedContainerWhenDeclaredTypeIsWrong() = runBlocking {
        val source = File.createTempFile("mislabeled_source_", ".mp3", context.cacheDir)
        var prepared: PreparedAudioInput? = null
        try {
            writeSilentWav(source, sampleCount = second)

            // Uploaded as-is, WAV bytes declared as MP3 are rejected by Microsoft; WAV input is re-encoded.
            prepared = preparer.prepare(
                jobId = 7,
                uri = Uri.fromFile(source),
                inputMimeType = "audio/mpeg",
                usingMicrosoftSpeech = true,
                listener = NoOpPreparationListener,
            )

            val microsoftInput = prepared as PreparedAudioInput.MicrosoftSpeech
            assertEquals("audio/wav", microsoftInput.mimeType)
            assertTrue(microsoftInput.file != source)
            assertEquals(microsoftInput.file, microsoftInput.tempFileToClean)
        } finally {
            prepared?.tempFileToClean?.let(::deleteTemporaryFile)
            source.delete()
        }
    }

    @Test
    fun prepare_correctsTheTimestampsOfAndroidOggOpusForMicrosoft() = runBlocking {
        val source = File.createTempFile("opus_source_", ".ogg", context.cacheDir)
        var prepared: PreparedAudioInput.MicrosoftSpeech? = null
        try {
            writeEncodedAudio(
                file = source,
                pcm16 = generateSteppedSine(48_000, 1, doubleArrayOf(0.4, 0.8)),
                mimeType = MediaFormat.MIMETYPE_AUDIO_OPUS,
                muxerFormat = MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG,
                sampleRate = 48_000,
                channelCount = 1,
                packetDurationUs = 20_000,
            )
            assertFalse(hasValidFirstAudioPage(source))

            prepared = preparer.prepare(
                jobId = 7,
                uri = Uri.fromFile(source),
                inputMimeType = "audio/opus",
                usingMicrosoftSpeech = true,
                listener = NoOpPreparationListener,
            ) as PreparedAudioInput.MicrosoftSpeech

            assertEquals("audio/ogg", prepared.mimeType)
            assertTrue(hasValidFirstAudioPage(prepared.file))
            assertEquals(source.length(), prepared.file.length())
            assertTrue(prepared.inspection.durationUs in 1_900_000L..2_100_000L)
            assertEquals(prepared.file, prepared.tempFileToClean)
            assertTrue(source.exists())
        } finally {
            prepared?.tempFileToClean?.let(::deleteTemporaryFile)
            source.delete()
        }
    }

    /** Whether the first audio page ends no earlier than the 20 ms packets completed on it, as RFC 7845 requires. */
    private fun hasValidFirstAudioPage(file: File): Boolean {
        val ogg = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        // The first two pages hold the Opus headers.
        repeat(2) { ogg.position(ogg.position() + pageSize(ogg)) }
        val page = ogg.position()
        val completedPackets = segmentSizes(ogg).count { it < 255 }
        return ogg.getLong(page + 6) >= completedPackets * 960L
    }

    private fun pageSize(ogg: ByteBuffer): Int = segmentSizes(ogg).let { sizes -> 27 + sizes.size + sizes.sum() }

    private fun segmentSizes(ogg: ByteBuffer): List<Int> {
        val count = ogg.get(ogg.position() + 26).toInt() and 0xFF
        return List(count) { index -> ogg.get(ogg.position() + 27 + index).toInt() and 0xFF }
    }

    private object NoOpPreparationListener : AudioPreparationListener {
        override suspend fun onStatus(status: UserMessage, progress: Float?) = Unit

        override suspend fun onNotification(text: UserMessage) = Unit
    }
}

internal fun writeSilentWav(file: File, sampleCount: Long) {
    Pcm16WavWriter(file).use { writer ->
        val bytes = (sampleCount * PCM16_BYTES_PER_SAMPLE).toInt()
        writer.writePcm16Buffer(ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN), bytes)
        writer.finish()
    }
}
