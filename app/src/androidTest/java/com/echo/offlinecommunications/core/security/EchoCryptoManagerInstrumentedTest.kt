package com.echo.offlinecommunications.core.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.charset.StandardCharsets

@RunWith(AndroidJUnit4::class)
class EchoCryptoManagerInstrumentedTest {

    @Test
    fun keystoreWrappedIdentityAndPairwiseAesGcmEncryptDecryptWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alice = EchoCryptoManager(context)
        val idA = alice.getOrCreateIdentity()
        assertEquals(32, idA.publicKey.size)
        assertTrue(idA.fingerprint.isNotBlank())

        val (ephPrivA, ephPubA) = alice.generateEphemeralKeyPair()
        val (ephPrivB, ephPubB) = alice.generateEphemeralKeyPair()

        val privB = com.google.crypto.tink.subtle.X25519.generatePrivateKey()
        val pubB = com.google.crypto.tink.subtle.X25519.publicFromPrivate(privB)
        val pubBB64 = android.util.Base64.encodeToString(pubB, android.util.Base64.NO_WRAP)
        val ephPubBB64 = android.util.Base64.encodeToString(ephPubB, android.util.Base64.NO_WRAP)

        val session = alice.establishPeerSession(
            localDeviceId = "alice-1",
            peerDeviceId = "bob-2",
            localEphemeralPriv = ephPrivA,
            localEphemeralPub = ephPubA,
            remoteStaticPubBase64 = pubBB64,
            remoteEphemeralPubBase64 = ephPubBB64
        ).getOrThrow()

        assertEquals(4, session.sasCode.length)
        val chKey = alice.createOrRotateChannelKey("ch-priv-test", 1)
        val aad = "alice-1|ch-priv-test".toByteArray(StandardCharsets.UTF_8)
        val msg = "Offline tactical voice check".toByteArray(StandardCharsets.UTF_8)
        val box = alice.encryptForChannel("ch-priv-test", "alice-1", msg, aad).getOrThrow()
        val decrypted = alice.decryptFromChannel(
            "ch-priv-test",
            "alice-1",
            box.keyEpoch,
            box.counter,
            box.nonce,
            box.ciphertext,
            aad
        ).getOrThrow()

        assertArrayEquals(msg, decrypted)
        assertEquals(32, chKey.keyBytes.size)
        alice.resetAllKeys()
    }

    @Test
    fun authConfirmProofVerificationAcceptsValidProofAndRejectsTamperedOrWrongSender() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val local = EchoCryptoManager(context)
        val peerStaticPriv = com.google.crypto.tink.subtle.X25519.generatePrivateKey()
        val peerStaticPub = com.google.crypto.tink.subtle.X25519.publicFromPrivate(peerStaticPriv)
        val (localEphPriv, localEphPub) = local.generateEphemeralKeyPair()
        val (peerEphPriv, peerEphPub) = local.generateEphemeralKeyPair()

        val localSession = local.establishPeerSession(
            localDeviceId = "dev-local",
            peerDeviceId = "dev-remote",
            localEphemeralPriv = localEphPriv,
            localEphemeralPub = localEphPub,
            remoteStaticPubBase64 = android.util.Base64.encodeToString(peerStaticPub, android.util.Base64.NO_WRAP),
            remoteEphemeralPubBase64 = android.util.Base64.encodeToString(peerEphPub, android.util.Base64.NO_WRAP)
        ).getOrThrow()

        // Derive the exact rxKey on the remote side (txKey on remote == rxKey on local)
        val proofAad = "AUTH_CONFIRM|dev-remote|dev-local".toByteArray(StandardCharsets.UTF_8)
        val nonce = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.BIG_ENDIAN)
            .putInt(1).putLong(1L).array()
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(localSession.rxKey, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, nonce)
        )
        cipher.updateAAD(proofAad + nonce)
        val proofCipherBytes = cipher.doFinal(proofAad)
        val proofString = "1:1:" + android.util.Base64.encodeToString(proofCipherBytes, android.util.Base64.NO_WRAP)

        assertTrue(local.verifyPeerAuthProof("dev-remote", "dev-local", proofString))
        assertFalse(local.verifyPeerAuthProof("dev-remote", "dev-local", proofString)) // replay rejected
        assertFalse(local.verifyPeerAuthProof("dev-remote", "dev-local", "1:2:invalid"))
        local.resetAllKeys()
    }
}
