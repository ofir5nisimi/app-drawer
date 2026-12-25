package com.appdrawer.adb

import android.content.Context
import com.appdrawer.install.InstallResult
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Thrown when we can't reach the phone's own ADB daemon (so the caller may fall back to the normal installer). */
class AdbUnavailableException(message: String, cause: Throwable? = null) : Exception(message, cause)

object AdbInstaller {
    private const val CONNECT_TIMEOUT_MS = 10_000L

    /** Connects to this phone's Wireless debugging daemon (found automatically via mDNS). */
    suspend fun connect(ctx: Context): Unit = withContext(Dispatchers.IO) {
        if (!AdbManager.isSupported) throw AdbUnavailableException("Wireless debugging needs Android 11 or newer")
        val manager = AdbManager.get(ctx)
        if (manager.isConnected) return@withContext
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
    }

    fun isConnected(ctx: Context) = AdbManager.isSupported && AdbManager.get(ctx).isConnected

    fun disconnect(ctx: Context) {
        runCatching { AdbManager.get(ctx).disconnect() }
    }

    /**
     * Installs [apk] silently via `cmd package install` (the same thing `adb install` does), streaming the
     * file over the ADB connection. Throws [AdbUnavailableException] if the connection itself is the problem.
     */
    suspend fun install(ctx: Context, apk: File, pkg: String): InstallResult {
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
        // -r replace, -S size = read the APK from stdin, -i = record App Drawer as the installer.
        val command = "exec:cmd package install -r -S ${apk.length()} -i ${ctx.packageName}"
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
        if (output.contains("Success")) {
            InstallResult(pkg, true)
        } else {
            InstallResult(pkg, false, com.appdrawer.install.explainInstallError(output.trim().lineSequence().lastOrNull { it.isNotBlank() } ?: "Install failed"))
        }
    }

    /** Pairs with the 6-digit code shown in Developer options > Wireless debugging > Pair device with pairing code. */
    suspend fun pair(ctx: Context, host: String, port: Int, code: String): Unit = withContext(Dispatchers.IO) {
        AdbManager.get(ctx).pair(host, port, code.trim())
    }
}
