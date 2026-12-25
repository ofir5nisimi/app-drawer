@file:OptIn(ExperimentalMaterial3Api::class)

package com.appdrawer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.appdrawer.data.AppVersion
import com.appdrawer.data.CatalogApp

@Composable
fun DetailScreen(app: CatalogApp, vm: AppViewModel, onBack: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var deleteApp by remember { mutableStateOf(false) }
    var deleteVersion by remember { mutableStateOf<AppVersion?>(null) }
    val installedCode = vm.installed[app.packageName]
    val canManage = vm.config.hasToken

    Column {
        TopAppBar(
            title = { Text(app.name, maxLines = 1) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (installedCode != null) DropdownMenuItem(text = { Text("Uninstall") }, onClick = { menu = false; vm.uninstall(app.packageName) })
                    if (canManage) DropdownMenuItem(text = { Text("Edit details") }, onClick = { menu = false; editing = true })
                    if (canManage && app.inCatalog) DropdownMenuItem(text = { Text("Remove uploaded versions") }, onClick = { menu = false; deleteApp = true })
                    DropdownMenuItem(text = { Text("Hide from App Drawer") }, onClick = { menu = false; vm.hideApp(app.packageName); onBack() })
                }
            },
        )
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AppIcon(app, size = 72.dp)
                    Column(Modifier.weight(1f)) {
                        Text(app.name, style = MaterialTheme.typography.titleLarge)
                        Text(app.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(app.category, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (app.repo.isNotEmpty()) Text("github.com/${app.repo}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AppActionButton(app, vm)
                }
            }
            if (installedCode != null) {
                item {
                    val name = app.versions.find { it.versionCode == installedCode }?.versionName ?: "code $installedCode"
                    Text("Installed: $name", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                }
            }
            if (app.description.isNotBlank()) item { Text(app.description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp)) }
            item { Text("Versions", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp)) }
            items(app.versions.sortedByDescending { it.versionCode }, key = { it.versionCode }) { v ->
                Column {
                    HorizontalDivider(Modifier.padding(bottom = 8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("v${v.versionName}  (${v.versionCode})", style = MaterialTheme.typography.titleSmall)
                            Text("${formatSize(v.size)} · ${v.publishedAt.take(10)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (v.changelog.isNotBlank()) Text(v.changelog, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                        }
                        val busy = vm.busy.containsKey(app.packageName)
                        when {
                            installedCode == v.versionCode -> Text("Installed", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                            // Android refuses downgrades, so older versions can't be installed over a newer one.
                            installedCode == null || v.versionCode > installedCode ->
                                OutlinedButton(enabled = !busy, onClick = { vm.install(app, v) }) { Text(if (installedCode == null) "Install" else "Update") }
                        }
                        // Releases in an app's own repo are managed there; only uploaded versions can be deleted here.
                        if (canManage && v.repo.isEmpty()) IconButton(onClick = { deleteVersion = v }) { Icon(Icons.Default.Delete, "Delete version") }
                    }
                }
            }
        }
    }

    if (editing) {
        var name by remember { mutableStateOf(app.name) }
        var desc by remember { mutableStateOf(app.description) }
        var cat by remember { mutableStateOf(app.category) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Edit details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                    OutlinedTextField(cat, { cat = it }, label = { Text("Category") }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text("Description") })
                }
            },
            confirmButton = { TextButton(onClick = { vm.editApp(app, name, desc, cat); editing = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
    deleteVersion?.let { v ->
        AlertDialog(
            onDismissRequest = { deleteVersion = null },
            title = { Text("Delete v${v.versionName}?") },
            text = { Text("The APK and its GitHub release are deleted permanently.") },
            confirmButton = { TextButton(onClick = { vm.deleteVersion(app, v); deleteVersion = null; if (app.versions.size <= 1 && app.repo.isEmpty()) onBack() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleteVersion = null }) { Text("Cancel") } },
        )
    }
    if (deleteApp) {
        AlertDialog(
            onDismissRequest = { deleteApp = false },
            title = { Text("Remove ${app.name}?") },
            text = {
                val n = app.versions.count { it.repo.isEmpty() }
                Text("The $n uploaded version(s) and their releases in the catalog repo are deleted." +
                    (if (app.repo.isNotEmpty()) " Releases in ${app.repo} are not touched." else "") +
                    " The installed app on this phone stays.")
            },
            confirmButton = { TextButton(onClick = { vm.deleteApp(app); deleteApp = false; onBack() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { deleteApp = false }) { Text("Cancel") } },
        )
    }
}
