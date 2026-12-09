@file:OptIn(ExperimentalMaterial3Api::class)

package com.appdrawer.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp

@Composable
fun UploadScreen(vm: AppViewModel, onBack: () -> Unit) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pickApk) }
    val picked = vm.picked
    val publishing = vm.uploadStatus != null

    Column {
        TopAppBar(
            title = { Text("Upload app") },
            navigationIcon = { IconButton(onClick = { vm.clearPicked(); onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        )
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!vm.config.hasToken) {
                InfoCard("GitHub token missing", "Add a token with write access in Settings before publishing.")
            }
            vm.uploadDone?.let { InfoCard("Done", it) }
            vm.pickError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

            if (picked == null) {
                Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.FolderOpen, null, Modifier.padding(end = 8.dp))
                    Text("Choose APK file")
                }
                Text(
                    "The package name, version and icon are read from the APK. Re-uploading the same package with a higher versionCode publishes a new version.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val existing = vm.catalog?.apps?.find { it.packageName == picked.packageName }
                var name by remember(picked) { mutableStateOf(existing?.name ?: picked.label) }
                var desc by remember(picked) { mutableStateOf(existing?.description.orEmpty()) }
                var cat by remember(picked) { mutableStateOf(existing?.category ?: "Other") }
                var changelog by remember(picked) { mutableStateOf("") }
                val icon = remember(picked) { picked.icon?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
                val latest = existing?.latest

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (icon != null) Image(icon, null, Modifier.size(64.dp), filterQuality = androidx.compose.ui.graphics.FilterQuality.High)
                    Column {
                        Text(picked.label, style = MaterialTheme.typography.titleMedium)
                        Text(picked.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("v${picked.versionName} (${picked.versionCode}) · ${formatSize(picked.size)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                val problem = when {
                    existing?.versions?.any { it.versionCode == picked.versionCode } == true -> "Version code ${picked.versionCode} is already published. Bump versionCode in your build."
                    latest != null && picked.versionCode < latest.versionCode -> "Note: this is older than the latest published version (${latest.versionName})."
                    else -> null
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                if (existing == null) Text("New app — it will be added to your catalog.", style = MaterialTheme.typography.bodyMedium)
                else Text("Updates “${existing.name}” (latest: v${latest?.versionName}).", style = MaterialTheme.typography.bodyMedium)

                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !publishing)
                OutlinedTextField(cat, { cat = it }, label = { Text("Category") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !publishing)
                OutlinedTextField(desc, { desc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth(), enabled = !publishing)
                OutlinedTextField(changelog, { changelog = it }, label = { Text("What's new in this version") }, modifier = Modifier.fillMaxWidth(), enabled = !publishing)

                vm.uploadStatus?.let { s ->
                    Text(s.stage, style = MaterialTheme.typography.bodyMedium)
                    if (s.progress != null) LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !publishing && vm.config.hasToken && existing?.versions?.any { it.versionCode == picked.versionCode } != true,
                        onClick = { vm.publish(name, desc, cat, changelog) },
                    ) { Text("Publish") }
                    OutlinedButton(enabled = !publishing, onClick = vm::clearPicked) { Text("Choose another") }
                }
            }
        }
    }
}
