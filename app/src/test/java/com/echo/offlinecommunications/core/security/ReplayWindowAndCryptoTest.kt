package com.echo.offlinecommunications.core.security

import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class ReplayWindowAndCryptoTest {

    @Test
    fun `replay window accepts in-order and bounded out-of-order packets while rejecting duplicates`() {
        val rw = ReplayWindow()
        assertTrue(rw.checkAndAccept(1, 1L))
        assertTrue(rw.checkAndAccept(1, 3L))
        assertTrue(rw.checkAndAccept(1, 2L)) // out-of-order within window
        assertFalse(rw.checkAndAccept(1, 2L)) // duplicate rejected
        assertFalse(rw.checkAndAccept(1, 1L)) // duplicate rejected

        assertTrue(rw.checkAndAccept(1, 100L))
        assertFalse(rw.checkAndAccept(1, 10L)) // too old (> 64 behind)
        assertFalse(rw.checkAndAccept(0, 200L)) // stale epoch rejected
        assertTrue(rw.checkAndAccept(2, 0L)) // new epoch accepted
    }

    @Test
    fun `X25519 static plus ephemeral HKDF derives identical directional keys and SAS on both peers`() {
        val aStaticPriv = X25519.generatePrivateKey()
        val aStaticPub = X25519.publicFromPrivate(aStaticPriv)
        val aEphPriv = X25519.generatePrivateKey()
        val aEphPub = X25519.publicFromPrivate(aEphPriv)

        val bStaticPriv = X25519.generatePrivateKey()
        val bStaticPub = X25519.publicFromPrivate(bStaticPriv)
        val bEphPriv = X25519.generatePrivateKey()
        val bEphPub = X25519.publicFromPrivate(bEphPriv)

        val ikmA = X25519.computeSharedSecret(aStaticPriv, bStaticPub) +
            X25519.computeSharedSecret(aEphPriv, bEphPub)
        val ikmB = X25519.computeSharedSecret(bStaticPriv, aStaticPub) +
            X25519.computeSharedSecret(bEphPriv, aEphPub)

        val salt = "peerA|peerB|epoch=1".toByteArray(StandardCharsets.UTF_8)
        val info = "ECHO-SESSION-KEYS-V1".toByteArray(StandardCharsets.UTF_8)

        val keysA = Hkdf.computeHkdf("HMACSHA256", ikmA, salt, info, 64)
        val keysB = Hkdf.computeHkdf("HMACSHA256", ikmB, salt, info, 64)

        assertTrue(keysA.contentEquals(keysB))

        val sasA = ByteBuffer.wrap(
            Hkdf.computeHkdf("HMACSHA256", ikmA, salt, "ECHO-SAS-V1".toByteArray(), 4)
        ).order(ByteOrder.BIG_ENDIAN).int and 0x7FFFFFFF
        val sasB = ByteBuffer.wrap(
            Hkdf.computeHkdf("HMACSHA256", ikmB, salt, "ECHO-SAS-V1".toByteArray(), 4)
        ).order(ByteOrder.BIG_ENDIAN).int and 0x7FFFFFFF

        assertEquals(sasA % 10000, sasB % 10000)
    }
}
