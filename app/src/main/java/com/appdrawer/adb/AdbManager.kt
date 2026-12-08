package com.appdrawer.adb

import android.content.Context
import android.os.Build
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import org.bouncycastle.x509.X509V3CertificateGenerator
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/**
 * Our identity for Wireless debugging: an RSA key + self-signed certificate generated once and kept
 * in app-private storage. The phone remembers it after you pair once with the 6-digit code.
 */
class AdbManager private constructor(appContext: Context) : AbsAdbConnectionManager() {
    private val privateKey: PrivateKey
    private val certificate: Certificate

    init {
        setApi(Build.VERSION.SDK_INT)
        val keyFile = File(appContext.filesDir, "adb_key.pk8")
        val certFile = File(appContext.filesDir, "adb_cert.der")
        var key: PrivateKey? = null
        var cert: Certificate? = null
        if (keyFile.exists() && certFile.exists()) {
            runCatching {
                key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                cert = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            }
        }
        if (key == null || cert == null) {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            val subject = X500Principal("CN=App Drawer")
            val generator = X509V3CertificateGenerator().apply {
                setSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                setIssuerDN(subject)
                setSubjectDN(subject)
                setNotBefore(Date(System.currentTimeMillis() - 24 * 3600 * 1000L))
                setNotAfter(Date(System.currentTimeMillis() + 25 * 365 * 24 * 3600 * 1000L))
                setPublicKey(pair.public)
                setSignatureAlgorithm("SHA256withRSA")
            }
            key = pair.private
            @Suppress("DEPRECATION")
            cert = generator.generate(pair.private)
            keyFile.writeBytes(key!!.encoded)
            certFile.writeBytes(cert!!.encoded)
        }
        privateKey = key!!
        certificate = cert!!
    }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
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
