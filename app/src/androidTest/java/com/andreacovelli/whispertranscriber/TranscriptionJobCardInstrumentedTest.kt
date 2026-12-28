package com.andreacovelli.whispertranscriber

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_ERROR
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_RUNNING
import com.andreacovelli.whispertranscriber.ui.components.TranscriptionJobCard
import com.andreacovelli.whispertranscriber.ui.components.TranscriptionJobCardActions
import com.andreacovelli.whispertranscriber.ui.main.TranscriptionJobState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranscriptionJobCardInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = mutableListOf<String>()
    private val finished = TranscriptionJobState(
        id = 4,
        displayName = "meeting.wav",
        status = JOB_STATUS_COMPLETED,
        historyId = 9,
        transcriptPreview = "Transcript text",
    )

    @Test
    fun runningConversion_showsProgressAndOnlyTheStopAction() {
        val progress = UserMessage(R.string.transcription_status_converting_progress, listOf(42.0f))
        setCard(
            TranscriptionJobState(
                id = 1,
                displayName = "meeting.wav",
                status = JOB_STATUS_RUNNING,
                statusMessage = progress,
                progress = 0.42f,
                isRunning = true,
            ),
        )

        composeRule.onNodeWithText(progress.resolve(context)).assertIsDisplayed()
        composeRule.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo(0.42f, 0f..1f))).assertExists()
        composeRule.onNodeWithContentDescription(context.getString(R.string.remove_file_description))
            .assertDoesNotExist()
        composeRule.onNode(hasText("meeting.wav") and hasClickAction()).assertDoesNotExist()

        composeRule.onNodeWithText(context.getString(R.string.stop_transcription)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("stop"), calls) }
    }

    @Test
    fun failedJob_showsTheErrorAndCanBeRetriedOrRemoved() {
        setCard(
            TranscriptionJobState(
                id = 2,
                displayName = "meeting.wav",
                status = JOB_STATUS_ERROR,
                error = UserMessage.verbatim("Provider request failed"),
                canRetry = true,
            ),
        )

        composeRule.onNodeWithText("Provider request failed").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.stop_transcription)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.remove_from_list)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.retry)).assertIsEnabled().performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.remove_file_description)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("retry", "remove"), calls) }
    }

    @Test
    fun failedJobWithoutAudio_disablesRetry() {
        setCard(
            TranscriptionJobState(
                id = 3,
                status = JOB_STATUS_ERROR,
                error = UserMessage.verbatim("Audio missing"),
                canRetry = false,
            ),
        )

        composeRule.onNodeWithText(context.getString(R.string.retry)).assertIsNotEnabled()
    }

    @Test
    fun finishedJob_opensItsTranscriptAndLeavesTheListWithoutTheDeleteIcon() {
        setCard(finished.copy(summaryPreview = "Summary text"))

        composeRule.onNodeWithText("Transcript text", substring = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.remove_file_description))
            .assertDoesNotExist()
        composeRule.onNode(hasText("meeting.wav") and hasClickAction()).performClick()
        val copySummary = context.getString(R.string.copy_type, context.getString(R.string.job_summary_title))
        composeRule.onNodeWithContentDescription(copySummary).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.share_transcription_title)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.remove_from_list)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("open", "copy SUMMARY", "share TRANSCRIPT", "remove"), calls) }
    }

    @Test
    fun jobStillSummarizing_showsProgressAndStopsTheSummary() {
        setCard(finished.copy(status = JOB_STATUS_RUNNING, isRunning = true, isSummarizing = true))

        composeRule.onNodeWithText(context.getString(R.string.summary_running)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.remove_from_list)).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.stop_summary)).performClick()

        composeRule.runOnIdle { assertEquals(listOf("stop"), calls) }
    }

    @Test
    fun failedSummary_showsItsErrorNextToTheEarlierSummary() {
        setCard(
            finished.copy(summaryPreview = "Earlier summary", summaryError = UserMessage.verbatim("Quota exceeded")),
        )

        composeRule.onNodeWithText(context.getString(R.string.job_summarization_error, "Quota exceeded"))
            .assertIsDisplayed()
        composeRule.onNodeWithText("Earlier summary", substring = true).assertExists()
    }

    private fun setCard(job: TranscriptionJobState) {
        val actions = TranscriptionJobCardActions(
            open = { calls += "open" },
            copy = { calls += "copy $it" },
            share = { calls += "share $it" },
            retry = { calls += "retry" },
            stop = { calls += "stop" },
            remove = { calls += "remove" },
        )
        composeRule.setContent {
            MaterialTheme { TranscriptionJobCard(job = job, selected = false, actions = actions) }
        }
    }
}
