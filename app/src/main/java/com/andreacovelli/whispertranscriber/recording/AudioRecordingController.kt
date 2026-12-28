package com.andreacovelli.whispertranscriber.recording

import android.content.Context
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.andreacovelli.whispertranscriber.AudioRecordingService
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.di.ApplicationScope
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns the single in-app microphone recording. [AudioRecordingService] keeps the process in the
 * foreground while it runs, so recording continues with the screen off or another app open.
 *
 * Call [start], [stop], and [discard] on the main thread; the service and MediaRecorder callbacks
 * run there too.
 */
@Singleton
class AudioRecordingController @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val importer: RecordingImporter,
    @param:ApplicationScope private val applicationScope: CoroutineScope,
) {
    private class Session(val recorder: MediaRecorder, val file: File)

    private val directory = File(context.noBackupFilesDir, RECORDING_DIR)
    private val importMutex = Mutex()

    // The file being recorded or saved, which recovery must leave alone. Set before the file exists.
    @Volatile
    private var activeFile: File? = null

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    val state: StateFlow<RecordingState> = _state.asStateFlow()

    // Buffered so a recording stopped from the notification reaches the main screen once it is open again.
    private val _outcomes = Channel<RecordingOutcome>(Channel.BUFFERED)
    val outcomes: Flow<RecordingOutcome> = _outcomes.receiveAsFlow()

    private var session: Session? = null

    fun start() {
        if (_state.value != RecordingState.Idle) return
        _state.value = RecordingState.Starting
        try {
            ContextCompat.startForegroundService(context, AudioRecordingService.startIntent(context))
        } catch (_: IllegalStateException) {
            abortStart()
        } catch (_: SecurityException) {
            abortStart()
        }
    }

    /** Finishes the recording, saves and queues it, and reports the result through [outcomes]. */
    fun stop() {
        when (_state.value) {
            RecordingState.Starting -> _state.value = RecordingState.Idle
            is RecordingState.Recording -> finish(keep = true)
            RecordingState.Idle, RecordingState.Saving -> Unit
        }
    }

    /** Stops the recording and deletes it without saving. */
    fun discard() {
        when (_state.value) {
            RecordingState.Starting -> _state.value = RecordingState.Idle
            is RecordingState.Recording -> finish(keep = false)
            RecordingState.Idle, RecordingState.Saving -> Unit
        }
    }

    /** Called by [AudioRecordingService] once it runs in the foreground. */
    internal fun openMicrophone(): Boolean {
        if (_state.value != RecordingState.Starting) return false
        val file = File(directory.apply { mkdirs() }, recorderFileName(System.currentTimeMillis()))
        activeFile = file
        val recorder = MediaRecorder(context)
        try {
            configure(recorder, file)
            recorder.prepare()
            recorder.start()
        } catch (_: IOException) {
            return failToOpen(recorder, file)
        } catch (_: RuntimeException) {
            // MediaRecorder reports a busy or unavailable microphone as a bare RuntimeException.
            return failToOpen(recorder, file)
        }
        session = Session(recorder, file)
        _state.value = RecordingState.Recording(SystemClock.elapsedRealtime())
        return true
    }

    /** Called by [AudioRecordingService] when it cannot enter the foreground. */
    internal fun abortStart() {
        if (_state.value != RecordingState.Starting) return
        _state.value = RecordingState.Idle
        _outcomes.trySend(RecordingOutcome.Failed(UserMessage(R.string.recording_start_failed)))
    }

    /** Saves and queues recordings that a crash, restart, or failed import left behind. */
    internal suspend fun recoverInterruptedRecordings() {
        directory.listFiles().orEmpty().sorted().forEach { file ->
            val outcome = importMutex.withLock {
                if (file == activeFile || !file.exists()) {
                    null
                } else {
                    importer.import(file, R.string.recording_recovered)
                }
            }
            outcome?.let(_outcomes::trySend)
        }
    }

    private fun failToOpen(recorder: MediaRecorder, file: File): Boolean {
        recorder.release()
        file.delete()
        activeFile = null
        abortStart()
        return false
    }

    // Ogg stays readable up to the last page written, so a recording cut off by a crash or restart is not lost.
    private fun configure(recorder: MediaRecorder, file: File) {
        recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
        recorder.setOutputFormat(MediaRecorder.OutputFormat.OGG)
        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
        recorder.setAudioChannels(1)
        recorder.setAudioSamplingRate(RECORDING_SAMPLE_RATE_HZ)
        recorder.setAudioEncodingBitRate(RECORDING_BIT_RATE)
        recorder.setMaxFileSize(MAX_RECORDING_PACKET_BYTES)
        recorder.setMaxDuration(MAX_RECORDING_SECONDS * 1_000)
        recorder.setOutputFile(file.absolutePath)
        // Reaching a cap keeps what was recorded; transcribing it is better than losing it.
        recorder.setOnInfoListener { _, what, _ ->
            when (what) {
                MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED,
                MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED,
                -> stop()
            }
        }
        recorder.setOnErrorListener { _, _, _ -> stop() }
    }

    private fun finish(keep: Boolean) {
        val current = session ?: return
        session = null
        _state.value = RecordingState.Saving
        applicationScope.launch {
            stopRecorder(current.recorder)
            importMutex.withLock {
                try {
                    // Queued before the state turns idle: Android accepts the queue job from the background
                    // only while the recording service is still in the foreground.
                    if (keep) {
                        importer.import(current.file, R.string.recording_saved_to_recordings)?.let(_outcomes::trySend)
                    } else {
                        current.file.delete()
                    }
                } finally {
                    activeFile = null
                    _state.value = RecordingState.Idle
                }
            }
        }
    }

    // stop() throws when no audio was captured, for example right after the recording began, or when the
    // recorder already failed. The importer decides whether the file is usable.
    private fun stopRecorder(recorder: MediaRecorder) {
        try {
            recorder.stop()
        } catch (_: RuntimeException) {
            Log.w(TAG, "Recorder did not stop cleanly")
        } finally {
            recorder.release()
        }
    }

    private companion object {
        const val TAG = "AudioRecording"
        const val RECORDING_DIR = "recordings"
    }
}
