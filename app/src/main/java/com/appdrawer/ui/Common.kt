package com.appdrawer.ui

import android.graphics.BitmapFactory
import android.text.format.Formatter
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.appdrawer.data.CatalogApp

/** versionCode per installed catalog package; lets icons switch to the crisp on-device icon once installed. */
val LocalInstalledVersions = compositionLocalOf<Map<String, Long>> { emptyMap() }

@Composable
fun AppIcon(app: CatalogApp, modifier: Modifier = Modifier, size: Dp = 52.dp) {
    val ctx = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(48)
    val installed = LocalInstalledVersions.current[app.packageName]
    val bmp = remember(app.packageName, app.iconPng, installed, px) {
        // Prefer the real launcher icon when the app is installed (full resolution), else the catalog copy.
        val local = if (installed != null) {
            runCatching { ctx.packageManager.getApplicationIcon(app.packageName).toBitmap(px, px).asImageBitmap() }.getOrNull()
        } else null
        local ?: app.iconPng?.let {
            runCatching {
                val bytes = Base64.decode(it, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(bmp, contentDescription = null, filterQuality = FilterQuality.High, modifier = Modifier.fillMaxSize())
        } else {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(size * 0.28f),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(app.name.take(1).uppercase(), style = MaterialTheme.typography.titleLarge)
                }
            }
        }
    }
}

@Composable
fun ScreenHeader(title: String, loading: Boolean, onRefresh: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.headlineMedium)
        if (onRefresh != null) {
            if (loading) {
                CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, contentDescription = "Refresh") }
            }
        }
    }
}

/** The Install / Update / Open button (or progress) for one app, driven by [AppViewModel]. */
@Composable
fun AppActionButton(app: CatalogApp, vm: AppViewModel) {
    val busy = vm.busy[app.packageName]
    val latest = app.latest ?: return
    if (busy != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy.progress != null) {
                CircularProgressIndicator(progress = { busy.progress }, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            } else {
                CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
            }
            Text(busy.label, style = MaterialTheme.typography.labelMedium)
        }
        return
    }
    when (vm.stateOf(app)) {
        AppState.NotInstalled -> Button(onClick = { vm.install(app, latest) }) { Text("Install") }
        is AppState.UpdateAvailable -> Button(onClick = { vm.install(app, latest) }) { Text("Update") }
        AppState.UpToDate -> OutlinedButton(onClick = { vm.open(app.packageName) }) { Text("Open") }
    }
}

@Composable
fun AppRow(app: CatalogApp, vm: AppViewModel, onClick: () -> Unit) {
    val latest = app.latest
    val state = vm.stateOf(app)
    val sub = buildString {
        append(app.category)
        if (latest != null) append(" · v${latest.versionName}")
        if (state is AppState.UpdateAvailable) append(" · update")
    }
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { AppIcon(app) },
        headlineContent = { Text(app.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = { AppActionButton(app, vm) },
    )
}

@Composable
fun InfoCard(title: String, subtitle: String?, modifier: Modifier = Modifier, trailing: @Composable (() -> Unit)? = null) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            trailing?.invoke()
        }
    }
}

@Composable
fun formatSize(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)
