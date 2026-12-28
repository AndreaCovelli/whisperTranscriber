package com.andreacovelli.whispertranscriber

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.data.AppDatabase
import com.andreacovelli.whispertranscriber.data.TranscriptionHistory
import com.andreacovelli.whispertranscriber.data.TranscriptionJob
import com.andreacovelli.whispertranscriber.transcription.JOB_STATUS_COMPLETED
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opens the reader in the whole app, from an item saved before it starts. */
@RunWith(AndroidJUnit4::class)
class ReaderNavigationInstrumentedTest {
    @get:Rule
    val composeRule = createEmptyComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val launcher = MainActivityLauncher(composeRule)
    private val title = "reader-${System.nanoTime()}.wav"
    private lateinit var db: AppDatabase
    private var historyId = 0
    private var jobId = 0

    @Before
    fun setUp() = runBlocking {
        db = AppDatabase.build(context)
        historyId = db.transcriptionHistoryDao().insert(
            TranscriptionHistory(text = "The café budget was approved.", language = "en", displayName = title),
        ).toInt()
        jobId = db.transcriptionJobDao().insert(
            TranscriptionJob(
                uri = "content://test/audio.wav",
                displayName = title,
                status = JOB_STATUS_COMPLETED,
                historyId = historyId,
                finishedAt = System.currentTimeMillis(),
            ),
        ).toInt()
        launcher.launch()
        Unit
    }

    @After
    fun tearDown() = runBlocking {
        launcher.close()
        db.transcriptionJobDao().deleteById(jobId)
        db.transcriptionHistoryDao().deleteById(historyId)
        db.close()
    }

    @Test
    fun finishedFile_opensInTheReaderAndBackReturnsToTheList() {
        openCard()
        composeRule.onNodeWithText("The café budget was approved.").assertIsDisplayed()

        Espresso.pressBack()

        awaitReaderClosed()
        composeRule.onNodeWithText(context.getString(R.string.remove_from_list)).assertIsDisplayed()
    }

    @Test
    fun searchResult_opensAtItsMatchAndBackKeepsTheSearch() {
        composeRule.onNodeWithContentDescription(context.getString(R.string.main_open_history)).performClick()
        awaitText(title)
        composeRule.onNode(hasSetTextAction()).performTextReplacement("cafe")
        openCard()

        awaitText(context.getString(R.string.reader_find_position, 1, 1))
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_find_close)).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.back)).performClick()

        awaitReaderClosed()
        composeRule.onNode(hasSetTextAction() and hasText("cafe")).assertIsDisplayed()
    }

    // A focused search field would open the keyboard.
    @Test
    fun returningToHistory_doesNotFocusTheSearch() {
        composeRule.onNodeWithContentDescription(context.getString(R.string.main_open_history)).performClick()
        awaitText(title)
        openCard()

        Espresso.pressBack()

        awaitReaderClosed()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun deletingInTheReader_returnsToTheListWhereItCanBeUndone() {
        openCard()
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_more_actions)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.delete_item_description)).performClick()

        awaitReaderClosed()
        awaitText(context.getString(R.string.history_item_deleted))
        composeRule.onNodeWithText(title).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.history_undo)).performClick()

        awaitText(title)
        assertNotNull(runBlocking { db.transcriptionHistoryDao().getById(historyId) })
    }

    @Test
    fun leavingTheApp_finishesADeletion() {
        openCard()
        composeRule.onNodeWithContentDescription(context.getString(R.string.reader_more_actions)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.delete_item_description)).performClick()
        awaitText(context.getString(R.string.history_item_deleted))

        launcher.close()

        composeRule.waitUntil(TIMEOUT_MILLIS) {
            runBlocking { db.transcriptionHistoryDao().getById(historyId) } == null
        }
        assertNull(runBlocking { db.transcriptionJobDao().getJobById(jobId) })
    }

    private fun openCard() {
        awaitText(title)
        composeRule.onNode(hasText(title) and hasClickAction()).performClick()
        composeRule.waitUntil(TIMEOUT_MILLIS) { readerIsShown() }
    }

    private fun awaitReaderClosed() = composeRule.waitUntil(TIMEOUT_MILLIS) { !readerIsShown() }

    private fun readerIsShown(): Boolean =
        composeRule.onAllNodes(hasContentDescription(context.getString(R.string.reader_more_actions)))
            .fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = composeRule.waitUntil(TIMEOUT_MILLIS) {
        composeRule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
