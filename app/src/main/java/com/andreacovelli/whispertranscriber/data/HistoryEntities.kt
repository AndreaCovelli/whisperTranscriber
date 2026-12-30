package com.andreacovelli.whispertranscriber.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_QUEUED

// Lets the newest-first history pages and export walk the index instead of sorting the table.
@Entity(tableName = "transcription_history", indices = [Index(value = ["timestamp", "id"])])
data class TranscriptionHistory(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val text: String,
    val language: String,
    val model: String = "",
    val summary: String = "",
    val summaryProviderName: String = "",
    val summaryModel: String = "",
    val displayName: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    // Recording details captured at transcription time; empty or 0 when unknown, as for older rows.
    val providerName: String = "",
    val durationMs: Long = 0,
    val sourceSizeBytes: Long = 0,
    val speakerLabels: Boolean = false,
)

@Fts4(tokenizer = "unicode61", contentEntity = TranscriptionHistory::class)
@Entity(tableName = "transcription_history_fts")
data class TranscriptionHistoryFts(
    @PrimaryKey
    @androidx.room.ColumnInfo(name = "rowid")
    val rowId: Int,
    val text: String,
    val summary: String,
    val displayName: String,
)

@Entity(tableName = "active_jobs")
data class TranscriptionJob(
    @PrimaryKey(autoGenerate = true)
    val id: Int = 0,
    val uri: String,
    val displayName: String,
    val sourceMimeType: String? = null,
    val stagedFilePath: String? = null,
    val providerName: String = "MICROSOFT_MAI_TRANSCRIBE",
    val requestedModel: String? = null,
    val summarizeAfterTranscription: Boolean = false,
    val notifyResult: Boolean = false,
    val queuedSummarizerProviderName: String = "",
    val queuedSummarizerCustomModelName: String = "",
    // SummaryStyle name and custom prompt for the automatic summary; "" means the automatic style.
    val queuedSummaryStyle: String = "",
    val queuedSummaryCustomPrompt: String = "",
    val status: String = JOB_STATUS_QUEUED,
    // Encoded progress text while running (see StoredMessages); error is encoded too.
    val statusMessage: String? = null,
    val progress: Float = 0f,
    val error: String? = null,
    val isRunning: Boolean = false,
    // Set once the automatic summary succeeded or failed, so an interrupted one runs again.
    val autoSummaryAttempted: Boolean = false,
    val executionOwnerId: String = "",
    val retryCount: Int = 0,
    val batchId: String? = null,
    val speakerDiarizationEnabled: Boolean = false,
    // Normalized hints captured when the job was queued or retried; see TranscriptionHints.
    val languageHint: String = "",
    val vocabulary: String = "",
    val cleanTranscriptEnabled: Boolean = false,
    // The saved transcript, set once transcription finished.
    val historyId: Int? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0,
)

/**
 * The running or failed attempt to summarize a transcript: running while [error] is null, failed otherwise.
 * A successful or cancelled attempt leaves no row.
 */
@Entity(
    tableName = "summary_attempts",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptionHistory::class,
            parentColumns = ["id"],
            childColumns = ["historyId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class SummaryAttempt(
    @PrimaryKey
    val historyId: Int,
    val attemptId: String,
    // Encoded like TranscriptionJob.error.
    val error: String? = null,
) {
    val isRunning: Boolean get() = error == null
}

/** Only the fields displayed on a queue card. The reader loads the full entry separately. */
data class JobHistoryPreview(
    val id: Int,
    val text: String,
    val language: String,
    val model: String,
    val summary: String,
)

data class JobWithResult(
    @Embedded val job: TranscriptionJob,
    @Embedded(prefix = "result_") val history: JobHistoryPreview?,
    @Embedded(prefix = "attempt_") val summaryAttempt: SummaryAttempt?,
)

/** One transcribed part of a long recording, kept until the whole transcript is saved so a retry can reuse it. */
@Entity(
    tableName = "transcribed_parts",
    primaryKeys = ["jobId", "startSample", "endSample"],
    foreignKeys = [
        ForeignKey(
            entity = TranscriptionJob::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TranscribedPart(
    val jobId: Int,
    // Position in the converted 16 kHz recording.
    val startSample: Long,
    val endSample: Long,
    val text: String,
    val language: String,
    val model: String,
    val speakerLabels: Boolean,
)
