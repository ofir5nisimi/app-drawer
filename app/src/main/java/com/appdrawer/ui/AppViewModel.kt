package com.appdrawer.ui

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.appdrawer.adb.AdbEvents
import com.appdrawer.adb.AdbInstaller
import com.appdrawer.adb.OfflineInstaller
import com.appdrawer.install.InstallRoute
import com.appdrawer.adb.AdbManager
import com.appdrawer.adb.AdbUnavailableException
import com.appdrawer.adb.PairingService
import com.appdrawer.data.AppJson
import com.appdrawer.data.AppSettings
import com.appdrawer.data.AppVersion
import com.appdrawer.data.Catalog
import com.appdrawer.data.CatalogApp
import com.appdrawer.data.GitHubApi
import com.appdrawer.data.RepoConfig
import com.appdrawer.data.combineSources
import com.appdrawer.data.computeUpdates
import com.appdrawer.install.ApkInstaller
import com.appdrawer.install.InstallEvents
import com.appdrawer.work.AppLoader
import com.appdrawer.work.UpdateCheckWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    private val api = GitHubApi({ config })

    /** catalog.json from the catalog repo (apps uploaded from the phone). */
    private var sourceCatalog by mutableStateOf<Catalog?>(null)
    /** Apps found in the owner's repositories' releases. */
    private var discovered by mutableStateOf<List<CatalogApp>>(emptyList())
    var hidden by mutableStateOf(settings.hiddenApps); private set

    /** Everything the user sees: both sources joined by package name, minus hidden apps. */
    val catalog: Catalog? by derivedStateOf {
        if (sourceCatalog == null && discovered.isEmpty()) null else combineSources(sourceCatalog, discovered, hidden)
    }

    /** Hidden apps (package -> name), for the Settings list where they can be shown again. */
    val hiddenApps: List<Pair<String, String>> by derivedStateOf {
        val all = combineSources(sourceCatalog, discovered).apps.associateBy { it.packageName }
        hidden.map { it to (all[it]?.name ?: it) }.sortedBy { it.second.lowercase() }
    }

    /** e.g. "Found 6 apps in 14 repositories"; per-repo problems in [scanWarnings]. */
    var scanSummary by mutableStateOf<String?>(null); private set
    var scanWarnings by mutableStateOf<List<String>>(emptyList()); private set
    private var refreshJob: Job? = null

    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var installed by mutableStateOf<Map<String, Long>>(emptyMap()); private set
    val busy = mutableStateMapOf<String, Busy>()
    var message by mutableStateOf<String?>(null)
    var autoCheck by mutableStateOf(settings.autoCheck); private set

    var useAdb by mutableStateOf(settings.useAdb); private set
    var adbPaired by mutableStateOf(settings.adbPaired); private set
    var adbStatus by mutableStateOf<String?>(null); private set
    var adbBusy by mutableStateOf(false); private set

    var offlineInstalls by mutableStateOf(settings.offlineInstalls); private set
    /** The helper is running, so installs work without Wi-Fi. Null until checked. */
    var offlineReady by mutableStateOf<Boolean?>(null); private set

    var connectionResult by mutableStateOf<String?>(null); private set
    var testing by mutableStateOf(false); private set

    var picked by mutableStateOf<PickedApk?>(null); private set
    var pickError by mutableStateOf<String?>(null); private set
    var uploadStatus by mutableStateOf<UploadStatus?>(null); private set
    var uploadDone by mutableStateOf<String?>(null)

    val updates: List<Pair<CatalogApp, AppVersion>> get() = computeUpdates(catalog, installed)

    init {
        // Show the last known catalog instantly (works offline), then refresh from GitHub.
        sourceCatalog = AppLoader.cachedCatalog(ctx)
        discovered = AppLoader.cachedDiscovered(ctx)
        refreshInstalled()
        refresh()
        viewModelScope.launch { InstallEvents.results.collect { refreshInstalled() } }
        viewModelScope.launch {
            AdbEvents.pairing.collect { r ->
                adbPaired = r.success
                settings.adbPaired = r.success
                if (r.success) {
                    updateUseAdb(true)
                    testAdb()
                } else {
                    adbStatus = "Pairing failed: ${r.error ?: "wrong code?"}"
                }
            }
        }
    }

    // ---- catalog / installed state -----------------------------------------------------------

    fun refresh() {
        if (!config.isConfigured && !(config.scanRepos && config.owner.isNotBlank())) {
            error = "Set your GitHub account in Settings."
            return
        }
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            loading = true
            error = null
            try {
                val r = AppLoader.load(ctx, config, api)
                r.catalog?.let { sourceCatalog = it }
                r.discovered?.let { discovered = it }
                error = listOfNotNull(r.catalogError, r.scanError).joinToString("\n").ifEmpty { null }
                scanWarnings = r.repoErrors
                scanSummary = if (!config.scanRepos) null else if (r.discovered == null) null else {
                    val n = r.discovered.size
                    "Found $n app${if (n == 1) "" else "s"} in ${r.reposScanned} repositor${if (r.reposScanned == 1) "y" else "ies"}" +
                        if (r.repoErrors.isEmpty()) "" else " · ${r.repoErrors.size} couldn't be read"
                }
                refreshInstalled()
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
                if (installPlan() !in setOf(InstallRoute.Plan.ADB, InstallRoute.Plan.SYSTEM)) {
                    installInternal(app, version) // shows the reason once
                    break
                }
                if (!installInternal(app, version) && useAdb && !AdbInstaller.isConnected(ctx)) break
            }
        }
    }

    private suspend fun installInternal(app: CatalogApp, version: AppVersion): Boolean {
        val pkg = app.packageName
        when (installPlan()) {
            InstallRoute.Plan.ASK_ALLOW -> {
                message = "Allow App Drawer to install apps, then try again"
                ApkInstaller.openUnknownSourcesSettings(ctx)
                return false
            }
            InstallRoute.Plan.SETUP_ADB -> {
                message = POLICY_BLOCKED_MESSAGE
                return false
            }
            else -> Unit
        }
        if (busy.containsKey(pkg)) return false
        busy[pkg] = Busy("Starting…", 0f)
        val file = File(ctx.cacheDir, "apks/$pkg-${version.versionCode}.apk")
        return try {
            api.downloadAsset(version.repo, version.assetId, file) { p ->
                busy[pkg] = Busy("${(p * 100).toInt()}%", p)
            }
            if (version.sha256.isNotEmpty() && sha256(file) != version.sha256) {
                throw IllegalStateException("Downloaded file is corrupted (checksum mismatch)")
            }
            busy[pkg] = Busy("Installing…")
            val result = installWithPreferredMethod(app, file)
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

    /** Wireless ADB when enabled (silent); falls back to the system installer if ADB isn't reachable. */
    private suspend fun installWithPreferredMethod(app: CatalogApp, file: File): com.appdrawer.install.InstallResult {
        val pkg = app.packageName
        if (useAdb) {
            try {
                return AdbInstaller.install(ctx, file, pkg)
            } catch (e: AdbUnavailableException) {
                if (InstallRoute.afterAdbFailure(ApkInstaller.canInstall(ctx)) == InstallRoute.Plan.SHOW_ADB_ERROR) {
                    // The normal installer is not allowed (often a work-profile policy): say what to fix in Wireless ADB.
                    return com.appdrawer.install.InstallResult(pkg, false, "Wireless ADB: ${e.message}")
                }
                message = "Wireless ADB unavailable (${e.message}). Using the normal installer."
            }
        }
        return ApkInstaller.installAndAwait(ctx, file, pkg)
    }

    // ---- wireless ADB ------------------------------------------------------------------------

    val adbSupported get() = AdbManager.isSupported

    /** The normal installer is blocked by a work-profile or device policy (Wireless ADB still works). */
    val installBlockedByPolicy get() = InstallRoute.systemInstallBlockedByPolicy(ctx)
    val debuggingBlockedByPolicy get() = InstallRoute.debuggingBlockedByPolicy(ctx)

    fun installPlan() = InstallRoute.plan(useAdb, ApkInstaller.canInstall(ctx), installBlockedByPolicy)

    fun updateOfflineInstalls(enabled: Boolean) {
        offlineInstalls = enabled
        settings.offlineInstalls = enabled
        viewModelScope.launch {
            if (enabled) startOfflineHelper() else { OfflineInstaller.stop(ctx); offlineReady = false }
        }
    }

    /** On every return to the app: is the helper there? If Wireless debugging is already on, start it quietly. */
    fun checkOfflineHelper() {
        if (!useAdb || !offlineInstalls) return
        viewModelScope.launch {
            val ready = OfflineInstaller.isReady(ctx)
            if (ready || !AdbInstaller.onWifi(ctx) || !AdbInstaller.wirelessDebuggingOn(ctx)) offlineReady = ready
            else startOfflineHelper(quiet = true)
        }
    }

    fun turnOnOfflineHelper() {
        viewModelScope.launch { startOfflineHelper() }
    }

    private suspend fun startOfflineHelper(quiet: Boolean = false) {
        if (adbBusy) return
        adbBusy = true
        try {
            AdbInstaller.connect(ctx)
            offlineReady = OfflineInstaller.isReady(ctx)
            if (!quiet) message = if (offlineReady == true) "Installs now work without Wi-Fi too" else "The install helper didn't start"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            offlineReady = false
            if (!quiet) message = e.message ?: e.toString()
        } finally {
            adbBusy = false
        }
    }

    fun updateUseAdb(enabled: Boolean) {
        useAdb = enabled
        settings.useAdb = enabled
    }

    /**
     * Starts the pairing notification (where the 6-digit code is typed) and opens the Wireless debugging screen
     * (where the code is shown). Needs notifications to be allowed, otherwise the notification is invisible.
     */
    fun startPairing() {
        if (!androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()) {
            adbStatus = "Notifications are blocked for App Drawer. Allow them, then tap “Pair via notification” again."
            runCatching {
                ctx.startActivity(
                    android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return
        }
        try {
            PairingService.start(ctx)
        } catch (e: Exception) {
            adbStatus = "Couldn't start pairing: ${e.message ?: e}"
            return
        }
        adbStatus = "Tap “Pair device with pairing code”, then pull down the App Drawer notification and tap “Enter code”."
        if (!com.appdrawer.adb.AdbSettings.open(ctx)) {
            adbStatus = "Open Settings > Developer options > Wireless debugging > Pair device with pairing code, then use the notification."
        }
    }

    /** Pairing with an explicit port + code (e.g. when using split-screen). */
    fun pairManually(port: Int, code: String) {
        viewModelScope.launch {
            adbBusy = true
            try {
                AdbInstaller.pair(ctx, "127.0.0.1", port, code)
                adbPaired = true
                settings.adbPaired = true
                updateUseAdb(true)
                testAdb()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                adbStatus = "Pairing failed: ${e.message ?: e}"
            } finally {
                adbBusy = false
            }
        }
    }

    fun testAdb() {
        viewModelScope.launch {
            adbBusy = true
            adbStatus = "Connecting…"
            try {
                AdbInstaller.connect(ctx)
                offlineReady = OfflineInstaller.isReady(ctx)
                adbStatus = when {
                    offlineReady == true -> "Connected ✓ — installs are ready, also without Wi-Fi until the phone restarts."
                    offlineInstalls -> "Connected to Wireless debugging ✓ — but the helper for installs without Wi-Fi didn't start."
                    else -> "Connected to Wireless debugging ✓ — silent installs are ready."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AdbUnavailableException) {
                adbStatus = e.message
            } catch (e: Exception) {
                adbStatus = "Failed: ${e.message ?: e}"
            } finally {
                adbBusy = false
            }
        }
    }

    fun open(pkg: String) {
        if (!ApkInstaller.launch(ctx, pkg)) message = "This app has no launcher screen"
    }

    fun uninstall(pkg: String) = ApkInstaller.uninstall(ctx, pkg)

    // ---- settings ----------------------------------------------------------------------------

    fun saveConfig(newConfig: RepoConfig, refreshNow: Boolean = true) {
        val old = config
        settings.config = newConfig
        config = settings.config
        if (old.slug != config.slug) sourceCatalog = null
        if (!old.owner.equals(config.owner, ignoreCase = true) || !config.scanRepos) discovered = emptyList()
        if (refreshNow) refresh()
    }

    fun hideApp(pkg: String) {
        hidden = hidden + pkg
        settings.hiddenApps = hidden
    }

    fun unhideApp(pkg: String) {
        hidden = hidden - pkg
        settings.hiddenApps = hidden
        refreshInstalled()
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
            val bmp = ai.loadIcon(pm).toBitmap(192, 192)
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
                            .takeIf { it.versions.isNotEmpty() || it.repo.isNotEmpty() }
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
                // Only releases in the catalog repo are deleted; apps found in their own repos are never touched.
                app.versions.filter { it.repo.isEmpty() }.forEach { runCatching { api.deleteRelease(it.releaseId, it.tag) } }
                api.updateCatalog("Remove ${app.name}") { cat -> cat.copy(apps = cat.apps.filter { it.packageName != app.packageName }) }
                message = if (app.versions.any { it.repo.isNotEmpty() }) "Removed the uploaded versions of ${app.name}. Versions from ${app.repo} stay."
                else "Removed ${app.name} from the catalog"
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
                    val edit = { a: CatalogApp -> a.copy(name = name.trim().ifBlank { a.name }, description = description.trim(), category = category.trim().ifBlank { "Other" }) }
                    if (cat.apps.any { it.packageName == app.packageName }) {
                        cat.copy(apps = cat.apps.map { if (it.packageName == app.packageName) edit(it) else it })
                    } else {
                        // An app found in its own repo: store just the details; its versions keep coming from that repo.
                        cat.copy(apps = cat.apps + edit(CatalogApp(app.packageName, app.name, category = app.category, repo = app.repo)))
                    }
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

const val POLICY_BLOCKED_MESSAGE =
    "Your phone's work policy blocks the normal installer. Set up Wireless ADB in Settings: it installs without that permission."
