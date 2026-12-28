package com.andreacovelli.whispertranscriber.recording

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Saves finished recordings to shared storage, where they outlive the queue and the app. */
@Singleton
class RecordingLibrary @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /**
     * Copies [source] into shared storage as [displayName] and returns a URI the app can read. A copy that an
     * interrupted call completed is returned instead of copied again, and one it left half-written is deleted.
     */
    suspend fun publish(source: File, displayName: String): Uri = withContext(ioDispatcher) {
        val resolver = context.contentResolver
        findPublishedCopy(displayName, source)?.let { return@withContext it }
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.MIME_TYPE, mimeType(source))
            put(MediaStore.Audio.Media.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("MediaStore rejected the recording")
        var published = false
        try {
            resolver.openOutputStream(uri)?.use { output ->
                source.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("MediaStore output is unavailable")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            published = true
            uri
        } finally {
            if (!published) {
                runCatching { resolver.delete(uri, null, null) }
            }
        }
    }

    // The app used to record M4A, and an interrupted recording from then may still await recovery.
    private fun mimeType(source: File): String =
        if (source.extension == RECORDING_FILE_EXTENSION) RECORDING_MIME_TYPE else "audio/mp4"

    // The name alone is not enough: clock changes can give two recordings the same local start time.
    private fun findPublishedCopy(displayName: String, source: File): Uri? {
        val query = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} = ?",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(displayName, RELATIVE_PATH))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val columns = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.IS_PENDING,
            MediaStore.Audio.Media.SIZE,
        )
        var published: Uri? = null
        // Without a media permission this lists only entries the app created itself.
        context.contentResolver.query(collection, columns, query, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                when {
                    cursor.getInt(1) == 1 -> context.contentResolver.delete(uri, null, null)
                    cursor.getLong(2) == source.length() && hasSameContent(uri, source) -> published = uri
                }
            }
        }
        return published
    }

    private fun hasSameContent(uri: Uri, source: File): Boolean = try {
        context.contentResolver.openInputStream(uri)?.use { copy ->
            source.inputStream().use { original -> copy.contentEquals(original) }
        } ?: false
    } catch (_: FileNotFoundException) {
        // The entry outlived its file, for example after a file manager deleted it.
        false
    }

    private fun InputStream.contentEquals(other: InputStream): Boolean {
        while (true) {
            val block = readNBytes(COMPARE_BLOCK_BYTES)
            if (!block.contentEquals(other.readNBytes(COMPARE_BLOCK_BYTES))) return false
            if (block.isEmpty()) return true
        }
    }

    private companion object {
        const val COMPARE_BLOCK_BYTES = 1024 * 1024

        // MediaStore stores the path with its trailing slash, which queries must match.
        val RELATIVE_PATH = "${Environment.DIRECTORY_RECORDINGS}/WhisperTranscriber/"
        val collection: Uri = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
