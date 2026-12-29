package com.appdrawer.adb

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.security.PrivateKey
import java.security.cert.Certificate

/**
 * Our Wireless debugging client. Its identity ([AdbIdentity]) is generated once and kept in app-private
 * storage. The phone remembers it after you pair once with the 6-digit code.
 */
class AdbManager private constructor(appContext: Context) : AbsAdbConnectionManager() {
    private val identity = AdbIdentity.loadOrCreate(appContext.filesDir)

    init {
        setApi(Build.VERSION.SDK_INT)
    }

    override fun getPrivateKey(): PrivateKey = identity.privateKey
    override fun getCertificate(): Certificate = identity.certificate
    override fun getDeviceName(): String = "App Drawer"

    companion object {
        /** Wireless debugging (pairing + mDNS discovery) only exists on Android 11+. */
        val isSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        @Volatile private var instance: AdbManager? = null

        fun get(context: Context): AdbManager =
            instance ?: synchronized(this) {
                instance ?: AdbManager(context.applicationContext).also { instance = it }
            }
    }
}
