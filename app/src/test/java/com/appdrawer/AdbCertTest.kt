package com.appdrawer

import com.appdrawer.adb.AdbIdentity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.Signature
import java.security.interfaces.RSAPublicKey

/** App Drawer's own Wireless ADB identity, as AdbManager creates and re-loads it. */
class AdbCertTest {
    @get:Rule val tmp = TemporaryFolder()

    /**
     * Regression: right after a fresh install pairing failed with "RSAKey.getModulus() on a null object".
     * BouncyCastle's own certificate object looks its RSA code up by name, and the shrinker removes that code
     * from the release APK. Only after the app was reopened (certificate read back from its file) did it work.
     * Unit tests are not shrunk, so check the cause: the identity must never hold a BouncyCastle object.
     */
    @Test fun publicKeyIsThereOnTheVeryFirstRun() {
        val identity = AdbIdentity.loadOrCreate(tmp.root)
        val type = identity.certificate.javaClass.name
        assertFalse("certificate is a $type", type.startsWith("org.bouncycastle"))
        val key = identity.certificate.publicKey
        assertTrue("public key is $key", key is RSAPublicKey)
        assertEquals(2048, (key as RSAPublicKey).modulus.bitLength())
        identity.certificate.verify(key)
        val signature = Signature.getInstance("SHA256withRSA").run { initSign(identity.privateKey); update(1); sign() }
        assertTrue(Signature.getInstance("SHA256withRSA").run { initVerify(key); update(1); verify(signature) })
    }

    @Test fun theSameIdentityIsLoadedNextTimeSoThePhoneStaysPaired() {
        val first = AdbIdentity.loadOrCreate(tmp.root)
        val second = AdbIdentity.loadOrCreate(tmp.root)
        assertArrayEquals(first.privateKey.encoded, second.privateKey.encoded)
        assertArrayEquals(first.certificate.encoded, second.certificate.encoded)
    }
}
