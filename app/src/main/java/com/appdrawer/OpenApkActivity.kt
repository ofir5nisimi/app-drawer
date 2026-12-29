package com.appdrawer

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.appdrawer.install.ApkInstaller
import com.appdrawer.ui.AppDrawerTheme
import com.appdrawer.ui.OpenApkCard
import com.appdrawer.ui.OpenApkState
import com.appdrawer.ui.OpenApkViewModel

/**
 * "Open with App Drawer" for an APK file from another app. Shows what it is and installs it after a tap.
 * Any app can start this screen, and installs can be silent, so nothing happens without that tap.
 */
class OpenApkActivity : ComponentActivity() {
    private val vm: OpenApkViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // No other app may cover this screen to trick someone into tapping Install.
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        vm.open(intent?.data)
        setContent {
            AppDrawerTheme {
                val installing = vm.state is OpenApkState.Installing
                BackHandler(enabled = installing) {}
                Box(
                    Modifier.fillMaxSize()
                        .clickable(remember { MutableInteractionSource() }, indication = null, enabled = !installing) { finish() }
                        .safeDrawingPadding().padding(16.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    OpenApkCard(
                        vm.state, packageName,
                        onInstall = vm::install,
                        onAllow = { ApkInstaller.openUnknownSourcesSettings(this@OpenApkActivity) },
                        onSetUp = {
                            startActivity(Intent(this@OpenApkActivity, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "settings").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        },
                        onOpenApp = { ApkInstaller.launch(this@OpenApkActivity, it); finish() },
                        onClose = ::finish,
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.recheck()
    }
}
