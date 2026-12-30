package com.andreacovelli.whispertranscriber.transcription

import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.queue.MIN_FREE_BYTES_AFTER_COPY
import java.io.File

/** The serial queue owns at most one converted WAV while waiting for an automatic retry. */
internal class RetryAudio(private val freeBytes: (File) -> Long = File::getUsableSpace) : AutoCloseable {
    private var saved: PreparedAudioInput? = null
    private var jobId = 0
    private var size = 0L

    /** Transfers ownership only for a complete conversion, never a staged original or a native copy. */
    fun keep(id: Int, input: PreparedAudioInput): Boolean {
        val file = input.tempFileToClean ?: return false
        if (file.extension != "wav" || freeBytes(file) < MIN_FREE_BYTES_AFTER_COPY) return false
        val length = file.length()
        if (length == 0L) return false
        check(saved == null)
        saved = input
        jobId = id
        size = length
        return true
    }

    /** Android may have reclaimed the cache file during the wait. */
    fun take(job: TranscriptionJob): PreparedAudioInput? {
        val input = saved ?: return null
        val file = checkNotNull(input.tempFileToClean)
        if (job.id != jobId || job.retryCount == 0 || file.length() != size ||
            freeBytes(file) < MIN_FREE_BYTES_AFTER_COPY
        ) {
            close()
            return null
        }
        saved = null
        return input
    }

    override fun close() {
        saved?.tempFileToClean?.let(::deleteTemporaryFile)
        saved = null
    }
}
