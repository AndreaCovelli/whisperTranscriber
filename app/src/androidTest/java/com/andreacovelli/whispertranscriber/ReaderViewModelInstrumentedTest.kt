package com.andreacovelli.whispertranscriber

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.background.SummaryRequestState
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.settings.SummarizationSettings
import com.andreacovelli.whispertranscriber.settings.TranscriptionProvider
import com.andreacovelli.whispertranscriber.summary.SummaryStyle
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.ui.TextTransfer
import com.andreacovelli.whispertranscriber.ui.reader.ReaderMsg
import com.andreacovelli.whispertranscriber.ui.reader.ReaderUiState
import com.andreacovelli.whispertranscriber.ui.reader.ReaderViewModel
import com.andreacovelli.whispertranscriber.ui.reader.SummaryProgress
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Drives [ReaderViewModel] against real Room and queue code; only WorkManager summary scheduling is faked. */
@RunWith(AndroidJUnit4::class)
class ReaderViewModelInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var settings: IsolatedSettings
    private lateinit var fixture: RepairTestFixture
    private lateinit var viewModel: ReaderViewModel
    private var historyId = 0

    @Before
    fun setUp() = runBlocking {
        settings = IsolatedSettings(context)
        fixture = RepairTestFixture(context, settings = settings.manager)
        fixture.coordinator.awaitRecovery()
        historyId = fixture.history.insert(
            TranscriptionHistory(
                text = "Teh quarterly revue",
                language = "en",
                summary = "Saved summary",
                displayName = "meeting.wav",
            ),
        )
        viewModel = ReaderViewModel(
            historyId,
            settings.manager,
            fixture.history,
            fixture.summaries,
            fixture.summaryScheduler,
            fixture.queue,
            fixture.undoableHistory,
            TextTransfer(context, Dispatchers.IO),
            Dispatchers.IO,
        )
        // The state is only kept up to date while the reader is shown.
        viewModel.uiState.launchIn(viewModel.viewModelScope)
        awaitState { it.content != null }
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        // Join, not just cancel: an in-flight Room query would otherwise outlive the closed database.
        withContext(Dispatchers.Main) { viewModel.viewModelScope.coroutineContext.job.cancelAndJoin() }
        fixture.close()
        settings.close()
    }

    @Test
    fun summarize_requestsItWithTheSavedSettingsAndTheChosenStyle() = runBlocking {
        settings.manager.saveSummarizerProvider(TranscriptionProvider.GEMINI_CUSTOM)
        settings.manager.saveSummarizerCustomGeminiModelName("gemini-test-model")
        settings.manager.saveSummaryStyle(SummaryStyle.BULLET_POINTS)
        settings.manager.saveSummaryCustomPrompt("Only decisions")
        val saved = SummarizationSettings(
            TranscriptionProvider.GEMINI_CUSTOM,
            "gemini-test-model",
            SummaryStyle.BULLET_POINTS,
            "Only decisions",
        )

        dispatch(ReaderMsg.Summarize())
        withTimeout(TIMEOUT_MILLIS) { fixture.summaryScheduler.requests.first { it.size == 1 } }
        dispatch(ReaderMsg.Summarize(SummaryStyle.ACTION_ITEMS))
        val requests = withTimeout(TIMEOUT_MILLIS) { fixture.summaryScheduler.requests.first { it.size == 2 } }

        assertEquals(listOf(historyId to saved, historyId to saved.copy(style = SummaryStyle.ACTION_ITEMS)), requests)
        assertEquals(HistoryContentField.SUMMARY, awaitState { it.field == HistoryContentField.SUMMARY }.field)
    }

    @Test
    fun summaryProgress_followsTheRequestAndTheStoredAttempt() = runBlocking<Unit> {
        settings.manager.saveGeminiApiKey("test-gemini-key")
        awaitState { it.content?.canSummarize == true }

        fixture.summaryScheduler.state.value = SummaryRequestState.WAITING_FOR_NETWORK
        awaitProgress(SummaryProgress.WaitingForNetwork)
        val claim = checkNotNull(fixture.summaries.claimManual(historyId, "attempt"))
        awaitProgress(SummaryProgress.Running)
        val error = UserMessage(R.string.provider_response_truncated)
        fixture.summaries.fail(claim, error)
        fixture.summaryScheduler.state.value = SummaryRequestState.NONE

        awaitProgress(SummaryProgress.Failed(error))
    }

    @Test
    fun stopSummary_cancelsTheRequestAndTheFileThatStillOwnsTheSummary() = runBlocking {
        dispatch(ReaderMsg.StopSummary)
        assertEquals(historyId, withTimeout(TIMEOUT_MILLIS) { fixture.summaryScheduler.cancelled.first { it != null } })

        val jobId = fixture.db.transcriptionJobDao().insert(
            TranscriptionJob(
                uri = "content://test/audio.wav",
                displayName = "meeting.wav",
                historyId = historyId,
                status = JOB_STATUS_COMPLETED,
                isRunning = true,
                executionOwnerId = "owner",
            ),
        ).toInt()
        checkNotNull(fixture.summaries.claimAutomatic(jobId, "owner", "attempt"))
        awaitProgress(SummaryProgress.Running)

        dispatch(ReaderMsg.StopSummary)

        awaitProgress(SummaryProgress.Idle)
        assertFalse(checkNotNull(fixture.repository.getJob(jobId)).isRunning)
    }

    @Test
    fun saveEdit_storesTheTrimmedDraftAndReindexesSearch() = runBlocking {
        dispatch(ReaderMsg.EditTranscript)
        val editor = checkNotNull(awaitState { it.editor != null }.editor)
        assertEquals("Teh quarterly revue", editor.text.text.toString())
        assertTrue(editor.hasSummary)
        withContext(Dispatchers.Main) { editor.text.setTextAndPlaceCursorAtEnd("  The quarterly review\n") }

        dispatch(ReaderMsg.SaveEdit)

        val state = awaitState { it.message == R.string.history_transcript_updated }
        assertNull(state.editor)
        awaitState { it.content?.item?.text == "The quarterly review" }
        assertEquals("Saved summary", fixture.history.getById(historyId)?.summary)
        assertTrue(isFoundBy("review"))
        assertFalse(isFoundBy("revue"))
    }

    @Test
    fun discardedEdit_keepsTheTranscript() = runBlocking {
        dispatch(ReaderMsg.EditTranscript)
        val editor = checkNotNull(awaitState { it.editor != null }.editor)
        withContext(Dispatchers.Main) { editor.text.setTextAndPlaceCursorAtEnd("Something else") }

        dispatch(ReaderMsg.CloseEditor)
        assertNotNull(awaitState { it.confirmDiscard }.editor)
        dispatch(ReaderMsg.DiscardEdit)

        awaitState { it.editor == null && !it.confirmDiscard }
        assertEquals("Teh quarterly revue", fixture.history.getById(historyId)?.text)
    }

    @Test
    fun saveToFile_writesTheChosenTextAndReportsUnavailableDestinations() = runBlocking<Unit> {
        val destination = File.createTempFile("reader-save-test-", ".txt", context.cacheDir)
        try {
            dispatch(ReaderMsg.SaveToFile(HistoryContentField.SUMMARY, destination.toUri()))
            awaitState { it.message == R.string.text_save_success }
            assertEquals("Saved summary", destination.readText())
        } finally {
            destination.delete()
        }
        dispatch(ReaderMsg.MessageShown)
        awaitState { it.message == null }

        val unavailable = "content://${context.packageName}.missing-provider/save.txt".toUri()
        dispatch(ReaderMsg.SaveToFile(HistoryContentField.TRANSCRIPT, unavailable))

        awaitState { it.message == R.string.text_save_failed }
    }

    @Test
    fun clearAndDelete_canBeUndone() = runBlocking<Unit> {
        dispatch(ReaderMsg.Clear(HistoryContentField.SUMMARY))
        awaitState { it.content?.fields == listOf(HistoryContentField.TRANSCRIPT) }
        undo()
        awaitState { it.content?.item?.summary == "Saved summary" }

        dispatch(ReaderMsg.Delete)
        awaitState { it.loaded && it.content == null }
        undo()
        awaitState { it.content?.item?.text == "Teh quarterly revue" }
    }

    private suspend fun undo() = fixture.undoableHistory.run {
        undo(checkNotNull(withTimeout(TIMEOUT_MILLIS) { offer.first { it != null } }))
    }

    private suspend fun dispatch(msg: ReaderMsg) = withContext(Dispatchers.Main) { viewModel.dispatch(msg) }

    private suspend fun awaitState(predicate: (ReaderUiState) -> Boolean): ReaderUiState =
        withTimeout(TIMEOUT_MILLIS) { viewModel.uiState.first(predicate) }

    private suspend fun awaitProgress(progress: SummaryProgress) {
        awaitState { it.content?.summaryProgress == progress }
    }

    private fun isFoundBy(word: String): Boolean = fixture.db.query(
        "SELECT rowid FROM transcription_history_fts WHERE transcription_history_fts MATCH ?",
        arrayOf(word),
    ).use { it.count > 0 }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
