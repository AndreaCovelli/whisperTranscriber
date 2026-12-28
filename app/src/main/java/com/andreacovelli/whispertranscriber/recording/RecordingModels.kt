package com.andreacovelli.whispertranscriber.recording

import androidx.annotation.StringRes
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.queue.MAX_SHARED_FILE_BYTES
import com.andreacovelli.whispertranscriber.services.QueuedShareResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val RECORDING_MIME_TYPE = "audio/ogg"
internal const val RECORDING_FILE_EXTENSION = "ogg"
internal const val RECORDING_SAMPLE_RATE_HZ = 48_000
internal const val RECORDING_BIT_RATE = 48_000

/** 8.5 hours, inside Gemini's 9.5-hour limit. */
internal const val MAX_RECORDING_SECONDS = 30_600

// MediaRecorder writes every 20 ms packet as its own Ogg page, with a header of up to 29 bytes that its size
// cap does not count.
private const val OGG_HEADER_BYTES_PER_SECOND = 50 * 29L

/** Size cap for the audio packets alone, which keeps the whole file below the shared-audio limit. */
internal const val MAX_RECORDING_PACKET_BYTES =
    MAX_SHARED_FILE_BYTES - MAX_RECORDING_SECONDS * OGG_HEADER_BYTES_PER_SECOND - 5_000_000L

sealed interface RecordingState {
    data object Idle : RecordingState

    /** The foreground service is starting; the microphone is not open yet. */
    data object Starting : RecordingState

    /** [startedAtElapsedMillis] comes from [android.os.SystemClock.elapsedRealtime]. */
    data class Recording(val startedAtElapsedMillis: Long) : RecordingState

    /** The recorder is finishing the file, which is then saved to shared storage and queued. */
    data object Saving : RecordingState
}

sealed interface RecordingOutcome {
    /** The recording is in the folder [savedMessage] names and in the queue as [queued]. */
    data class Saved(@param:StringRes val savedMessage: Int, val queued: QueuedShareResult) : RecordingOutcome

    data class Failed(val message: UserMessage) : RecordingOutcome
}

private const val RECORDER_FILE_PREFIX = "recording_"

/** Name of the app-private file a recording is written to; [recordingStartMillis] reads the time back. */
internal fun recorderFileName(startedAtMillis: Long): String =
    "$RECORDER_FILE_PREFIX$startedAtMillis.$RECORDING_FILE_EXTENSION"

internal fun recordingStartMillis(recorderFileName: String): Long? =
    recorderFileName.removePrefix(RECORDER_FILE_PREFIX).substringBeforeLast('.').toLongOrNull()

private val recordingTimestampFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss", Locale.ROOT)

/** File-system-safe display name such as "Recording 2026-10-22 14-30-05.ogg". */
internal fun recordingFileName(
    label: String,
    startedAtMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    extension: String = RECORDING_FILE_EXTENSION,
): String {
    val timestamp = recordingTimestampFormat.format(Instant.ofEpochMilli(startedAtMillis).atZone(zone))
    return "$label $timestamp.$extension"
}
