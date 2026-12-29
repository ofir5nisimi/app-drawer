package com.appdrawer

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.appdrawer.install.ApkFile
import com.appdrawer.install.InstallRoute.Plan
import com.appdrawer.ui.AppDrawerTheme
import com.appdrawer.ui.OpenApkCard
import com.appdrawer.ui.OpenApkState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Opening an APK file from another app (Claude, Files, Telegram…) with App Drawer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class OpenApkTest {
    @get:Rule val compose = createComposeRule()

    private fun handlers(uri: String, type: String?): List<String> {
        val intent = Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_DEFAULT).setDataAndType(Uri.parse(uri), type)
        return ApplicationProvider.getApplicationContext<android.app.Application>().packageManager
            .queryIntentActivities(intent, 0).map { it.activityInfo.name }
    }

    /** Regression: "Open with" listed other installers for an APK, but not App Drawer. */
    @Test fun appDrawerIsOfferedForApkFiles() {
        val apk = "application/vnd.android.package-archive"
        assertEquals(listOf("com.appdrawer.OpenApkActivity"), handlers("content://files/AppDrawer-0.5.0.apk", apk))
        assertTrue(handlers("content://files/photo.jpg", "image/jpeg").isEmpty())
        assertTrue(handlers("https://example.com/a.apk", null).isEmpty())
    }

    private fun apk(code: Long, pkg: String = "agala") = ApkFile(File("x"), pkg, "Agala", "1.$code", code, null, 1000)

    @Test fun saysWhatWillHappen() {
        assertEquals("New app", OpenApkState.Ready(apk(3), null, null, Plan.ADB).note)
        assertEquals("Updates 1.2 to 1.3", OpenApkState.Ready(apk(3), 2, "1.2", Plan.ADB).note)
        assertTrue(OpenApkState.Ready(apk(3), 3, "1.3", Plan.ADB).note.startsWith("Already installed"))
        val old = OpenApkState.Ready(apk(3), 4, "1.4", Plan.ADB)
        assertFalse(old.canInstall)
        assertTrue(old.note, "older" in old.note && "1.4" in old.note)
        assertTrue(OpenApkState.Ready(apk(3), 3, "1.3", Plan.ADB).canInstall)
    }

    @Test fun nothingIsInstalledBeforeTheTap() {
        var installs = 0
        compose.setContent {
            AppDrawerTheme { OpenApkCard(OpenApkState.Ready(apk(3), 2, "1.2", Plan.ADB), "com.appdrawer", { installs++ }, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("Updates 1.2 to 1.3").assertExists()
        assertEquals(0, installs)
        compose.onNodeWithText("Update").assertIsEnabled().performClick()
        assertEquals(1, installs)
    }

    @Test fun updatingAppDrawerItselfSaysThatItCloses() {
        compose.setContent {
            AppDrawerTheme { OpenApkCard(OpenApkState.Ready(apk(7, "com.appdrawer"), 6, "0.5.0", Plan.ADB), "com.appdrawer", {}, {}, {}, {}, {}) }
        }
        compose.onNodeWithText("App Drawer closes while it updates itself. Open it again after a few seconds.").assertExists()
    }

    /** On a phone whose work policy blocks the normal installer, it must lead to Wireless ADB, not to the blocked screen. */
    @Test fun aBlockedInstallerLeadsToSetup() {
        var setup = 0
        compose.setContent {
            AppDrawerTheme { OpenApkCard(OpenApkState.Ready(apk(3), null, null, Plan.SETUP_ADB), "com.appdrawer", {}, {}, { setup++ }, {}, {}) }
        }
        compose.onNodeWithText("Set up").performClick()
        assertEquals(1, setup)
    }
}
