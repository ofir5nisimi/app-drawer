package com.appdrawer.install

import android.content.Context
import com.appdrawer.adb.AdbInstaller
import com.appdrawer.adb.AdbUnavailableException
import com.appdrawer.data.AppSettings
import java.io.File

/** Installs one APK the way the user chose. */
object PreferredInstaller {
    fun plan(ctx: Context) =
        InstallRoute.plan(AppSettings(ctx).useAdb, ApkInstaller.canInstall(ctx), InstallRoute.systemInstallBlockedByPolicy(ctx))

    /** Wireless ADB when enabled (silent); falls back to the system installer if ADB isn't reachable. */
    suspend fun install(ctx: Context, file: File, pkg: String, onNote: (String) -> Unit = {}): InstallResult {
        if (AppSettings(ctx).useAdb) {
            try {
                return AdbInstaller.install(ctx, file, pkg)
            } catch (e: AdbUnavailableException) {
                if (InstallRoute.afterAdbFailure(ApkInstaller.canInstall(ctx)) == InstallRoute.Plan.SHOW_ADB_ERROR) {
                    // The normal installer is not allowed (often a work-profile policy): say what to fix in Wireless ADB.
                    return InstallResult(pkg, false, "Wireless ADB: ${e.message}")
                }
                onNote("Wireless ADB unavailable (${e.message}). Using the normal installer.")
            }
        }
        return ApkInstaller.installAndAwait(ctx, file, pkg)
    }
}
