package com.appdrawer.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.appdrawer.install.ApkInstaller
import com.appdrawer.install.InstallRoute

@Composable
fun HomeScreen(vm: AppViewModel, onUpload: () -> Unit, onOpenApp: (String) -> Unit, onOpenUpdates: () -> Unit, onOpenSettings: () -> Unit) {
    val ctx = LocalContext.current
    val apps = vm.catalog?.apps.orEmpty()
    val updateCount = vm.updates.size
    LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
        item { ScreenHeader("App Drawer", vm.loading, vm::refresh) }

        item {
            val ok = vm.error == null && (vm.config.isConfigured || vm.config.scanRepos)
            val title = if (ok) "Connected to GitHub · ${vm.config.owner}" else "Can't reach GitHub"
            val subtitle = when {
                vm.error != null -> vm.error
                else -> "${apps.size} apps · " + if (updateCount == 0) "all up to date" else "$updateCount update${if (updateCount == 1) "" else "s"} available"
            }
            InfoCard(
                title, subtitle,
                Modifier.padding(horizontal = 16.dp).clickable { if (ok && updateCount > 0) onOpenUpdates() else if (!ok) onOpenSettings() },
            ) {
                Surface(shape = CircleShape, color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, modifier = Modifier.size(48.dp)) {
                    Icon(if (ok) Icons.Default.Shield else Icons.Default.CloudOff, null, Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }

        when (vm.installPlan()) {
            InstallRoute.Plan.ASK_ALLOW -> item {
                InfoCard(
                    "Allow installing apps", "Android needs your OK once before App Drawer can install APKs",
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                ) { Button(onClick = { ApkInstaller.openUnknownSourcesSettings(ctx) }) { Text("Allow") } }
            }
            // A work profile's policy blocks the normal installer; Wireless debugging is not blocked.
            InstallRoute.Plan.SETUP_ADB -> item {
                InfoCard(
                    "Install with Wireless debugging",
                    if (vm.debuggingBlockedByPolicy) "Your work policy blocks both installing apps and debugging on this phone."
                    else "Your work policy blocks the normal installer. Wireless debugging installs anyway: one-time setup.",
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                ) { if (!vm.debuggingBlockedByPolicy) Button(onClick = onOpenSettings) { Text("Set up") } }
            }
            else -> Unit
        }

        if (vm.useAdb && vm.adbPaired && vm.offlineInstalls && vm.offlineReady == false) {
            item {
                InfoCard(
                    "Installs without Wi-Fi are off",
                    "Normal after the phone restarts. Connect to Wi-Fi once and tap Turn on.",
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                ) { Button(enabled = !vm.adbBusy, onClick = vm::turnOnOfflineHelper) { Text("Turn on") } }
            }
        }

        item {
            OutlinedCard(
                onClick = onUpload,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(24.dp),
            ) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Column(Modifier.weight(1f)) {
                        Text("Upload app or new version", style = MaterialTheme.typography.titleMedium)
                        Text("Pick an APK — it's published to your catalog", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(Icons.Default.CloudUpload, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (apps.isNotEmpty()) {
            item {
                Text("Your apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 20.dp, top = 8.dp, bottom = 8.dp))
            }
            item {
                LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(apps, key = { it.packageName }) { app ->
                        Column(Modifier.width(88.dp).clickable { onOpenApp(app.packageName) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            AppIcon(app, size = 72.dp)
                            Text(app.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        } else if (vm.error == null && !vm.loading) {
            item {
                Text(
                    "No apps yet. Publish a GitHub Release with an APK in any of your repositories, or tap “Upload app or new version”.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
    }
}
