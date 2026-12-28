package com.andreacovelli.whispertranscriber

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.andreacovelli.whispertranscriber.ui.screens.RemoveFileDialog
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoveFileDialogInstrumentedTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun dialog_reportsWhetherToKeepAsking() {
        val answers = mutableListOf<Boolean?>()
        composeRule.setContent {
            MaterialTheme { RemoveFileDialog(onConfirm = { answers += it }, onDismiss = { answers += null }) }
        }
        val dontAskAgain = composeRule.onNodeWithText(context.getString(R.string.remove_file_dont_ask_again))
        val remove = composeRule.onNodeWithText(context.getString(R.string.remove_file_confirm))

        dontAskAgain.assertIsOff()
        remove.performClick()
        dontAskAgain.performClick()
        dontAskAgain.assertIsOn()
        remove.performClick()
        composeRule.onNodeWithText(context.getString(R.string.cancel)).performClick()

        composeRule.runOnIdle { assertEquals(listOf(false, true, null), answers) }
    }
}
