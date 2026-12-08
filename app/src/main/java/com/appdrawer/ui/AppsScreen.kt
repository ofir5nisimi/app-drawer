package com.appdrawer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun AppsScreen(vm: AppViewModel, onOpenApp: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val all = vm.catalog?.apps.orEmpty()
    val shown = all.filter { query.isBlank() || it.name.contains(query, true) || it.category.contains(query, true) || it.packageName.contains(query, true) }
    Column {
        ScreenHeader("Apps", vm.loading, vm::refresh)
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            placeholder = { Text("Search your apps") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        if (all.isEmpty()) {
            Text(
                vm.error ?: if (vm.loading) "Loading…" else "No apps in the catalog yet.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            items(shown, key = { it.packageName }) { app -> AppRow(app, vm) { onOpenApp(app.packageName) } }
        }
    }
}
