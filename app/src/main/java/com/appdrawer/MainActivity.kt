package com.appdrawer

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.appdrawer.ui.AppDrawerTheme
import com.appdrawer.ui.AppViewModel
import com.appdrawer.ui.MainScreen
import com.appdrawer.ui.Tab

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val startTab = when (intent?.getStringExtra(EXTRA_TAB)) {
            "updates" -> Tab.Updates
            "settings" -> Tab.Settings
            else -> Tab.Home
        }
        setContent { AppDrawerTheme { MainScreen(vm, startTab) } }
    }

    companion object {
        const val EXTRA_TAB = "tab"
    }
}
