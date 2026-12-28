package com.andreacovelli.whispertranscriber

import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.media.EncodedAudioSources
import com.andreacovelli.whispertranscriber.transcription.inspectAudioFile
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real containers must not fall back to the slower platform extractor unnoticed. */
@RunWith(AndroidJUnit4::class)
class EncodedAudioSourcesInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val input = File.createTempFile("in_process_source_", ".audio", context.cacheDir)

    @After
    fun tearDown() {
        input.delete()
    }

    @Test
    fun openInProcess_readsM4a() =
        assertReadInProcess(MediaFormat.MIMETYPE_AUDIO_AAC, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

    @Test
    fun openInProcess_readsOggOpus() =
        assertReadInProcess(MediaFormat.MIMETYPE_AUDIO_OPUS, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)

    @Test
    fun oggCutOffAfterAPageHeader_stillReportsItsDuration() {
        writeAudio(MediaFormat.MIMETYPE_AUDIO_OPUS, MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG)
        val bytes = input.readBytes()
        val lastPage = bytes.toString(Charsets.ISO_8859_1).lastIndexOf("OggS")
        input.writeBytes(bytes.copyOf(lastPage + OGG_PAGE_HEADER_BYTES))

        assertTrue(inspectAudioFile(input).durationUs in 1_500_000L..2_100_000L)
    }

    private fun assertReadInProcess(mimeType: String, muxerFormat: Int) {
        writeAudio(mimeType, muxerFormat)

        val source = checkNotNull(EncodedAudioSources.openInProcess(context, input.toUri())).source

        try {
            assertEquals(mimeType, source.format.getString(MediaFormat.KEY_MIME))
            assertTrue(source.sampleSize > 0)
        } finally {
            source.release()
        }
    }

    private fun writeAudio(mimeType: String, muxerFormat: Int) = writeEncodedAudio(
        file = input,
        pcm16 = generateSteppedSine(SAMPLE_RATE, 1, doubleArrayOf(0.4, 0.8)),
        mimeType = mimeType,
        muxerFormat = muxerFormat,
        sampleRate = SAMPLE_RATE,
        channelCount = 1,
    )

    private companion object {
        const val OGG_PAGE_HEADER_BYTES = 28
        const val SAMPLE_RATE = 48_000
    }
}
