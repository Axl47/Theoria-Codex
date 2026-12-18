package com.theoriacodex.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedCodexFileDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var file: Uri

    @Before
    fun writeACodexFileAsAnotherAppWouldHoldIt() {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "shared-codex-${System.nanoTime()}.json")
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
        }
        file = checkNotNull(context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
        checkNotNull(context.contentResolver.openOutputStream(file)).use { out ->
            out.write("""{"version":1,"title":"$TITLE","posts":[{"source":"PIXIV","sourcePostId":"1"}]}""".toByteArray())
        }
    }

    @After
    fun closeTheAppAndRemoveTheFile() {
        instrumentation.runOnMainSync {
            val activities = ActivityLifecycleMonitorRegistry.getInstance()
            Stage.entries.flatMap(activities::getActivitiesInStage).forEach(Activity::finish)
        }
        context.contentResolver.delete(file, null, null)
    }

    @Test
    fun aCodexFileOpenedFromAnotherAppAsksBeforeImporting_adr_0243() {
        val view = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setDataAndType(file, "application/json")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

        context.startActivity(view)

        val prompt = UiDevice.getInstance(instrumentation).wait(Until.hasObject(By.textContains(TITLE)), WAIT_MS)
        assertTrue("No import confirmation", prompt)
    }

    private companion object {
        const val TITLE = "Shared over intent"
        const val WAIT_MS = 30_000L
    }
}
