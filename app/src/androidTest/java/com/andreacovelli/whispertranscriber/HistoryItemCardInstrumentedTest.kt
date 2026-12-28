package com.andreacovelli.whispertranscriber

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.HistoryContentField
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.history.toPreview
import com.andreacovelli.whispertranscriber.ui.components.HistoryItemCard
import com.andreacovelli.whispertranscriber.ui.components.SavedTextActions
import com.andreacovelli.whispertranscriber.ui.screens.HistoryLoadError
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoryItemCardInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()

    @Test
    fun card_opensTheItemAndCopiesSharesOrDeletesIt() {
        setCard(
            TranscriptionHistory(
                id = 7,
                text = "Transcript text",
                language = "en",
                summary = "Summary text",
                displayName = "meeting.wav",
                durationMs = 125_000L,
            ),
        )
        composeRule.onNodeWithText("2:05", substring = true).assertIsDisplayed()

        composeRule.onNode(hasText("meeting.wav") and hasClickAction()).performClick()
        click(context.getString(R.string.copy_type, context.getString(R.string.job_transcription_title)))
        click(context.getString(R.string.copy_type, context.getString(R.string.job_summary_title)))
        click(context.getString(R.string.share_transcription_title))
        click(context.getString(R.string.share_summary_title))
        click(context.getString(R.string.delete_item_description))

        composeRule.runOnIdle {
            assertEquals(
                listOf(
                    "open",
                    "copy 7 TRANSCRIPT",
                    "copy 7 SUMMARY",
                    "share 7 TRANSCRIPT",
                    "share 7 SUMMARY",
                    "delete",
                ),
                calls,
            )
        }
    }

    @Test
    fun summaryOnlyItem_hasNoTranscriptActions() {
        setCard(TranscriptionHistory(id = 2, text = "", language = "en", summary = "Summary only", displayName = "a"))

        composeRule.onNodeWithText("Summary only", substring = true).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.share_summary_title)).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.share_transcription_title))
            .assertDoesNotExist()
    }

    @Test
    fun itemOpenInTheReader_isMarkedAsSelected() {
        val item = TranscriptionHistory(id = 3, text = "Text", language = "en", displayName = "open.wav")
        setCard(item, selected = true)

        val isSelected = SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        composeRule.onNode(hasText("open.wav") and isSelected).assertExists()
    }

    @Test
    fun historyLoadFailure_exposesARetryAction() {
        composeRule.setContent { MaterialTheme { HistoryLoadError { calls += "retry" } } }

        composeRule.onNodeWithText(context.getString(R.string.history_load_failed)).assertExists()
        composeRule.onNodeWithText(context.getString(R.string.retry)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("retry"), calls) }
    }

    private fun click(contentDescription: String) {
        composeRule.onNodeWithContentDescription(contentDescription).performClick()
    }

    private fun setCard(item: TranscriptionHistory, selected: Boolean = false) {
        fun record(name: String) = { historyId: Int, field: HistoryContentField ->
            calls += "$name $historyId $field"
        }
        composeRule.setContent {
            MaterialTheme {
                HistoryItemCard(
                    item = item.toPreview(matcher = null),
                    selected = selected,
                    textActions = SavedTextActions(copy = record("copy"), share = record("share")),
                    onOpen = { calls += "open" },
                    onDelete = { calls += "delete" },
                )
            }
        }
    }
}
