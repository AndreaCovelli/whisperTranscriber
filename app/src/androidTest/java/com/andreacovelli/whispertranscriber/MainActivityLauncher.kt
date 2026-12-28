package com.andreacovelli.whispertranscriber

import android.Manifest
import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry

/** Runs the single-task [MainActivity] with the permission it would otherwise ask for on its first start. */
internal class MainActivityLauncher(private val composeRule: ComposeTestRule) : AutoCloseable {
    lateinit var activity: MainActivity
        private set

    fun launch(): MainActivity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val packageName = instrumentation.targetContext.packageName
        val descriptor = instrumentation.uiAutomation.executeShellCommand(
            "pm grant $packageName ${Manifest.permission.POST_NOTIFICATIONS}",
        )
        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        instrumentation.waitForIdleSync()
        return activity
    }

    override fun close() {
        composeRule.runOnUiThread { activity.finishAndRemoveTask() }
        // The system destroys a finishing activity only after the next one reports idle, with a 10 s
        // idle-timeout fallback, so a busy emulator can exceed waitUntil's default 1 s.
        composeRule.waitUntil(DESTROY_TIMEOUT_MILLIS) { activity.isDestroyed }
    }

    private companion object {
        const val DESTROY_TIMEOUT_MILLIS = 15_000L
    }
}
