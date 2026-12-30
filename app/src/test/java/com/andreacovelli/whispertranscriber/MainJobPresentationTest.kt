package com.andreacovelli.whispertranscriber

import com.andreacovelli.whispertranscriber.data.JobHistoryPreview
import com.andreacovelli.whispertranscriber.data.JobWithResult
import com.andreacovelli.whispertranscriber.data.SummaryAttempt
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.ui.main.MainMsg
import com.andreacovelli.whispertranscriber.ui.main.MainReducer
import com.andreacovelli.whispertranscriber.ui.main.MainUiState
import com.andreacovelli.whispertranscriber.ui.main.TranscriptionJobState
import com.andreacovelli.whispertranscriber.ui.main.buildJobPresentationState
import com.andreacovelli.whispertranscriber.ui.main.toUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainJobPresentationTest {
    @Test
    fun finishedFile_showsPreviewsOfItsSavedTranscript() {
        val state = result(historyId = 4, summaryError = UserMessage.verbatim("Quota exceeded")).toUiState()

        assertEquals(4, state.historyId)
        assertEquals("Transcript text", state.transcriptPreview)
        assertNull(state.summaryPreview)
        assertEquals("en", state.language)
        assertEquals(UserMessage.verbatim("Quota exceeded"), state.summaryError)
        assertFalse(state.isSummarizing)
    }

    @Test
    fun fileOfADeletedTranscript_isHidden() {
        val jobs = listOf(result(historyId = 4), JobWithResult(job(id = 9), null, null))

        assertEquals(listOf(9), buildJobPresentationState(jobs, deletedHistoryIds = setOf(4)).jobs.map { it.id })
        assertEquals(2, buildJobPresentationState(jobs, deletedHistoryIds = emptySet()).jobs.size)
    }

    @Test
    fun removingAudioNotTranscribedYet_asksFirst() {
        val asked = MainReducer.reduce(stateWith(untranscribed), MainMsg.RemoveJob(untranscribed.id))

        assertEquals(untranscribed.id, asked.removalToConfirm)
        assertNull(MainReducer.reduce(asked, MainMsg.CancelRemoval).removalToConfirm)
        assertNull(MainReducer.reduce(asked, MainMsg.ConfirmRemoval(untranscribed.id, false)).removalToConfirm)
    }

    @Test
    fun removingWithoutLosingAudio_doesNotAsk() {
        val transcribed = untranscribed.copy(historyId = 4)
        val withoutAudio = untranscribed.copy(holdsAudio = false)
        val turnedOff = MainReducer.reduce(stateWith(untranscribed), MainMsg.ConfirmFileRemovalChanged(false))

        listOf(stateWith(transcribed), stateWith(withoutAudio), turnedOff).forEach { state ->
            assertNull(MainReducer.reduce(state, MainMsg.RemoveJob(untranscribed.id)).removalToConfirm)
        }
    }

    @Test
    fun openQuestion_isDroppedOnceTheFileWasTranscribed() {
        val asked = MainReducer.reduce(stateWith(untranscribed), MainMsg.RemoveJob(untranscribed.id))

        val still = MainReducer.reduce(asked, MainMsg.JobPresentationChanged(listOf(untranscribed), null))
        val done = MainReducer.reduce(
            asked,
            MainMsg.JobPresentationChanged(listOf(untranscribed.copy(historyId = 4)), null),
        )

        assertTrue(still.removalToConfirm != null)
        assertNull(done.removalToConfirm)
    }

    private val untranscribed = TranscriptionJobState(id = 1, status = JOB_STATUS_ERROR, holdsAudio = true)

    private fun stateWith(job: TranscriptionJobState) = MainUiState(jobs = listOf(job))

    private fun result(historyId: Int, summaryError: UserMessage? = null) = JobWithResult(
        job = job(id = 1).copy(status = JOB_STATUS_COMPLETED, historyId = historyId),
        history = JobHistoryPreview(
            id = historyId,
            text = "Transcript text",
            language = "en",
            model = "",
            summary = "",
        ),
        summaryAttempt = summaryError?.let { SummaryAttempt(historyId, "attempt", StoredMessages.encode(it)) },
    )

    private fun job(id: Int) = TranscriptionJob(id = id, uri = "content://test/$id.wav", displayName = "$id.wav")
}
