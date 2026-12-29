@file:OptIn(ExperimentalMaterial3Api::class)

package com.appdrawer.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Default.Home),
    Apps("Apps", Icons.Default.Apps),
    Updates("Updates", Icons.Default.SystemUpdate),
    Settings("Settings", Icons.Default.Settings),
}

@Composable
fun MainScreen(vm: AppViewModel, initialTab: Tab) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    var detailPkg by rememberSaveable { mutableStateOf<String?>(null) }
    var showUpload by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }
    // Pick up installs/uninstalls done outside the app (and the system confirm dialog closing).
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.refreshInstalled(); vm.checkOfflineHelper() }
    BackHandler(enabled = showUpload || detailPkg != null) {
        if (showUpload) showUpload = false else detailPkg = null
    }

    val detailApp = detailPkg?.let { pkg -> vm.catalog?.apps?.find { it.packageName == pkg } }
    val overlay = showUpload || detailApp != null

    androidx.compose.runtime.CompositionLocalProvider(LocalInstalledVersions provides vm.installed) {
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (!overlay) {
                NavigationBar {
                    Tab.entries.forEach { t ->
                        NavigationBarItem(
                            selected = tab == t,
                            onClick = { tab = t },
                            icon = {
                                if (t == Tab.Updates && vm.updates.isNotEmpty()) {
                                    BadgedBox(badge = { Badge { Text(vm.updates.size.toString()) } }) { Icon(t.icon, t.label) }
                                } else Icon(t.icon, t.label)
                            },
                            label = { Text(t.label) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).statusBarsPadding()) {
            when {
                showUpload -> UploadScreen(vm) { showUpload = false }
                detailApp != null -> DetailScreen(detailApp, vm) { detailPkg = null }
                else -> when (tab) {
                    Tab.Home -> HomeScreen(vm, onUpload = { showUpload = true }, onOpenApp = { detailPkg = it }, onOpenUpdates = { tab = Tab.Updates }, onOpenSettings = { tab = Tab.Settings })
                    Tab.Apps -> AppsScreen(vm) { detailPkg = it }
                    Tab.Updates -> UpdatesScreen(vm) { detailPkg = it }
                    Tab.Settings -> SettingsScreen(vm)
                }
            }
        }
    }
    }
}
