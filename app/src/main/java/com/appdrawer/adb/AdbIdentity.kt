package com.appdrawer.adb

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

/** The RSA key + self-signed certificate the phone remembers App Drawer by, once paired. */
class AdbIdentity private constructor(val privateKey: PrivateKey, val certificate: Certificate) {
    companion object {
        /** Reads the identity from [dir], or creates and saves a new one there. */
        fun loadOrCreate(dir: File): AdbIdentity {
            val keyFile = File(dir, "adb_key.pk8")
            val certFile = File(dir, "adb_cert.der")
            if (keyFile.exists() && certFile.exists()) {
                runCatching { return parse(keyFile.readBytes(), certFile.readBytes()) }
            }
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            val subject = X500Principal("CN=App Drawer")
            val day = 24 * 3600 * 1000L
            @Suppress("DEPRECATION")
            val cert = X509V3CertificateGenerator().apply {
                setSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
                setIssuerDN(subject)
                setSubjectDN(subject)
                setNotBefore(Date(System.currentTimeMillis() - day))
                setNotAfter(Date(System.currentTimeMillis() + 25 * 365 * day))
                setPublicKey(pair.public)
                setSignatureAlgorithm("SHA256withRSA")
            }.generate(pair.private)
            keyFile.writeBytes(pair.private.encoded)
            certFile.writeBytes(cert.encoded)
            // Read it back instead of using the BouncyCastle object, whose getPublicKey() is null here.
            return parse(pair.private.encoded, cert.encoded)
        }

        private fun parse(key: ByteArray, cert: ByteArray) = AdbIdentity(
            KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(key)),
            CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()),
        )
    }
}
