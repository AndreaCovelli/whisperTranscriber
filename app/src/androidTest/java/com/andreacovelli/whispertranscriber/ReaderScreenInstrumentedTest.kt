package com.andreacovelli.whispertranscriber

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.summary.SummaryStyle
import com.andreacovelli.whispertranscriber.ui.components.SummaryStyleChoices
import com.andreacovelli.whispertranscriber.ui.reader.ReaderContent
import com.andreacovelli.whispertranscriber.ui.reader.ReaderMsg
import com.andreacovelli.whispertranscriber.ui.reader.ReaderReducer
import com.andreacovelli.whispertranscriber.ui.reader.ReaderRequest
import com.andreacovelli.whispertranscriber.ui.reader.ReaderScreen
import com.andreacovelli.whispertranscriber.ui.reader.ReaderSearch
import com.andreacovelli.whispertranscriber.ui.reader.ReaderViewState
import com.andreacovelli.whispertranscriber.ui.reader.SummaryProgress
import com.andreacovelli.whispertranscriber.ui.reader.TranscriptEditor
import com.andreacovelli.whispertranscriber.ui.reader.buildReaderUiState
import com.andreacovelli.whispertranscriber.ui.reader.splitIntoBlocks
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Runs [ReaderScreen] on the real reducer, without a view model or saved data. */
@RunWith(AndroidJUnit4::class)
class ReaderScreenInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val messages = mutableListOf<ReaderMsg>()
    private var content by mutableStateOf<ReaderContent?>(null)
    private var view by mutableStateOf(ReaderViewState())
    private var closed = 0

    @Test
    fun transcriptAndSummary_areShownInTabs() {
        setReader(content("Transcript text", summary = "Summary text"))
        composeRule.onNodeWithText("Transcript text").assertIsDisplayed()

        composeRule.onNodeWithText(context.getString(R.string.job_summary_title)).performClick()

        composeRule.onNodeWithText("Summary text").assertIsDisplayed()
        composeRule.onNodeWithText("Transcript text").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.share_summary_title)).assertIsDisplayed()
    }

    @Test
    fun searchedItem_opensAtTheMatchAndStepsThroughAllOfThem() {
        val filler = List(400) { "Sentence number $it of a long meeting." }.joinToString(" ")
        setReader(content("$filler First budget. $filler Second budget."), searchQuery = "budget")

        composeRule.onNodeWithText(position(1, 2)).assertIsDisplayed()
        composeRule.onNodeWithText("First budget", substring = true).assertIsDisplayed()

        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_find_next)).performClick()
        composeRule.onNodeWithText(position(2, 2)).assertIsDisplayed()
        composeRule.onNodeWithText("Second budget", substring = true).assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("nothing like it")
        composeRule.onNodeWithText(context.getString(R.string.reader_find_no_matches)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_find_next)).assertIsNotEnabled()

        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_find_close)).performClick()
        composeRule.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun back_closesTheFindBarBeforeTheReader() {
        setReader(content("The budget"), searchQuery = "budget")
        composeRule.onNodeWithText(position(1, 1)).assertIsDisplayed()

        Espresso.pressBack()

        composeRule.onNodeWithText(position(1, 1)).assertDoesNotExist()
        composeRule.onNodeWithText("The budget").assertIsDisplayed()
    }

    @Test
    fun summarize_needsAKeyAndOffersTheStyles() {
        setReader(content("Transcript text"))
        val summarize = context.getString(R.string.summarize)
        composeRule.onNodeWithText(summarize).assertIsNotEnabled()
        composeRule.onNodeWithText(context.getString(R.string.summary_needs_gemini_key)).assertIsDisplayed()

        composeRule.runOnIdle {
            content = content?.copy(
                canSummarize = true,
                summaryStyleChoices = SummaryStyleChoices(defaultStyle = SummaryStyle.BULLET_POINTS),
            )
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.summary_style_menu_description))
            .performClick()
        // Custom is offered only once a custom prompt has been written.
        composeRule.onNodeWithText(context.getString(R.string.summary_style_custom)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.summary_style_meeting_minutes)).performClick()
        composeRule.onNodeWithText(summarize).assertIsEnabled().performClick()

        composeRule.runOnIdle {
            assertEquals(
                listOf(ReaderMsg.Summarize(SummaryStyle.MEETING_MINUTES), ReaderMsg.Summarize()),
                messages.filterIsInstance<ReaderMsg.Summarize>(),
            )
        }
    }

    @Test
    fun pendingSummary_canBeStoppedAndAFailedOneTriedAgain() {
        setReader(content("Transcript text").copy(canSummarize = true, summaryProgress = SummaryProgress.Running))
        composeRule.onNodeWithText(context.getString(R.string.job_summary_title)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.summary_running)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.stop_summary)).performClick()

        composeRule.runOnIdle {
            content = content?.copy(summaryProgress = SummaryProgress.Failed(UserMessage.verbatim("Quota exceeded")))
        }

        composeRule.onNodeWithText(context.getString(R.string.job_summarization_error, "Quota exceeded"))
            .assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.summarize_again)).performClick()
        composeRule.runOnIdle {
            assertEquals(ReaderMsg.StopSummary, messages[messages.size - 2])
            assertEquals(ReaderMsg.Summarize(), messages.last())
        }
    }

    @Test
    fun menu_clearsTheShownTextOrDeletesTheItem() {
        setReader(content("Transcript text", summary = "Summary text"))

        chooseFromMenu(R.string.clear_transcription)
        composeRule.onNodeWithText(context.getString(R.string.job_summary_title)).performClick()
        openMenu()
        composeRule.onNodeWithText(context.getString(R.string.history_edit_transcript)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.clear_summary)).performClick()
        chooseFromMenu(R.string.delete_item_description)

        composeRule.runOnIdle {
            assertEquals(
                listOf(
                    ReaderMsg.Clear(HistoryContentField.TRANSCRIPT),
                    ReaderMsg.Clear(HistoryContentField.SUMMARY),
                    ReaderMsg.Delete,
                ),
                messages.filter { it is ReaderMsg.Clear || it is ReaderMsg.Delete },
            )
        }
    }

    @Test
    fun changedDraft_isDiscardedOnlyAfterAsking() {
        setReader(content("Transcript text"))
        val save = context.getString(R.string.history_edit_transcript_save)
        val question = context.getString(R.string.reader_discard_title)
        composeRule.runOnIdle { view = view.copy(editor = TranscriptEditor("Transcript text", hasSummary = false)) }
        composeRule.onNodeWithText(save).assertIsNotEnabled()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("Corrected text")
        composeRule.onNodeWithText(save).assertIsEnabled()
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_close_editor)).performClick()
        composeRule.onNodeWithText(question).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.reader_discard_keep_editing)).performClick()
        composeRule.onNodeWithText("Corrected text").assertIsDisplayed()

        composeRule.onNode(hasSetTextAction()).performTextReplacement("  ")
        composeRule.onNodeWithText(save).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_close_editor)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.reader_discard_confirm)).performClick()

        composeRule.onNodeWithText(question).assertDoesNotExist()
        composeRule.onNodeWithText("Transcript text").assertIsDisplayed()
    }

    @Test
    fun itemThatNoLongerExists_closesTheReader() {
        setReader(content("Transcript text"))
        composeRule.runOnIdle { assertEquals(0, closed) }

        composeRule.runOnIdle { content = null }

        composeRule.waitUntil { closed == 1 }
        composeRule.onNodeWithText("Transcript text").assertDoesNotExist()
    }

    @Test
    fun searchThatMatchedOnlyTheSummary_opensItsTab() {
        setReader(content("The transcript", summary = "The budget"), searchQuery = "budget")

        // Only the summary matched the search.
        composeRule.onNodeWithText(context.getString(R.string.job_summary_title)).assertIsSelected()
        composeRule.onNodeWithText("The budget").assertIsDisplayed()
    }

    private fun content(text: String, summary: String = "") = ReaderContent(
        item = TranscriptionHistory(id = 1, text = text, summary = summary, language = "en", displayName = "a.wav"),
        transcript = splitIntoBlocks(text),
        summary = splitIntoBlocks(summary),
    )

    private fun position(current: Int, total: Int) = context.getString(R.string.reader_find_position, current, total)

    private fun openMenu() {
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_more_actions)).performClick()
    }

    private fun chooseFromMenu(label: Int) {
        openMenu()
        composeRule.onNodeWithText(context.getString(label)).performClick()
    }

    private fun setReader(initial: ReaderContent, searchQuery: String = "") {
        content = initial
        val request = ReaderRequest(historyId = 1, searchQuery = searchQuery, openedAt = 1)
        view = ReaderReducer.reduce(ReaderViewState(), ReaderMsg.Opened(request))
        composeRule.setContent {
            val query = view.find?.query.orEmpty()
            val shown = content
            MaterialTheme {
                ReaderScreen(
                    state = buildReaderUiState(
                        shown,
                        ReaderSearch().update((shown ?: initial).item, query).matches,
                        view,
                    ),
                    openedAt = request.openedAt,
                    showBack = true,
                    dispatch = {
                        messages += it
                        view = ReaderReducer.reduce(view, it)
                    },
                    shareText = { _, _, _ -> true },
                    onClose = { closed++ },
                    snackbarHost = {},
                )
            }
        }
    }
}
