package com.appdrawer.adb

import android.os.Process
import com.appdrawer.install.InstallRoute
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * A small process that installs APKs for App Drawer when there is no Wi-Fi.
 *
 * App Drawer starts it once over Wireless debugging. It runs as the ADB shell (so installs work exactly like
 * `adb install`), outside App Drawer's own process, until the phone restarts. Android stops it together with
 * its debugging service, which is why USB debugging has to stay on (see [OfflineInstaller.start]).
 */
object InstallHelper {
    @JvmStatic
    fun main(args: Array<String>) {
        if (Process.myUid() != HelperProtocol.SHELL_UID || args.size != 2) exitProcess(1)
        val appUid = args[0].toInt()
        val pkg = args[1]
        val key = System.getenv(HelperProtocol.KEY_VARIABLE).orEmpty()
        if (key.length < 64) exitProcess(1)
        val server = HelperProtocol.PORTS.firstNotNullOfOrNull { port ->
            runCatching { ServerSocket(port, 8, InetAddress.getByName("127.0.0.1")) }.getOrNull()
        } ?: exitProcess(1)
        thread(isDaemon = true) { exitWhenUninstalled(pkg, InstallRoute.userIdOf(appUid)) }
        while (true) {
            val client = runCatching { server.accept() }.getOrNull() ?: continue
            thread {
                val goOn = runCatching {
                    client.use {
                        it.soTimeout = 5_000 // nobody may keep a connection open without the key
                        val (input, output) = it.getInputStream() to it.getOutputStream()
                        if (!HelperProtocol.greetApp(input, output, key, server.localPort)) return@use true
                        it.soTimeout = 60_000
                        HelperProtocol.serve(input, output) { size, apk -> install(size, apk, pkg, appUid) }
                    }
                }.getOrDefault(true)
                if (!goOn) exitProcess(0)
            }
        }
    }

    private fun install(size: Long, apk: InputStream, pkg: String, appUid: Int): String {
        val process = ProcessBuilder(InstallRoute.installArgs(size, pkg, InstallRoute.userIdOf(appUid)))
            .redirectErrorStream(true).apply { environment().remove(HelperProtocol.KEY_VARIABLE) }.start()
        try {
            // If Android refuses early this breaks off; its answer below says why.
            runCatching { process.outputStream.use { apk.copyTo(it, 64 * 1024) } }
            val answer = process.inputStream.bufferedReader().readText()
            process.waitFor(5, TimeUnit.SECONDS)
            return answer.ifBlank { "Failure: Android gave no answer" }
        } finally {
            process.destroy()
        }
    }

    private fun exitWhenUninstalled(pkg: String, userId: Int) {
        while (true) {
            Thread.sleep(TimeUnit.HOURS.toMillis(1))
            val path = runCatching {
                ProcessBuilder("cmd", "package", "path", "--user", "$userId", pkg).redirectErrorStream(true).start()
                    .inputStream.bufferedReader().readText()
            }.getOrNull() ?: continue
            if (path.isBlank()) exitProcess(0)
        }
    }
}
