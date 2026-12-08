package com.appdrawer

import org.bouncycastle.x509.X509V3CertificateGenerator
import org.junit.Assert.assertEquals
import org.junit.Test
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.security.auth.x500.X500Principal

/** Mirrors how AdbManager creates and re-loads its identity, so a regression shows up without a phone. */
class AdbCertTest {
    @Test fun generatesSelfSignedCertAndRoundTripsKeyMaterial() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
        val subject = X500Principal("CN=App Drawer")
        @Suppress("DEPRECATION")
        val cert = X509V3CertificateGenerator().apply {
            setSerialNumber(BigInteger.valueOf(System.currentTimeMillis()))
            setIssuerDN(subject)
            setSubjectDN(subject)
            setNotBefore(Date(System.currentTimeMillis() - 86_400_000L))
            setNotAfter(Date(System.currentTimeMillis() + 25 * 365 * 86_400_000L))
            setPublicKey(pair.public)
            setSignatureAlgorithm("SHA256withRSA")
        }.generate(pair.private)
        cert.verify(pair.public)

        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pair.private.encoded))
        val loaded = CertificateFactory.getInstance("X.509").generateCertificate(cert.encoded.inputStream())
        assertEquals(pair.private, key)
        assertEquals(cert, loaded)
    }
}
