package com.andreacovelli.whispertranscriber.ui.reader

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import com.andreacovelli.whispertranscriber.R
import com.andreacovelli.whispertranscriber.StoredMessages
import com.andreacovelli.whispertranscriber.UserMessage
import com.andreacovelli.whispertranscriber.background.SummaryRequestState
import com.andreacovelli.whispertranscriber.data.HistoryContentField.SUMMARY
import com.andreacovelli.whispertranscriber.data.HistoryContentField.TRANSCRIPT
import com.andreacovelli.whispertranscriber.data.SummaryAttempt
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderStateTest {
    @Test
    fun newSummary_reusesTranscriptMatchesUntilTheQueryOrTextChanges() {
        val item = content("one two one").item
        val initial = ReaderSearch().update(item, "one")
        val summarized = initial.update(item.copy(summary = "one"), "one")
        assertSame(initial.matches.transcript, summarized.matches.transcript)
        assertEquals(1, summarized.matches.summary.size)
        val renamed = summarized.update(item.copy(summary = "one", summaryModel = "new"), "one")
        assertSame(summarized.matches, renamed.matches)
        assertEquals("new", renamed.content?.item?.summaryModel)
        assertEquals(1, summarized.update(item, "two").matches.transcript.size)
        assertTrue(summarized.update(item.copy(text = "two"), "one").matches.transcript.isEmpty())
        assertNull(summarized.update(null, "one").content)
    }

    @Test
    fun missingItem_isLoadedWithoutContent() {
        val state = buildReaderUiState(content = null, ReaderMatches(), ReaderViewState())

        assertTrue(state.loaded)
        assertNull(state.content)
    }

    @Test
    fun searchThatMatchedOnlyTheSummary_opensTheSummary() {
        val content = content("A transcript", "The budget")

        assertEquals(SUMMARY, show(content, opened("budget")).field)
        assertEquals(TRANSCRIPT, show(content, opened("")).field)
        assertEquals(TRANSCRIPT, show(content("The budget", "The budget"), opened("budget")).field)
    }

    @Test
    fun searchThatMatchedOnlyTheFileName_opensWithoutTheFindBar() {
        assertNull(show(content("A transcript"), opened("meeting")).find)

        // A search typed in the reader keeps its bar, which then reports that nothing matched.
        val typed = opened("").reduce(ReaderMsg.OpenFind, ReaderMsg.SetFindQuery("meeting"))
        val find = checkNotNull(show(content("A transcript"), typed).find)
        assertEquals(emptyList<TextMatch>(), find.matches)
        assertNull(find.currentMatch)
    }

    @Test
    fun findNextAndPrevious_wrapAround() {
        val content = content("one two one two one")
        val view = opened("one")

        assertEquals(0, show(content, view).find?.current)
        assertEquals(2, show(content, view.reduce(ReaderMsg.FindPrevious)).find?.current)
        val afterThree = view.reduce(ReaderMsg.FindNext, ReaderMsg.FindNext, ReaderMsg.FindNext)
        assertEquals(0, show(content, afterThree).find?.current)
    }

    @Test
    fun matchesOfAnEarlierQuery_areNotShown() {
        val content = content("one two")

        val state = buildReaderUiState(content, ReaderSearch().update(content.item, "one").matches, opened("two"))

        assertNull(checkNotNull(state.find).matches)
    }

    @Test
    fun changingTheQuery_startsAtTheFirstMatchButRepeatingItDoesNot() {
        val moved = opened("one").reduce(ReaderMsg.FindNext)

        assertEquals(moved, moved.reduce(ReaderMsg.SetFindQuery("one")))
        assertEquals(FindRequest("on"), moved.reduce(ReaderMsg.SetFindQuery("on")).find)
        val closed = moved.reduce(ReaderMsg.CloseFind)
        assertNull(closed.reduce(ReaderMsg.SetFindQuery("late")).find)
    }

    @Test
    fun sameOpeningSentAgain_keepsWhatTheUserChose() {
        val request = ReaderRequest(1, "one", openedAt = 1)
        val changed = ReaderViewState().reduce(
            ReaderMsg.Opened(request),
            ReaderMsg.SelectField(SUMMARY),
            ReaderMsg.CloseFind,
        )

        assertEquals(changed, changed.reduce(ReaderMsg.Opened(request)))
        val reopened = changed.reduce(ReaderMsg.Opened(request.copy(openedAt = 2)))
        assertNull(reopened.field)
        assertEquals("one", reopened.find?.query)
    }

    @Test
    fun clearedText_showsTheOtherOne() {
        val view = opened("").reduce(ReaderMsg.SelectField(SUMMARY))

        assertEquals(SUMMARY, show(content("Text", "Summary"), view).field)
        assertEquals(TRANSCRIPT, show(content("Text"), view).field)
    }

    @Test
    fun requestedSummary_isShownWhileItIsWritten() {
        val view = opened("").reduce(ReaderMsg.OpenFind, ReaderMsg.Summarize())
        val content = content("Text").copy(summaryProgress = SummaryProgress.Running)

        val state = show(content, view)

        assertEquals(SUMMARY, state.field)
        assertNull(state.find)
        assertEquals(listOf(TRANSCRIPT, SUMMARY), content.fields)
    }

    @Test
    fun closingTheEditor_asksOnlyWithUnsavedChanges() {
        val editor = TranscriptEditor("Original", hasSummary = false)
        val editing = ReaderViewState().reduce(ReaderMsg.EditorOpened(editor))
        assertNull(editing.reduce(ReaderMsg.CloseEditor).editor)

        editor.text.setTextAndPlaceCursorAtEnd("Changed")
        val asked = editing.reduce(ReaderMsg.CloseEditor)

        assertTrue(asked.confirmDiscard)
        assertNotNull(asked.editor)
        assertFalse(asked.reduce(ReaderMsg.KeepEditing).confirmDiscard)
        val discarded = asked.reduce(ReaderMsg.DiscardEdit)
        assertNull(discarded.editor)
        assertFalse(discarded.confirmDiscard)
    }

    @Test
    fun summaryProgress_combinesTheAttemptWithTheRequest() {
        val running = SummaryAttempt(1, "attempt")
        val failure = UserMessage(R.string.gemini_api_key_missing)
        val failed = running.copy(error = StoredMessages.encode(failure))

        assertEquals(SummaryProgress.Idle, summaryProgress(null, SummaryRequestState.NONE))
        assertEquals(SummaryProgress.Running, summaryProgress(running, SummaryRequestState.NONE))
        assertEquals(SummaryProgress.Running, summaryProgress(null, SummaryRequestState.RUNNING))
        assertEquals(SummaryProgress.Failed(failure), summaryProgress(failed, SummaryRequestState.NONE))
        // A new request replaces the last failure at once.
        assertEquals(
            SummaryProgress.WaitingForNetwork,
            summaryProgress(failed, SummaryRequestState.WAITING_FOR_NETWORK),
        )
    }

    private fun opened(searchQuery: String) =
        ReaderViewState().reduce(ReaderMsg.Opened(ReaderRequest(1, searchQuery, openedAt = 1)))

    private fun ReaderViewState.reduce(vararg messages: ReaderMsg) = messages.fold(this, ReaderReducer::reduce)

    private fun show(content: ReaderContent, view: ReaderViewState): ReaderUiState =
        buildReaderUiState(content, ReaderSearch().update(content.item, view.find?.query.orEmpty()).matches, view)

    private fun content(transcript: String, summary: String = "") = ReaderContent(
        item = TranscriptionHistory(id = 1, text = transcript, summary = summary, language = "en"),
        transcript = splitIntoBlocks(transcript),
        summary = splitIntoBlocks(summary),
    )
}
