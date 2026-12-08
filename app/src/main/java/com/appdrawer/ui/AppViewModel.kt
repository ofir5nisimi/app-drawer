package com.appdrawer.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.appdrawer.data.AppJson
import com.appdrawer.data.AppSettings
import com.appdrawer.data.AppVersion
import com.appdrawer.data.Catalog
import com.appdrawer.data.CatalogApp
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.RepoConfig
import com.appdrawer.data.computeUpdates
import com.appdrawer.install.ApkInstaller
import com.appdrawer.install.InstallEvents
import com.appdrawer.work.UpdateCheckWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64

/** Transient per-app activity shown on its action button. */
data class Busy(val label: String, val progress: Float? = null)

sealed interface AppState {
    data object NotInstalled : AppState
    data object UpToDate : AppState
    data class UpdateAvailable(val installedCode: Long) : AppState
}

/** An APK the user picked, parsed locally before publishing. */
class PickedApk(
    val file: File,
    val packageName: String,
    val label: String,
    val versionName: String,
    val versionCode: Long,
    val icon: ByteArray?,
    val size: Long,
)

data class UploadStatus(val stage: String, val progress: Float? = null)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val ctx get() = getApplication<Application>()
    val settings = AppSettings(application)

    var config by mutableStateOf(settings.config); private set
    private val api = GitHubApi { config }

    var catalog by mutableStateOf<Catalog?>(null); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var installed by mutableStateOf<Map<String, Long>>(emptyMap()); private set
    val busy = mutableStateMapOf<String, Busy>()
    var message by mutableStateOf<String?>(null)
    var autoCheck by mutableStateOf(settings.autoCheck); private set

    var connectionResult by mutableStateOf<String?>(null); private set
    var testing by mutableStateOf(false); private set

    var picked by mutableStateOf<PickedApk?>(null); private set
    var pickError by mutableStateOf<String?>(null); private set
    var uploadStatus by mutableStateOf<UploadStatus?>(null); private set
    var uploadDone by mutableStateOf<String?>(null)

    private val cacheFile get() = File(ctx.filesDir, "catalog-cache.json")

    val updates: List<Pair<CatalogApp, AppVersion>> get() = computeUpdates(catalog, installed)

    init {
        // Show the last known catalog instantly (works offline), then refresh from GitHub.
        runCatching { catalog = AppJson.decodeFromString<Catalog>(cacheFile.readText()) }
        refreshInstalled()
        refresh()
        viewModelScope.launch { InstallEvents.results.collect { refreshInstalled() } }
    }

    // ---- catalog / installed state -----------------------------------------------------------

    fun refresh() {
        if (!config.isConfigured) {
            error = "Set the catalog repository in Settings."
            return
        }
        viewModelScope.launch {
            loading = true
            error = null
            try {
                val fresh = api.fetchCatalog().catalog
                catalog = fresh
                runCatching { cacheFile.writeText(AppJson.encodeToString(fresh)) }
                refreshInstalled()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.toString()
            } finally {
                loading = false
            }
        }
    }

    fun refreshInstalled() {
        installed = ApkInstaller.installedVersions(ctx, catalog?.apps.orEmpty().map { it.packageName })
    }

    fun stateOf(app: CatalogApp): AppState {
        val cur = installed[app.packageName] ?: return AppState.NotInstalled
        val latest = app.latest ?: return AppState.UpToDate
        return if (latest.versionCode > cur) AppState.UpdateAvailable(cur) else AppState.UpToDate
    }

    // ---- install / update --------------------------------------------------------------------

    fun install(app: CatalogApp, version: AppVersion) {
        viewModelScope.launch { installInternal(app, version) }
    }

    fun updateAll() {
        val queue = updates
        viewModelScope.launch {
            for ((app, version) in queue) {
                if (!ApkInstaller.canInstall(ctx)) break
                installInternal(app, version)
            }
        }
    }

    private suspend fun installInternal(app: CatalogApp, version: AppVersion): Boolean {
        val pkg = app.packageName
        if (!ApkInstaller.canInstall(ctx)) {
            message = "Allow App Drawer to install apps, then try again"
            ApkInstaller.openUnknownSourcesSettings(ctx)
            return false
        }
        if (busy.containsKey(pkg)) return false
        busy[pkg] = Busy("Starting…", 0f)
        val file = File(ctx.cacheDir, "apks/$pkg-${version.versionCode}.apk")
        return try {
            api.downloadAsset(version.assetId, file) { p ->
                busy[pkg] = Busy("${(p * 100).toInt()}%", p)
            }
            if (version.sha256.isNotEmpty() && sha256(file) != version.sha256) {
                throw IllegalStateException("Downloaded file is corrupted (checksum mismatch)")
            }
            busy[pkg] = Busy("Installing…")
            val result = ApkInstaller.installAndAwait(ctx, file, pkg)
            if (!result.success) message = "${app.name}: ${result.message ?: "install failed"}"
            refreshInstalled()
            result.success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message = "${app.name}: ${e.message ?: e}"
            false
        } finally {
            file.delete()
            busy.remove(pkg)
        }
    }

    fun open(pkg: String) {
        if (!ApkInstaller.launch(ctx, pkg)) message = "This app has no launcher screen"
    }

    fun uninstall(pkg: String) = ApkInstaller.uninstall(ctx, pkg)

    // ---- settings ----------------------------------------------------------------------------

    fun saveConfig(newConfig: RepoConfig) {
        settings.config = newConfig
        config = settings.config
        catalog = null
        refresh()
    }

    fun updateAutoCheck(enabled: Boolean) {
        autoCheck = enabled
        settings.autoCheck = enabled
        UpdateCheckWorker.schedule(ctx, enabled)
    }

    /** Verifies repo access, reports write permission, and creates an empty catalog.json if missing. */
    fun testConnection() {
        viewModelScope.launch {
            testing = true
            connectionResult = null
            connectionResult = try {
                val info = api.repoInfo()
                var file = api.fetchCatalog()
                var note = ""
                if (file.sha == null && config.hasToken && info.canPush) {
                    api.putCatalog(Catalog(), null, "Initialize App Drawer catalog")
                    file = api.fetchCatalog()
                    note = " Created catalog.json."
                } else if (file.sha == null) {
                    note = " catalog.json doesn't exist yet."
                }
                val access = if (info.canPush && config.hasToken) "read & write access" else "read-only access"
                "Connected to ${config.slug} ($access) · ${file.catalog.apps.size} apps.$note"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Failed: ${e.message ?: e}"
            } finally {
                testing = false
            }
            refresh()
        }
    }

    // ---- upload / publish --------------------------------------------------------------------

    fun pickApk(uri: Uri) {
        viewModelScope.launch {
            pickError = null
            uploadDone = null
            try {
                picked = withContext(Dispatchers.IO) { parseApk(uri) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                picked = null
                pickError = e.message ?: "Couldn't read this file"
            }
        }
    }

    fun clearPicked() {
        picked?.file?.delete()
        picked = null
        pickError = null
        uploadStatus = null
    }

    private fun parseApk(uri: Uri): PickedApk {
        val dest = File(ctx.cacheDir, "upload/upload.apk").apply { parentFile?.mkdirs() }
        ctx.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
            ?: error("Couldn't open the selected file")
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(dest.absolutePath, 0)
            ?: error("That doesn't look like a valid APK (split APKs/bundles aren't supported yet)")
        val ai = info.applicationInfo ?: error("APK has no application info")
        ai.sourceDir = dest.absolutePath
        ai.publicSourceDir = dest.absolutePath
        val icon = runCatching {
            val bmp = ai.loadIcon(pm).toBitmap(96, 96)
            ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        }.getOrNull()
        return PickedApk(
            file = dest,
            packageName = info.packageName,
            label = ai.loadLabel(pm).toString(),
            versionName = info.versionName ?: PackageInfoCompat.getLongVersionCode(info).toString(),
            versionCode = PackageInfoCompat.getLongVersionCode(info),
            icon = icon,
            size = dest.length(),
        )
    }

    fun publish(name: String, description: String, category: String, changelog: String) {
        val apk = picked ?: return
        if (uploadStatus != null) return
        viewModelScope.launch {
            uploadDone = null
            try {
                publishInternal(apk, name.trim().ifBlank { apk.label }, description.trim(), category.trim().ifBlank { "Other" }, changelog.trim())
                uploadDone = "Published ${name.ifBlank { apk.label }} ${apk.versionName}"
                apk.file.delete()
                picked = null
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Publish failed: ${e.message ?: e}"
            } finally {
                uploadStatus = null
            }
        }
    }

    private suspend fun publishInternal(apk: PickedApk, name: String, description: String, category: String, changelog: String) {
        if (!config.hasToken) throw IllegalStateException("Add a GitHub token with write access in Settings first")
        uploadStatus = UploadStatus("Checking catalog…")
        var file = api.fetchCatalog()
        if (file.sha == null) {
            api.putCatalog(Catalog(), null, "Initialize App Drawer catalog")
            file = api.fetchCatalog()
        }
        val existing = file.catalog.apps.find { it.packageName == apk.packageName }
        if (existing?.versions?.any { it.versionCode == apk.versionCode } == true) {
            throw IllegalStateException("Version code ${apk.versionCode} is already published for ${existing.name}. Bump versionCode.")
        }

        val sha = withContext(Dispatchers.IO) { sha256(apk.file) }
        val tag = "${apk.packageName}-v${apk.versionName}".replace(Regex("[^A-Za-z0-9._-]"), "_")
        uploadStatus = UploadStatus("Creating release…")
        val release = api.createRelease(tag, "$name ${apk.versionName}", changelog)
        val asset = try {
            val fileName = "${name.replace(Regex("[^A-Za-z0-9._-]"), "_")}-${apk.versionName}.apk"
            api.uploadAsset(release.id, fileName, apk.file) { p -> uploadStatus = UploadStatus("Uploading ${(p * 100).toInt()}%", p) }
        } catch (e: Exception) {
            runCatching { api.deleteRelease(release.id, tag) } // don't leave an empty release behind
            throw e
        }

        uploadStatus = UploadStatus("Updating catalog…")
        val version = AppVersion(
            versionName = apk.versionName,
            versionCode = apk.versionCode,
            tag = tag,
            releaseId = release.id,
            assetId = asset.id,
            assetName = asset.name,
            size = asset.size,
            sha256 = sha,
            changelog = changelog,
            publishedAt = Instant.now().toString(),
        )
        val icon = apk.icon?.let { Base64.getEncoder().encodeToString(it) }
        try {
            api.updateCatalog("Publish $name ${apk.versionName}") { cat ->
                val old = cat.apps.find { it.packageName == apk.packageName }
                val merged = CatalogApp(
                    packageName = apk.packageName,
                    name = name,
                    description = description,
                    category = category,
                    iconPng = icon ?: old?.iconPng,
                    versions = ((old?.versions.orEmpty()) + version).sortedByDescending { it.versionCode },
                )
                cat.copy(apps = (cat.apps.filter { it.packageName != apk.packageName } + merged).sortedBy { it.name.lowercase() })
            }
        } catch (e: Exception) {
            runCatching { api.deleteRelease(release.id, tag) }
            throw e
        }
    }

    // ---- manage ------------------------------------------------------------------------------

    fun deleteVersion(app: CatalogApp, version: AppVersion) {
        viewModelScope.launch {
            try {
                api.deleteRelease(version.releaseId, version.tag)
                api.updateCatalog("Remove ${app.name} ${version.versionName}") { cat ->
                    cat.copy(apps = cat.apps.mapNotNull { a ->
                        if (a.packageName != app.packageName) a
                        else a.copy(versions = a.versions.filter { it.versionCode != version.versionCode })
                            .takeIf { it.versions.isNotEmpty() }
                    })
                }
                message = "Removed ${app.name} ${version.versionName}"
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Delete failed: ${e.message ?: e}"
            }
        }
    }

    fun deleteApp(app: CatalogApp) {
        viewModelScope.launch {
            try {
                app.versions.forEach { runCatching { api.deleteRelease(it.releaseId, it.tag) } }
                api.updateCatalog("Remove ${app.name}") { cat -> cat.copy(apps = cat.apps.filter { it.packageName != app.packageName }) }
                message = "Removed ${app.name} from the catalog"
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Delete failed: ${e.message ?: e}"
            }
        }
    }

    fun editApp(app: CatalogApp, name: String, description: String, category: String) {
        viewModelScope.launch {
            try {
                api.updateCatalog("Edit ${app.name}") { cat ->
                    cat.copy(apps = cat.apps.map {
                        if (it.packageName == app.packageName) it.copy(name = name.trim().ifBlank { it.name }, description = description.trim(), category = category.trim().ifBlank { "Other" }) else it
                    })
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Save failed: ${e.message ?: e}"
            }
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
