package com.andreacovelli.whispertranscriber

import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.queue.QueuedAudioStore
import com.andreacovelli.whispertranscriber.recording.RecordingLibrary
import com.andreacovelli.whispertranscriber.recording.recordingFileName
import com.andreacovelli.whispertranscriber.transcription.TranscriptionMimeSupport
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** Saved recordings land in shared storage and enter the queue through the normal share intake. */
@RunWith(AndroidJUnit4::class)
class RecordingLibraryInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val library = RecordingLibrary(context, Dispatchers.IO)
    private val source = File(context.cacheDir, "recording-library-test.ogg")
    private var published: Uri? = null

    @After
    fun tearDown() {
        source.delete()
        published?.let { context.contentResolver.delete(it, null, null) }
    }

    @Test
    fun publish_savesReadableAudioThatTheShareIntakeAccepts() = runBlocking {
        val bytes = ByteArray(4_096) { index -> index.toByte() }
        "OggS".toByteArray().copyInto(bytes)
        source.writeBytes(bytes)
        val displayName = recordingFileName("Recording", System.currentTimeMillis())

        val uri = library.publish(source, displayName).also { published = it }

        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE),
            null,
            null,
            null,
        ).use { cursor ->
            checkNotNull(cursor).moveToFirst()
            assertEquals(displayName, cursor.getString(0))
            assertEquals("audio/ogg", TranscriptionMimeSupport.resolveUploadMimeType(cursor.getString(1), bytes))
        }
        assertArrayEquals(bytes, checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() })

        QueuedAudioStore(context, Dispatchers.IO).withPreparedAudio(listOf(uri)) { intake ->
            val prepared = intake.preparedAudio.single()
            assertEquals(displayName, prepared.displayName)
            assertArrayEquals(bytes, prepared.stagedFile.readBytes())
        }
    }

    @Test
    fun publishAgain_returnsTheFinishedCopyInsteadOfDuplicatingIt() = runBlocking {
        source.writeBytes(ByteArray(4_096) { index -> index.toByte() })
        val displayName = recordingFileName("Recording", System.currentTimeMillis())

        val first = library.publish(source, displayName).also { published = it }

        assertEquals(first, library.publish(source, displayName))
    }

    @Test
    fun publish_keepsAnotherRecordingWithTheSameNameAndSize() = runBlocking {
        val displayName = recordingFileName("Recording", System.currentTimeMillis())
        source.writeBytes(ByteArray(4_096) { 1 })
        val first = library.publish(source, displayName)
        val secondBytes = ByteArray(4_096) { 2 }
        source.writeBytes(secondBytes)

        val second = library.publish(source, displayName).also { published = it }

        assertNotEquals(first, second)
        assertArrayEquals(
            secondBytes,
            checkNotNull(context.contentResolver.openInputStream(second)).use { it.readBytes() },
        )
        assertEquals(1, context.contentResolver.delete(first, null, null))
    }

    @Test
    fun publish_replacesACopyThatWasInterruptedHalfway() = runBlocking {
        source.writeBytes(ByteArray(4_096) { index -> index.toByte() })
        val displayName = recordingFileName("Recording", System.currentTimeMillis())
        val interrupted = checkNotNull(
            context.contentResolver.insert(
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/ogg")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_RECORDINGS}/WhisperTranscriber")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                },
            ),
        )

        val uri = library.publish(source, displayName).also { published = it }

        assertNotEquals(interrupted, uri)
        assertThrows(FileNotFoundException::class.java) { context.contentResolver.openInputStream(interrupted) }
        val saved = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }
        assertArrayEquals(source.readBytes(), saved)
    }
}
