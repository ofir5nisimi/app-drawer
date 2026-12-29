package com.appdrawer.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import com.appdrawer.data.AppSettings
import com.appdrawer.install.InstallResult
import com.appdrawer.install.InstallRoute
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Thrown when we can't reach the phone's own ADB daemon (so the caller may fall back to the normal installer). */
class AdbUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

object AdbInstaller {
    private const val CONNECT_TIMEOUT_MS = 10_000L

    /**
     * Connects to this phone's Wireless debugging daemon (found automatically via mDNS), and uses the chance to
     * start the helper that installs without Wi-Fi.
     */
    suspend fun connect(ctx: Context, startHelper: Boolean = true): Unit = withContext(Dispatchers.IO) {
        if (!AdbManager.isSupported) throw AdbUnavailableException("Wireless debugging needs Android 11 or newer")
        val manager = AdbManager.get(ctx)
        if (manager.isConnected) {
            if (startHelper) OfflineInstaller.start(ctx)
            return@withContext
        }
        if (!onWifi(ctx)) throw AdbUnavailableException(noWifiMessage(ctx))
        // Android turns Wireless debugging off after a Wi-Fi change or a restart. Once App Drawer holds
        // WRITE_SECURE_SETTINGS (granted to itself over ADB, below) it switches it back on by itself.
        if (!wirelessDebuggingOn(ctx) && canWriteSecureSettings(ctx)) {
            runCatching { Settings.Global.putInt(ctx.contentResolver, ADB_WIFI_ENABLED, 1) }
        }
        try {
            manager.connectTls(ctx, CONNECT_TIMEOUT_MS)
        } catch (e: AdbPairingRequiredException) {
            throw AdbUnavailableException("Not paired yet. Pair App Drawer in Settings > Wireless ADB.", e)
        } catch (e: InterruptedException) {
            throw AdbUnavailableException("Couldn't find Wireless debugging. Is it turned on, and are you on Wi-Fi?", e)
        } catch (e: IOException) {
            throw AdbUnavailableException(e.message ?: "Couldn't connect to Wireless debugging", e)
        }
        if (!manager.isConnected) throw AdbUnavailableException("Couldn't connect to Wireless debugging")
        grantSelfSecureSettings(ctx)
        if (startHelper) OfflineInstaller.start(ctx)
    }

    private fun noWifiMessage(ctx: Context) =
        if (AppSettings(ctx).offlineInstalls) "Connect to Wi-Fi once and open App Drawer. After that installs work without Wi-Fi, until the phone restarts."
        else "Wireless debugging needs Wi-Fi. Connect to Wi-Fi and try again."

    private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"

    fun wirelessDebuggingOn(ctx: Context) =
        runCatching { Settings.Global.getInt(ctx.contentResolver, ADB_WIFI_ENABLED, 0) == 1 }.getOrDefault(false)

    private fun canWriteSecureSettings(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun onWifi(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }.getOrDefault(true) // if we can't tell, just try

    /** The ADB shell may grant this development permission, so later Wireless debugging can be turned on without Settings. */
    private fun grantSelfSecureSettings(ctx: Context) {
        if (canWriteSecureSettings(ctx)) return
        runCatching {
            AdbManager.get(ctx).adbConnection?.open("shell:pm grant ${ctx.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
                ?.use { it.openInputStream().bufferedReader().readText() }
        }
    }

    fun isConnected(ctx: Context) = AdbManager.isSupported && AdbManager.get(ctx).isConnected

    fun disconnect(ctx: Context) {
        runCatching { AdbManager.get(ctx).disconnect() }
    }

    /**
     * Installs [apk] silently via `cmd package install` (the same thing `adb install` does), streaming the
     * file to the helper if it is running (no Wi-Fi needed), else over the ADB connection.
     * Throws [AdbUnavailableException] if the connection itself is the problem.
     */
    suspend fun install(ctx: Context, apk: File, pkg: String): InstallResult {
        if (AppSettings(ctx).offlineInstalls && OfflineInstaller.isReady(ctx)) {
            try {
                return result(pkg, OfflineInstaller.install(ctx, apk))
            } catch (_: IOException) {
                // The helper stopped in the middle: use Wireless debugging.
            }
        }
        try {
            connect(ctx)
            return runInstall(ctx, apk, pkg)
        } catch (e: AdbUnavailableException) {
            throw e
        } catch (e: IOException) {
            // The daemon may have restarted (Wi-Fi change etc.): reconnect once and retry.
            disconnect(ctx)
            connect(ctx)
            return runInstall(ctx, apk, pkg)
        }
    }

    private suspend fun runInstall(ctx: Context, apk: File, pkg: String): InstallResult = withContext(Dispatchers.IO) {
        val connection = AdbManager.get(ctx).adbConnection
            ?: throw AdbUnavailableException("Not connected to Wireless debugging")
        // -r replace, --user = only this profile, -S size = read the APK from stdin, -i = record App Drawer as the installer.
        val command = InstallRoute.adbInstallCommand(apk.length(), ctx.packageName, InstallRoute.myUserId())
        val output = try {
            connection.open(command).use { stream ->
                stream.openOutputStream().use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    out.flush()
                }
                stream.openInputStream().bufferedReader().readText()
            }
        } catch (e: AdbPairingRequiredException) {
            throw AdbUnavailableException("Not paired yet. Pair App Drawer in Settings > Wireless ADB.", e)
        }
        result(pkg, output)
    }

    private fun result(pkg: String, output: String) =
        if (output.contains("Success")) InstallResult(pkg, true)
        else InstallResult(pkg, false, com.appdrawer.install.explainInstallError(output.trim().lineSequence().lastOrNull { it.isNotBlank() } ?: "Install failed"))

    /** Pairs with the 6-digit code shown in Developer options > Wireless debugging > Pair device with pairing code. */
    suspend fun pair(ctx: Context, host: String, port: Int, code: String): Unit = withContext(Dispatchers.IO) {
        AdbManager.get(ctx).pair(host, port, code.trim())
        // Paired means the user wants silent installs: switch them on, so nobody has to find the toggle.
        AppSettings(ctx).apply { adbPaired = true; useAdb = true }
    }
}
