package com.appdrawer.ui

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.appdrawer.install.ApkFile
import com.appdrawer.install.InstallRoute.Plan
import com.appdrawer.install.PreferredInstaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface OpenApkState {
    data object Reading : OpenApkState
    data class Unreadable(val reason: String) : OpenApkState

    data class Ready(val apk: ApkFile, val installedCode: Long?, val installedName: String?, val plan: Plan) : OpenApkState {
        val isUpdate get() = installedCode != null && installedCode < apk.versionCode
        /** Android refuses to go back to an older version. */
        val canInstall get() = installedCode == null || installedCode <= apk.versionCode
        val note: String get() = when {
            installedCode == null -> "New app"
            !canInstall -> "This is older than the installed version ($installedName), so Android won't install it."
            isUpdate -> "Updates $installedName to ${apk.versionName}"
            else -> "Already installed in this version. You can install it again."
        }
    }

    data class Installing(val apk: ApkFile) : OpenApkState
    data class Done(val apk: ApkFile) : OpenApkState
    data class Failed(val apk: ApkFile, val reason: String) : OpenApkState
}

/** One APK that another app asked App Drawer to open. */
class OpenApkViewModel(application: Application) : AndroidViewModel(application) {
    private val ctx get() = getApplication<Application>()
    var state by mutableStateOf<OpenApkState>(OpenApkState.Reading); private set
    private var file: File? = null

    fun open(uri: Uri?) {
        if (file != null) return // the screen was rotated
        val dir = File(ctx.cacheDir, "opened").apply { mkdirs() }
        // Left over when App Drawer updated itself.
        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 60 * 60_000 }?.forEach { it.delete() }
        val dest = File.createTempFile("open", ".apk", dir).also { file = it }
        viewModelScope.launch {
            state = try {
                // Only files another app hands over. A file:// address could point into App Drawer's own storage.
                require(uri?.scheme == "content") { "Couldn't open this file" }
                ready(withContext(Dispatchers.IO) { ApkFile.read(ctx, uri!!, dest) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OpenApkState.Unreadable(e.message ?: "Couldn't read this file")
            }
        }
    }

    private fun ready(apk: ApkFile): OpenApkState.Ready {
        val installed = runCatching { ctx.packageManager.getPackageInfo(apk.packageName, 0) }.getOrNull()
        return OpenApkState.Ready(apk, installed?.let(PackageInfoCompat::getLongVersionCode), installed?.versionName, PreferredInstaller.plan(ctx))
    }

    /** Back from Settings: installing may be allowed now. */
    fun recheck() {
        (state as? OpenApkState.Ready)?.let { state = ready(it.apk) }
    }

    fun install() {
        val apk = when (val s = state) {
            is OpenApkState.Ready -> s.apk
            is OpenApkState.Failed -> s.apk
            else -> return
        }
        state = OpenApkState.Installing(apk)
        viewModelScope.launch {
            state = try {
                val result = PreferredInstaller.install(ctx, apk.file, apk.packageName)
                if (result.success) OpenApkState.Done(apk) else OpenApkState.Failed(apk, result.message ?: "Install failed")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                OpenApkState.Failed(apk, e.message ?: e.toString())
            }
        }
    }

    override fun onCleared() {
        file?.delete()
    }
}

@Composable
fun OpenApkCard(
    state: OpenApkState,
    ownPackage: String,
    onInstall: () -> Unit,
    onAllow: () -> Unit,
    onSetUp: () -> Unit,
    onOpenApp: (String) -> Unit,
    onClose: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            when (state) {
                OpenApkState.Reading -> {
                    Text("Reading the file…", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is OpenApkState.Unreadable -> {
                    Text("Can't open this file", style = MaterialTheme.typography.titleMedium)
                    Text(state.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Buttons("Close", onClose)
                }
                is OpenApkState.Ready -> {
                    ApkHeader(state.apk)
                    Text(
                        state.note, style = MaterialTheme.typography.bodyMedium,
                        color = if (state.canInstall) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                    )
                    if (!state.canInstall) {
                        Buttons("Close", onClose)
                    } else when (state.plan) {
                        Plan.ASK_ALLOW -> {
                            Explain("Android needs your OK once before App Drawer can install apps.")
                            Buttons("Cancel", onClose, "Allow", onAllow)
                        }
                        Plan.SETUP_ADB -> {
                            Explain(POLICY_BLOCKED_MESSAGE)
                            Buttons("Cancel", onClose, "Set up", onSetUp)
                        }
                        else -> {
                            if (state.apk.packageName == ownPackage) {
                                Explain("App Drawer closes while it updates itself. Open it again after a few seconds.")
                            }
                            Buttons("Cancel", onClose, if (state.isUpdate) "Update" else "Install", onInstall)
                        }
                    }
                }
                is OpenApkState.Installing -> {
                    ApkHeader(state.apk)
                    Text("Installing…", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is OpenApkState.Done -> {
                    ApkHeader(state.apk)
                    Text("Installed ✓", style = MaterialTheme.typography.bodyMedium)
                    Buttons("Done", onClose, "Open", { onOpenApp(state.apk.packageName) })
                }
                is OpenApkState.Failed -> {
                    ApkHeader(state.apk)
                    Text(state.reason, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    Buttons("Close", onClose, "Try again", onInstall)
                }
            }
        }
    }
}

@Composable
private fun Explain(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ApkHeader(apk: ApkFile) {
    val icon = remember(apk) { apk.icon?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (icon != null) Image(icon, null, Modifier.size(56.dp), filterQuality = FilterQuality.High)
        Column {
            Text(apk.label, style = MaterialTheme.typography.titleLarge)
            Text("Version ${apk.versionName} · ${formatSize(apk.size)}", style = MaterialTheme.typography.bodyMedium)
            Text(apk.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Buttons(dismiss: String, onDismiss: () -> Unit, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        TextButton(onClick = onDismiss) { Text(dismiss) }
        if (action != null) Button(onClick = onAction) { Text(action) }
    }
}
