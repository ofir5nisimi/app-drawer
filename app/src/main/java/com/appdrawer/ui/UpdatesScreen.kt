package com.appdrawer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun UpdatesScreen(vm: AppViewModel, onOpenApp: (String) -> Unit) {
    val updates = vm.updates
    val updatePkgs = updates.map { it.first.packageName }.toSet()
    val upToDate = vm.catalog?.apps.orEmpty().filter { it.packageName in vm.installed && it.packageName !in updatePkgs }
    Column {
        ScreenHeader("Updates", vm.loading, vm::refresh)
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                InfoCard(
                    title = if (updates.isEmpty()) "All apps are up to date" else "${updates.size} update${if (updates.size == 1) "" else "s"} available",
                    subtitle = "${vm.installed.size} installed from your catalog",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    if (updates.isNotEmpty()) {
                        Button(onClick = vm::updateAll, enabled = updates.none { vm.busy.containsKey(it.first.packageName) }) { Text("Update all") }
                    }
                }
            }
            if (updates.isNotEmpty()) {
                item { Text("Updates available", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)) }
                items(updates, key = { "u-" + it.first.packageName }) { (app, _) -> AppRow(app, vm) { onOpenApp(app.packageName) } }
            }
            if (upToDate.isNotEmpty()) {
                item { Text("Up to date", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 4.dp)) }
                items(upToDate, key = { "d-" + it.packageName }) { app -> AppRow(app, vm) { onOpenApp(app.packageName) } }
            }
        }
    }
}
