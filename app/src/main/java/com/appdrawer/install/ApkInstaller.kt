package com.appdrawer.install

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class InstallResult(val packageName: String, val success: Boolean, val message: String? = null)

/** Bridges the PackageInstaller broadcast back to whoever is waiting for the result. */
object InstallEvents {
    private val _results = MutableSharedFlow<InstallResult>(extraBufferCapacity = 16)
    val results: SharedFlow<InstallResult> = _results.asSharedFlow()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<InstallResult>>()

    fun expect(pkg: String): CompletableDeferred<InstallResult> =
        CompletableDeferred<InstallResult>().also { waiters[pkg] = it }

    fun forget(pkg: String) {
        waiters.remove(pkg)
    }

    fun publish(result: InstallResult) {
        waiters.remove(result.packageName)?.complete(result)
        _results.tryEmit(result)
    }
}

object ApkInstaller {
    const val ACTION_RESULT = "com.appdrawer.INSTALL_RESULT"
    const val EXTRA_TARGET_PKG = "target_pkg"

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun openUnknownSourcesSettings(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    fun launch(ctx: Context, pkg: String): Boolean {
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }

    fun uninstall(ctx: Context, pkg: String) {
        ctx.startActivity(
            Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Installed versionCode per package (only for [packages]); missing = not installed. */
    fun installedVersions(ctx: Context, packages: Collection<String>): Map<String, Long> {
        val pm = ctx.packageManager
        val out = HashMap<String, Long>()
        for (p in packages) {
            runCatching { PackageInfoCompat.getLongVersionCode(pm.getPackageInfo(p, 0)) }
                .getOrNull()?.let { out[p] = it }
        }
        return out
    }

    /**
     * Streams [apk] into a PackageInstaller session and waits for the final result.
     * The system shows its confirm dialog (one tap); on Android 12+ updates of apps this app
     * originally installed can skip it.
     */
    suspend fun installAndAwait(ctx: Context, apk: File, pkg: String): InstallResult {
        val waiter = InstallEvents.expect(pkg)
        try {
            withContext(Dispatchers.IO) { commit(ctx, apk, pkg) }
        } catch (e: Exception) {
            InstallEvents.forget(pkg)
            return InstallResult(pkg, false, e.message ?: e.toString())
        }
        return withTimeoutOrNull(10 * 60 * 1000L) { waiter.await() }
            ?: InstallResult(pkg, false, "Timed out waiting for the system installer").also { InstallEvents.forget(pkg) }
    }

    private fun commit(ctx: Context, apk: File, pkg: String) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java)
                .setAction(ACTION_RESULT)
                .putExtra(EXTRA_TARGET_PKG, pkg)
            val pending = PendingIntent.getBroadcast(
                ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra(ApkInstaller.EXTRA_TARGET_PKG)
            ?: intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirm?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> InstallEvents.publish(InstallResult(pkg, true))
            PackageInstaller.STATUS_FAILURE_ABORTED ->
                InstallEvents.publish(InstallResult(pkg, false, "Installation cancelled"))
            else -> InstallEvents.publish(InstallResult(pkg, false, explainInstallError(message ?: "Installer error $status", status)))
        }
    }
}

/** Turns installer jargon into something actionable. Signature mismatch is the common case for self-built apps. */
fun explainInstallError(raw: String, status: Int = 0): String {
    val signature = raw.contains("UPDATE_INCOMPATIBLE") || raw.contains("signatures do not match", ignoreCase = true) ||
        raw.contains("INCONSISTENT_CERTIFICATES")
    return when {
        signature || status == PackageInstaller.STATUS_FAILURE_CONFLICT && raw.contains("signature", ignoreCase = true) ->
            "This version is signed with a different key than the installed app, so Android refuses the update. " +
                "Build it with the original signing key (or uninstall the app first — its data will be lost)."
        raw.contains("VERSION_DOWNGRADE") -> "The installed version is newer than this one (Android doesn't allow downgrades)."
        else -> raw
    }
}
