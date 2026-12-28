package com.andreacovelli.whispertranscriber.recording

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.di.IoDispatcher
import com.andreacovelli.whispertranscriber.media.EncodedAudioSources
import com.andreacovelli.whispertranscriber.services.TranscriptionQueueService
import com.andreacovelli.whispertranscriber.transcription.TranscriptionRepository
import com.andreacovelli.whispertranscriber.userMessageOr
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Moves a recorder file into shared storage and the transcription queue. */
@Singleton
class RecordingImporter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val library: RecordingLibrary,
    private val repository: TranscriptionRepository,
    private val queueService: TranscriptionQueueService,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /**
     * Imports [file] and deletes it once it is queued. After a failure the file stays, so calling this again
     * continues where the last attempt stopped. Returns null when an earlier attempt had already queued it.
     */
    suspend fun import(file: File, @StringRes savedMessage: Int): RecordingOutcome? = withContext(ioDispatcher) {
        val hasAudio = attempt { EncodedAudioSources.hasReadableAudio(context, file.toUri()) }.getOrElse {
            return@withContext RecordingOutcome.Failed(UserMessage(R.string.recording_save_failed))
        }
        if (!hasAudio) {
            file.delete()
            return@withContext RecordingOutcome.Failed(UserMessage(R.string.recording_finish_failed))
        }
        val uri = attempt { library.publish(file, displayName(file)) }.getOrElse {
            return@withContext RecordingOutcome.Failed(UserMessage(R.string.recording_save_failed))
        }
        attempt { enqueue(uri, savedMessage) }.fold(
            onSuccess = { outcome ->
                file.delete()
                outcome
            },
            onFailure = { error ->
                val reason = error.userMessageOr(R.string.background_share_queue_failed_body)
                RecordingOutcome.Failed(UserMessage(R.string.recording_queue_failed, listOf(reason)))
            },
        )
    }

    private suspend fun enqueue(uri: Uri, savedMessage: Int): RecordingOutcome? {
        if (repository.hasJobForUri(uri.toString())) return null
        val queued = queueService.enqueueWithCurrentSettings(listOf(uri))
        return RecordingOutcome.Saved(savedMessage, queued)
    }

    private fun displayName(file: File): String {
        val startedAtMillis = recordingStartMillis(file.name) ?: file.lastModified()
        return recordingFileName(
            context.getString(R.string.recording_file_label),
            startedAtMillis,
            extension = file.extension,
        )
    }

    // MediaStore, Room, and file access fail with unrelated exception types, and each must keep the recording.
    @Suppress("TooGenericExceptionCaught")
    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Recording import failed with ${e::class.java.name}")
        Result.failure(e)
    }

    private companion object {
        const val TAG = "RecordingImporter"
    }
}
