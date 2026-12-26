package com.akvalentine.bigalarm.ui

import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File

/**
 * Saves a picture of the whole screen as [fileName] into the run's additional test output, which
 * AGP copies to build/outputs/connected_android_test_additional_output/. Does nothing if the
 * runner was not given a directory for it.
 */
fun ComposeTestRule.savePicture(fileName: String) {
    val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
    waitForIdle()
    // The window may not have drawn its first frame of this content yet.
    Thread.sleep(700)
    val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
    File(dir).mkdirs()
    File(dir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}
