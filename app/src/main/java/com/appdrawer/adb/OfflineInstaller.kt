package com.appdrawer.adb

import android.content.Context
import android.os.Process
import android.provider.Settings
import com.appdrawer.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket

/** App Drawer's side of [InstallHelper]: installs without Wi-Fi, once the helper was started on Wi-Fi. */
object OfflineInstaller {
    suspend fun isReady(ctx: Context): Boolean = withContext(Dispatchers.IO) { version(ctx) == HelperProtocol.VERSION }

    /** Android's answer ("Success", or the failure). Throws [IOException] if the helper isn't there. */
    suspend fun install(ctx: Context, apk: File): String = withContext(Dispatchers.IO) {
        talk(ctx, INSTALL_TIMEOUT_MS) { socket ->
            apk.inputStream().use { HelperProtocol.writeInstall(socket.getOutputStream(), apk.length(), it) }
            HelperProtocol.readResult(socket.getInputStream())
        }
    }

    suspend fun stop(ctx: Context): Unit = withContext(Dispatchers.IO) {
        runCatching { talk(ctx, PING_TIMEOUT_MS) { HelperProtocol.writeExit(it.getOutputStream()) } }
    }

    /**
     * Starts the helper over a live Wireless debugging connection. USB debugging is switched on first: with both
     * kinds of debugging off, Android stops its debugging service and everything it started, the helper included.
     */
    suspend fun start(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        if (!AppSettings(ctx).offlineInstalls) return@withContext false
        when (version(ctx)) {
            HelperProtocol.VERSION -> if (keepDebuggingOn(ctx)) return@withContext true
            null -> keepDebuggingOn(ctx)
            else -> stop(ctx)
        }
        try {
            AdbInstaller.connect(ctx, startHelper = false) // turning USB debugging on can drop the connection
            val command = HelperProtocol.startCommand(ctx.applicationInfo.sourceDir, Process.myUid(), ctx.packageName)
            AdbManager.get(ctx).adbConnection?.open(command)?.use { stream ->
                stream.openOutputStream().apply { write("${key(ctx)}\n".toByteArray()); flush() }
                waitUntilReady(ctx)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // No helper this time; installs still work over Wi-Fi.
        }
        version(ctx) == HelperProtocol.VERSION
    }

    private suspend fun waitUntilReady(ctx: Context) {
        repeat(80) {
            if (version(ctx) == HelperProtocol.VERSION) return
            delay(250)
        }
    }

    private suspend fun keepDebuggingOn(ctx: Context): Boolean {
        if (Settings.Global.getInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1) return true
        val on = runCatching { Settings.Global.putInt(ctx.contentResolver, Settings.Global.ADB_ENABLED, 1) }.getOrDefault(false)
        if (on) delay(1500)
        return on
    }

    private fun version(ctx: Context): Int? = runCatching {
        talk(ctx, PING_TIMEOUT_MS) { HelperProtocol.writePing(it.getOutputStream()); HelperProtocol.readPong(it.getInputStream()) }
    }.getOrNull()

    @Synchronized
    private fun key(ctx: Context): String = AppSettings(ctx).run {
        helperKey.ifEmpty { HelperProtocol.newKey().also { helperKey = it } }
    }

    private fun <T> talk(ctx: Context, timeoutMs: Int, block: (Socket) -> T): T = connect(key(ctx)).use {
        it.soTimeout = timeoutMs
        block(it)
    }

    private fun connect(key: String): Socket {
        for (port in HelperProtocol.PORTS) {
            val socket = Socket(Proxy.NO_PROXY)
            try {
                socket.connect(InetSocketAddress("127.0.0.1", port), PING_TIMEOUT_MS)
                socket.soTimeout = PING_TIMEOUT_MS
                HelperProtocol.greetHelper(socket.getInputStream(), socket.getOutputStream(), key, port)
                return socket
            } catch (_: IOException) {
                socket.close() // nobody there, or somebody else
            }
        }
        throw IOException("The install helper isn't running")
    }

    private const val PING_TIMEOUT_MS = 2_000
    private const val INSTALL_TIMEOUT_MS = 5 * 60_000
}
