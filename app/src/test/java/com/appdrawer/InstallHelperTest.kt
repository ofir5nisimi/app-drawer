package com.appdrawer

import com.appdrawer.adb.HelperProtocol
import com.appdrawer.install.InstallRoute
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** The conversation between App Drawer and its install helper (the part that installs without Wi-Fi). */
class InstallHelperTest {
    private val apk = ByteArray(300_000) { (it * 31).toByte() }

    private fun talk(request: ByteArray, install: (Long, InputStream) -> String = { _, _ -> error("not asked to install") }): Pair<Boolean, DataInputStream> {
        val reply = ByteArrayOutputStream()
        val goOn = HelperProtocol.serve(ByteArrayInputStream(request), reply, install)
        return goOn to DataInputStream(ByteArrayInputStream(reply.toByteArray()))
    }

    private fun request(write: (DataOutputStream) -> Unit) = ByteArrayOutputStream().also { write(DataOutputStream(it)) }.toByteArray()

    @Test fun pingAnswersWithTheVersion() {
        val (goOn, reply) = talk(request { HelperProtocol.writePing(it) })
        assertTrue(goOn)
        assertEquals(HelperProtocol.VERSION, HelperProtocol.readPong(reply))
    }

    @Test fun installPassesTheWholeApkAndReturnsAndroidsAnswer() {
        var got = ByteArray(0)
        var size = 0L
        val (goOn, reply) = talk(request { HelperProtocol.writeInstall(it, apk.size.toLong(), apk.inputStream()) }) { s, input ->
            size = s; got = input.readBytes(); "Success\n"
        }
        assertTrue(goOn)
        assertEquals(apk.size.toLong(), size)
        assertArrayEquals(apk, got)
        assertEquals("Success\n", HelperProtocol.readResult(reply))
    }

    /** Android can refuse before reading the whole file; the rest must still be read or the app would hang or crash. */
    @Test fun anEarlyRefusalStillReachesTheApp() {
        val input = ByteArrayInputStream(request { HelperProtocol.writeInstall(it, apk.size.toLong(), apk.inputStream()) })
        val out = ByteArrayOutputStream()
        HelperProtocol.serve(input, out) { _, _ -> "Failure [INSTALL_FAILED_VERSION_DOWNGRADE]" }
        assertEquals(0, input.available())
        assertEquals("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]", HelperProtocol.readResult(DataInputStream(out.toByteArray().inputStream())))
    }

    @Test fun aCrashWhileInstallingIsReportedAndTheHelperGoesOn() {
        val (goOn, reply) = talk(request { HelperProtocol.writeInstall(it, 3, byteArrayOf(1, 2, 3).inputStream()) }) { _, _ -> throw IOException("no space") }
        assertTrue(goOn)
        assertTrue(HelperProtocol.readResult(reply).contains("no space"))
    }

    @Test fun exitStopsItAndUnknownRequestsAreIgnored() {
        assertFalse(talk(request { HelperProtocol.writeExit(it) }).first)
        assertTrue(talk(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)).first)
        assertTrue(talk(ByteArray(0)).first)
    }

    /** Runs both halves of the handshake over a real socket: (App Drawer trusts the helper, the helper trusts App Drawer). */
    private fun handshake(appKey: String, helperKey: String, helperThinksPort: (Int) -> Int = { it }): Pair<Boolean, Boolean> {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            var helperTrusts = false
            val helper = thread {
                server.accept().use {
                    helperTrusts = runCatching {
                        HelperProtocol.greetApp(it.getInputStream(), it.getOutputStream(), helperKey, helperThinksPort(server.localPort))
                    }.getOrDefault(false)
                }
            }
            val appTrusts = Socket("127.0.0.1", server.localPort).use {
                it.soTimeout = 5000
                runCatching { HelperProtocol.greetHelper(it.getInputStream(), it.getOutputStream(), appKey, server.localPort) }.isSuccess
            }
            helper.join()
            return appTrusts to helperTrusts
        }
    }

    @Test fun onlyTheRightKeyOpensTheHelper() {
        val key = HelperProtocol.newKey()
        assertEquals(64, key.length)
        assertEquals(true to true, handshake(key, key))
        assertEquals(false to false, handshake(HelperProtocol.newKey(), key))
        assertEquals("passed on from another port", false to false, handshake(key, key) { it + 1 })
    }

    /** Another app that skips checking the helper still can't get in without the key. */
    @Test fun aCallerWithoutTheKeyIsRefused() {
        val refused = !HelperProtocol.greetApp(ByteArray(64).inputStream(), ByteArrayOutputStream(), HelperProtocol.newKey(), 1)
        assertTrue(refused)
    }

    @Test fun bothRoutesInstallTheSameWay() {
        val args = InstallRoute.installArgs(1234, "com.appdrawer", 0)
        assertEquals(listOf("cmd", "package", "install", "-r", "--user", "0", "-S", "1234", "-i", "com.appdrawer"), args)
        assertEquals("exec:" + args.joinToString(" "), InstallRoute.adbInstallCommand(1234, "com.appdrawer", 0))
    }

    @Test fun startCommandSurvivesTheAdbConnectionClosing() {
        val cmd = HelperProtocol.startCommand("/data/app/~~aB3==/com.appdrawer-x_Y-==/base.apk", 10123, "com.appdrawer")
        assertTrue(cmd, cmd.startsWith("exec:read -r APPDRAWER_HELPER_KEY; export APPDRAWER_HELPER_KEY; CLASSPATH='/data/app/~~aB3==/com.appdrawer-x_Y-==/base.apk' /system/bin/setsid /system/bin/app_process "))
        // Regression: when the shell ended right after "&", Android sometimes killed the helper before setsid had detached it.
        assertTrue(cmd, cmd.endsWith(" com.appdrawer.adb.InstallHelper 10123 com.appdrawer </dev/null >/dev/null 2>&1 & sleep 30"))
    }
}
