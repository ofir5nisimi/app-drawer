package com.appdrawer.adb

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What App Drawer and [InstallHelper] say to each other: one request per connection.
 * The helper can answer a ping, install one APK, or stop. It never runs a command it is given.
 *
 * They talk over 127.0.0.1, because SELinux doesn't let apps connect to a unix socket of the ADB shell. Every app on
 * the phone can reach that address, so each connection starts with both sides proving they know a secret key.
 */
object HelperProtocol {
    /** Raise only when the messages change: a helper of another version is stopped, and starting a new one needs Wi-Fi. */
    const val VERSION = 1
    const val SHELL_UID = 2000

    /** The helper takes the first free one; App Drawer tries them in order. */
    val PORTS = 47831..47835
    const val KEY_VARIABLE = "APPDRAWER_HELPER_KEY"
    private const val RANDOM_BYTES = 32

    private const val MAGIC = 0x41444831 // "ADH1"
    private const val PING = 1
    private const val INSTALL = 2
    private const val EXIT = 3

    fun newKey(): String = random().joinToString("") { "%02x".format(it) }

    /** App Drawer's half of the handshake. Throws unless the other side is really our helper. */
    fun greetHelper(input: InputStream, output: OutputStream, key: String, port: Int) {
        val mine = random()
        output.write(mine)
        output.flush()
        val data = DataInputStream(input)
        val theirs = ByteArray(RANDOM_BYTES).also(data::readFully)
        val proof = ByteArray(RANDOM_BYTES).also(data::readFully)
        if (!MessageDigest.isEqual(proof, proof("helper", key, port, mine, theirs))) throw IOException("Not our helper")
        output.write(proof("app", key, port, mine, theirs))
        output.flush()
    }

    /** The helper's half. False unless the caller is really App Drawer. */
    fun greetApp(input: InputStream, output: OutputStream, key: String, port: Int): Boolean {
        val data = DataInputStream(input)
        val theirs = ByteArray(RANDOM_BYTES).also(data::readFully)
        val mine = random()
        output.write(mine + proof("helper", key, port, theirs, mine))
        output.flush()
        val proof = ByteArray(RANDOM_BYTES).also(data::readFully)
        return MessageDigest.isEqual(proof, proof("app", key, port, theirs, mine))
    }

    /** The port is part of the proof, so an app listening on one port can't pass the talk on to the helper on another. */
    private fun proof(side: String, key: String, port: Int, appRandom: ByteArray, helperRandom: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
            update("$side:$port:".toByteArray())
            update(appRandom)
            doFinal(helperRandom)
        }

    private fun random() = ByteArray(RANDOM_BYTES).also { SecureRandom().nextBytes(it) }

    /**
     * setsid + no open streams: it keeps running after the ADB connection that started it closes. The sleep keeps the
     * shell there meanwhile: if the shell ends before setsid has detached the helper, Android kills both. The caller
     * closes the stream (which ends the sleep) as soon as the helper answers.
     * The key comes in as the first line of input, because the command itself is written to the system log.
     */
    fun startCommand(apkPath: String, appUid: Int, pkg: String): String {
        require(Regex("[a-zA-Z0-9_./~=+-]+").matches(apkPath)) { "Unexpected APK path" }
        return "exec:read -r $KEY_VARIABLE; export $KEY_VARIABLE; CLASSPATH='$apkPath' /system/bin/setsid /system/bin/app_process /system/bin " +
            "--nice-name=com.appdrawer.helper com.appdrawer.adb.InstallHelper $appUid $pkg </dev/null >/dev/null 2>&1 & sleep 30"
    }

    // ---- App Drawer's side ----

    fun writePing(out: OutputStream) = header(out, PING).flush()

    fun readPong(input: InputStream): Int = DataInputStream(input).readInt()

    fun writeInstall(out: OutputStream, size: Long, apk: InputStream) {
        val data = header(out, INSTALL)
        data.writeLong(size)
        apk.copyTo(data, 64 * 1024)
        data.flush()
    }

    fun readResult(input: InputStream): String = DataInputStream(input).readUTF()

    fun writeExit(out: OutputStream) = header(out, EXIT).flush()

    private fun header(out: OutputStream, request: Int) = DataOutputStream(out).apply {
        writeInt(MAGIC)
        writeByte(request)
    }

    // ---- the helper's side ----

    /** Handles one connection. Returns false when the helper should stop. */
    fun serve(input: InputStream, output: OutputStream, install: (Long, InputStream) -> String): Boolean {
        val data = DataInputStream(input)
        val reply = DataOutputStream(output)
        try {
            if (data.readInt() != MAGIC) return true
            when (data.readByte().toInt()) {
                PING -> reply.writeInt(VERSION)
                INSTALL -> {
                    val size = data.readLong()
                    val apk = Limited(data, size)
                    val answer = try {
                        install(size, apk)
                    } catch (e: Exception) {
                        "Failure: ${e.message ?: e}"
                    }
                    apk.drain() // Android may refuse early; App Drawer is still sending
                    reply.writeUTF(answer.takeLast(4000))
                }
                EXIT -> return false
            }
            reply.flush()
        } catch (_: EOFException) {
            // hung up
        }
        return true
    }

    /** The next [left] bytes of a stream. */
    private class Limited(source: InputStream, private var left: Long) : FilterInputStream(source) {
        override fun read(): Int {
            if (left <= 0) return -1
            return super.read().also { if (it >= 0) left-- else throw IOException("The APK was cut off") }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) return -1
            val n = `in`.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw IOException("The APK was cut off")
            left -= n
            return n
        }

        override fun available() = minOf(`in`.available().toLong(), left).toInt()
        override fun close() = Unit

        fun drain() {
            val buffer = ByteArray(64 * 1024)
            while (left > 0) if (read(buffer, 0, buffer.size) < 0) return
        }
    }
}
