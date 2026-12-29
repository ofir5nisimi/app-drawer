package com.appdrawer.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.appdrawer.BuildConfig
import com.appdrawer.data.RepoConfig
import com.appdrawer.install.ApkInstaller

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val ctx = LocalContext.current
    var owner by remember { mutableStateOf(vm.config.owner) }
    var repo by remember { mutableStateOf(vm.config.repo) }
    var branch by remember { mutableStateOf(vm.config.branch) }
    var token by remember { mutableStateOf(vm.config.token) }
    var scanToken by remember { mutableStateOf(vm.config.scanToken) }
    var scanRepos by remember { mutableStateOf(vm.config.scanRepos) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ScreenHeader("Settings", false, null)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Your GitHub", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(owner, { owner = it }, label = { Text("GitHub account") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Find apps in my repositories")
                    Text(
                        "Every repository with a GitHub Release that has an .apk shows up here automatically, with its new versions.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = scanRepos, onCheckedChange = { scanRepos = it })
            }
            if (scanRepos) {
                OutlinedTextField(
                    scanToken, { scanToken = it }, label = { Text("Read-only token (all repositories)") }, singleLine = true,
                    supportingText = { Text("Fine-grained token: All repositories, Contents: Read-only. Needed for private repos. Empty = use the catalog token.") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                vm.scanSummary?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                vm.scanWarnings.take(5).forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }

            Text("Catalog repository", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Text(
                "Where APKs you upload from this phone are stored (catalog.json + one release per version).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(repo, { repo = it }, label = { Text("Repository") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(branch, { branch = it }, label = { Text("Branch") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(
                token, { token = it }, label = { Text("Catalog token") }, singleLine = true,
                supportingText = { Text("Fine-grained token, Contents: read & write on the catalog repo. Needed to upload.") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !vm.testing,
                    onClick = {
                        vm.saveConfig(RepoConfig(owner, repo, branch.ifBlank { "main" }, token, scanToken, scanRepos), refreshNow = false)
                        vm.testConnection()
                    },
                ) { Text(if (vm.testing) "Connecting…" else "Save & connect") }
            }
            vm.connectionResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        }

        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Updates", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("Check for updates in the background")
                    Text("Every ~6 hours, with a notification", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = vm.autoCheck, onCheckedChange = {
                    vm.updateAutoCheck(it)
                    if (it && Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                })
            }

            if (vm.hiddenApps.isNotEmpty()) {
                Text("Hidden apps", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
                vm.hiddenApps.forEach { (pkg, name) ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(name, Modifier.weight(1f))
                        TextButton(onClick = { vm.unhideApp(pkg) }) { Text("Show") }
                    }
                }
            }

            if (vm.adbSupported) AdbSection(vm)

            Text("Installing", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
            val allowed = ApkInstaller.canInstall(ctx)
            Text(
                if (allowed) "App Drawer is allowed to install apps ✓" else "App Drawer is not yet allowed to install apps",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!allowed) OutlinedButton(onClick = { ApkInstaller.openUnknownSourcesSettings(ctx) }) { Text("Open install permission") }

            Text("App Drawer ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        }
    }
}

@Composable
private fun AdbSection(vm: AppViewModel) {
    var port by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    // Android 13+ keeps notifications off until asked; without them the pairing notification is invisible.
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.startPairing() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 12.dp)) {
        Text("Wireless ADB (silent installs)", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("Install with Wireless ADB")
                Text(
                    "No confirm dialog. Falls back to the normal installer if ADB isn't reachable.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = vm.useAdb, onCheckedChange = vm::updateUseAdb)
        }
        if (vm.useAdb) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("Also without Wi-Fi")
                Text(
                    "Keeps a small install helper running until the phone restarts. Needs USB debugging, so App Drawer keeps it on.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = vm.offlineInstalls, onCheckedChange = vm::updateOfflineInstalls)
        }
        Text(
            "One-time setup: turn on Developer options > Wireless debugging (Wi-Fi required), tap “Pair device with pairing code”, then use one of the options below. “Pair via notification” opens that settings screen for you and shows a notification where you type the code.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                else vm.startPairing()
            }) { Text("Pair via notification") }
            OutlinedButton(enabled = !vm.adbBusy, onClick = vm::testAdb) { Text("Test connection") }
        }
        Text("Or, in split-screen, enter the pairing port and code shown on that dialog:", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                port, { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("Code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
            )
        }
        OutlinedButton(
            enabled = !vm.adbBusy && port.isNotEmpty() && code.length == 6,
            onClick = { vm.pairManually(port.toInt(), code) },
        ) { Text(if (vm.adbBusy) "Working…" else "Pair") }
        vm.adbStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (vm.adbPaired) Text("This device is paired.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
