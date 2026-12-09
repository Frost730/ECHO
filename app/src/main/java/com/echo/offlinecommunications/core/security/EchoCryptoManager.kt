package com.echo.offlinecommunications.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic engine for ECHO using vetted primitives:
 * - X25519 (Google Tink) for static + ephemeral key agreement
 * - HKDF-SHA-256 (Google Tink) for directional key derivation and Short Authentication Strings (SAS)
 * - AES-256-GCM (Android JCA hardware-accelerated) with deterministic epoch||counter nonces and explicit AAD
 * - Android Keystore AES-256-GCM master key for wrapping the local X25519 static private key at rest
 * - Per-peer sliding ReplayWindow and automatic session key rotation triggers
 */
class EchoCryptoManager(private val context: Context) {

    data class IdentityKeyPair(
        val privateKey: ByteArray,
        val publicKey: ByteArray,
        val publicKeyBase64: String,
        val fingerprint: String
    )

    data class PeerSessionKeys(
        val peerDeviceId: String,
        val epoch: Int,
        val txKey: ByteArray,
        val rxKey: ByteArray,
        val sasCode: String,
        val txCounter: AtomicLong = AtomicLong(0L),
        val rxReplayWindow: ReplayWindow = ReplayWindow(),
        val createdAtMs: Long = System.currentTimeMillis(),
        val localEphemeralPriv: ByteArray,
        val localEphemeralPub: ByteArray,
        val remoteStaticPub: ByteArray
    )

    data class ChannelKeyState(
        val channelId: String,
        val epoch: Int,
        val keyBytes: ByteArray,
        val txCounter: AtomicLong = AtomicLong(0L),
        val senderReplayWindows: ConcurrentHashMap<String, ReplayWindow> = ConcurrentHashMap()
    )

    data class EncryptedBox(
        val keyEpoch: Int,
        val counter: Long,
        val nonce: ByteArray,
        val ciphertext: ByteArray
    )

    private val secureRandom = SecureRandom()
    private val peerSessions = ConcurrentHashMap<String, PeerSessionKeys>()
    private val channelKeys = ConcurrentHashMap<String, ChannelKeyState>()
    private val localIdentityLock = Any()
    @Volatile
    private var localIdentity: IdentityKeyPair? = null

    fun getOrCreateIdentity(): IdentityKeyPair {
        localIdentity?.let { return it }
        synchronized(localIdentityLock) {
            localIdentity?.let { return it }
            val prefs = context.getSharedPreferences(PREFS_CRYPTO, Context.MODE_PRIVATE)
            val wrappedB64 = prefs.getString(KEY_WRAPPED_PRIV, null)
            val ivB64 = prefs.getString(KEY_WRAPPED_IV, null)
            val pubB64 = prefs.getString(KEY_PUBLIC, null)

            if (wrappedB64 != null && ivB64 != null && pubB64 != null) {
                val restored = runCatching {
                    val priv = unwrapWithKeystore(
                        Base64.decode(wrappedB64, Base64.NO_WRAP),
                        Base64.decode(ivB64, Base64.NO_WRAP)
                    )
                    val pub = Base64.decode(pubB64, Base64.NO_WRAP)
                    IdentityKeyPair(
                        privateKey = priv,
                        publicKey = pub,
                        publicKeyBase64 = pubB64,
                        fingerprint = computeFingerprint(pub)
                    )
                }.getOrNull()
                if (restored != null) {
                    localIdentity = restored
                    return restored
                }
            }

            val priv = X25519.generatePrivateKey()
            val pub = X25519.publicFromPrivate(priv)
            val newPubB64 = Base64.encodeToString(pub, Base64.NO_WRAP)
            val (wrapped, iv) = wrapWithKeystore(priv)
            prefs.edit()
                .putString(KEY_WRAPPED_PRIV, Base64.encodeToString(wrapped, Base64.NO_WRAP))
                .putString(KEY_WRAPPED_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
                .putString(KEY_PUBLIC, newPubB64)
                .apply()

            return IdentityKeyPair(
                privateKey = priv,
                publicKey = pub,
                publicKeyBase64 = newPubB64,
                fingerprint = computeFingerprint(pub)
            ).also { localIdentity = it }
        }
    }

    fun generateEphemeralKeyPair(): Pair<ByteArray, ByteArray> {
        val priv = X25519.generatePrivateKey()
        val pub = X25519.publicFromPrivate(priv)
        return priv to pub
    }

    fun computeFingerprint(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return digest.take(6).joinToString(":") { "%02X".format(it) }
    }

    /**
     * Establishes a hybrid static+ephemeral X25519 session with directional HKDF-SHA-256 keys
     * and a deterministic 4-digit Short Authentication String (SAS).
     */
    fun establishPeerSession(
        localDeviceId: String,
        peerDeviceId: String,
        localEphemeralPriv: ByteArray,
        localEphemeralPub: ByteArray,
        remoteStaticPubBase64: String,
        remoteEphemeralPubBase64: String,
        epoch: Int = 1
    ): Result<PeerSessionKeys> = runCatching {
        val identity = getOrCreateIdentity()
        val remoteStaticPub = Base64.decode(remoteStaticPubBase64, Base64.NO_WRAP)
        val remoteEphemeralPub = Base64.decode(remoteEphemeralPubBase64, Base64.NO_WRAP)

        require(remoteStaticPub.size == 32 && remoteEphemeralPub.size == 32) {
            "Invalid X25519 public key length"
        }

        val staticShared = X25519.computeSharedSecret(identity.privateKey, remoteStaticPub)
        val ephShared = X25519.computeSharedSecret(localEphemeralPriv, remoteEphemeralPub)
        val ikm = staticShared + ephShared

        val (firstId, secondId) = if (localDeviceId <= peerDeviceId) {
            localDeviceId to peerDeviceId
        } else {
            peerDeviceId to localDeviceId
        }
        val salt = "$firstId|$secondId|epoch=$epoch".toByteArray(StandardCharsets.UTF_8)
        val keyMaterial = Hkdf.computeHkdf(
            "HMACSHA256",
            ikm,
            salt,
            "ECHO-SESSION-KEYS-V1".toByteArray(StandardCharsets.UTF_8),
            64
        )

        val keyFirstToSecond = keyMaterial.copyOfRange(0, 32)
        val keySecondToFirst = keyMaterial.copyOfRange(32, 64)
        val isLocalFirst = localDeviceId <= peerDeviceId
        val txKey = if (isLocalFirst) keyFirstToSecond else keySecondToFirst
        val rxKey = if (isLocalFirst) keySecondToFirst else keyFirstToSecond

        // Deterministic SAS derived from both static public keys (sorted lexicographically)
        val (firstPub, secondPub) = if (compareBytes(identity.publicKey, remoteStaticPub) <= 0) {
            identity.publicKey to remoteStaticPub
        } else {
            remoteStaticPub to identity.publicKey
        }
        val sasBytes = Hkdf.computeHkdf(
            "HMACSHA256",
            staticShared,
            firstPub + secondPub,
            "ECHO-SAS-V1".toByteArray(StandardCharsets.UTF_8),
            4
        )
        val sasInt = ByteBuffer.wrap(sasBytes).order(ByteOrder.BIG_ENDIAN).int and 0x7FFFFFFF
        val sasCode = "%04d".format(sasInt % 10000)

        val session = PeerSessionKeys(
            peerDeviceId = peerDeviceId,
            epoch = epoch,
            txKey = txKey,
            rxKey = rxKey,
            sasCode = sasCode,
            localEphemeralPriv = localEphemeralPriv,
            localEphemeralPub = localEphemeralPub,
            remoteStaticPub = remoteStaticPub
        )
        peerSessions[peerDeviceId] = session
        session
    }

    fun getPeerSession(peerDeviceId: String): PeerSessionKeys? = peerSessions[peerDeviceId]

    fun needsKeyRotation(peerDeviceId: String): Boolean {
        val s = peerSessions[peerDeviceId] ?: return false
        val ageMs = System.currentTimeMillis() - s.createdAtMs
        return s.txCounter.get() >= ROTATE_AFTER_PACKETS || ageMs >= ROTATE_AFTER_MS
    }

    fun rotatePeerSession(
        localDeviceId: String,
        peerDeviceId: String,
        newLocalEphPriv: ByteArray,
        newLocalEphPub: ByteArray,
        remoteNewEphPubBase64: String,
        newEpoch: Int
    ): Result<PeerSessionKeys> {
        val current = peerSessions[peerDeviceId]
            ?: return Result.failure(IllegalStateException("No existing session for $peerDeviceId"))
        val remoteStaticB64 = Base64.encodeToString(current.remoteStaticPub, Base64.NO_WRAP)
        return establishPeerSession(
            localDeviceId = localDeviceId,
            peerDeviceId = peerDeviceId,
            localEphemeralPriv = newLocalEphPriv,
            localEphemeralPub = newLocalEphPub,
            remoteStaticPubBase64 = remoteStaticB64,
            remoteEphemeralPubBase64 = remoteNewEphPubBase64,
            epoch = newEpoch
        )
    }

    fun encryptForPeer(
        peerDeviceId: String,
        plaintext: ByteArray,
        aadContext: ByteArray
    ): Result<EncryptedBox> = runCatching {
        val session = peerSessions[peerDeviceId]
            ?: error("No established E2EE session for peer $peerDeviceId")
        val counter = session.txCounter.incrementAndGet()
        val nonce = buildDeterministicNonce(session.epoch, counter)
        val aad = aadContext + nonce
        val ciphertext = aesGcmEncrypt(session.txKey, nonce, plaintext, aad)
        EncryptedBox(session.epoch, counter, nonce, ciphertext)
    }

    fun decryptFromPeer(
        peerDeviceId: String,
        keyEpoch: Int,
        counter: Long,
        nonce: ByteArray,
        ciphertext: ByteArray,
        aadContext: ByteArray
    ): Result<ByteArray> = runCatching {
        val session = peerSessions[peerDeviceId]
            ?: error("No established E2EE session for peer $peerDeviceId")
        require(keyEpoch == session.epoch) { "Epoch mismatch: expected ${session.epoch}, got $keyEpoch" }
        val expectedNonce = buildDeterministicNonce(keyEpoch, counter)
        require(nonce.contentEquals(expectedNonce)) { "Nonce mismatch" }
        require(session.rxReplayWindow.checkAndAccept(keyEpoch, counter)) {
            "Replay or out-of-window packet detected (epoch=$keyEpoch, counter=$counter)"
        }
        val aad = aadContext + nonce
        aesGcmDecrypt(session.rxKey, nonce, ciphertext, aad)
    }

    fun verifyPeerAuthProof(peerDeviceId: String, localDeviceId: String, proofString: String): Boolean {
        val parts = proofString.split(":")
        if (parts.size != 3) return false
        val epoch = parts[0].toIntOrNull() ?: return false
        val counter = parts[1].toLongOrNull() ?: return false
        val cipher = runCatching { Base64.decode(parts[2], Base64.NO_WRAP) }.getOrNull() ?: return false
        val expectedAad = "AUTH_CONFIRM|$peerDeviceId|$localDeviceId".toByteArray(StandardCharsets.UTF_8)
        val nonce = buildDeterministicNonce(epoch, counter)
        val plain = decryptFromPeer(peerDeviceId, epoch, counter, nonce, cipher, expectedAad).getOrNull() ?: return false
        return plain.contentEquals(expectedAad)
    }

    fun createOrRotateChannelKey(channelId: String, newEpoch: Int): ChannelKeyState {
        val key = ByteArray(32).also { secureRandom.nextBytes(it) }
        val state = ChannelKeyState(channelId = channelId, epoch = newEpoch, keyBytes = key)
        channelKeys[channelId] = state
        return state
    }

    fun installChannelKey(channelId: String, epoch: Int, keyBytes: ByteArray) {
        require(keyBytes.size == 32) { "Channel key must be 256 bits" }
        val existing = channelKeys[channelId]
        if (existing == null || epoch >= existing.epoch) {
            channelKeys[channelId] = ChannelKeyState(channelId = channelId, epoch = epoch, keyBytes = keyBytes.copyOf())
        }
    }

    fun hasChannelKey(channelId: String): Boolean = channelKeys.containsKey(channelId)

    fun getChannelKey(channelId: String): ChannelKeyState? = channelKeys[channelId]

    fun removeChannelKey(channelId: String) {
        channelKeys.remove(channelId)?.keyBytes?.fill(0)
    }

    fun encryptForChannel(
        channelId: String,
        senderDeviceId: String,
        plaintext: ByteArray,
        aadContext: ByteArray
    ): Result<EncryptedBox> = runCatching {
        val chKey = channelKeys[channelId]
            ?: error("Missing group channel key for $channelId")
        val counter = chKey.txCounter.incrementAndGet()
        val senderHash = senderShortHash(senderDeviceId)
        val nonce = buildGroupNonce(senderHash, counter)
        val aad = aadContext + nonce + intToBytes(chKey.epoch)
        val ciphertext = aesGcmEncrypt(chKey.keyBytes, nonce, plaintext, aad)
        EncryptedBox(chKey.epoch, counter, nonce, ciphertext)
    }

    fun decryptFromChannel(
        channelId: String,
        senderDeviceId: String,
        keyEpoch: Int,
        counter: Long,
        nonce: ByteArray,
        ciphertext: ByteArray,
        aadContext: ByteArray
    ): Result<ByteArray> = runCatching {
        val chKey = channelKeys[channelId]
            ?: error("Missing group channel key for $channelId")
        require(keyEpoch == chKey.epoch) { "Channel key epoch mismatch: expected ${chKey.epoch}, got $keyEpoch" }
        val expectedNonce = buildGroupNonce(senderShortHash(senderDeviceId), counter)
        require(nonce.contentEquals(expectedNonce)) { "Group nonce mismatch" }
        val replay = chKey.senderReplayWindows.computeIfAbsent(senderDeviceId) { ReplayWindow() }
        require(replay.checkAndAccept(keyEpoch, counter)) {
            "Replay detected in channel $channelId from $senderDeviceId"
        }
        val aad = aadContext + nonce + intToBytes(keyEpoch)
        aesGcmDecrypt(chKey.keyBytes, nonce, ciphertext, aad)
    }

    fun removePeerSession(peerDeviceId: String) {
        peerSessions.remove(peerDeviceId)?.let {
            it.txKey.fill(0)
            it.rxKey.fill(0)
            it.localEphemeralPriv.fill(0)
        }
    }

    fun resetAllKeys() {
        peerSessions.values.forEach {
            it.txKey.fill(0)
            it.rxKey.fill(0)
            it.localEphemeralPriv.fill(0)
        }
        peerSessions.clear()
        channelKeys.values.forEach { it.keyBytes.fill(0) }
        channelKeys.clear()
        synchronized(localIdentityLock) {
            localIdentity?.privateKey?.fill(0)
            localIdentity = null
            context.getSharedPreferences(PREFS_CRYPTO, Context.MODE_PRIVATE).edit().clear().apply()
            runCatching {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
                if (ks.containsAlias(KEYSTORE_ALIAS)) {
                    ks.deleteEntry(KEYSTORE_ALIAS)
                }
            }
        }
    }

    private fun wrapWithKeystore(rawPrivateKey: ByteArray): Pair<ByteArray, ByteArray> {
        val masterKey = getOrCreateKeystoreMasterKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, masterKey)
        val wrapped = cipher.doFinal(rawPrivateKey)
        return wrapped to cipher.iv
    }

    private fun unwrapWithKeystore(wrapped: ByteArray, iv: ByteArray): ByteArray {
        val masterKey = getOrCreateKeystoreMasterKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, masterKey, GCMParameterSpec(128, iv))
        return cipher.doFinal(wrapped)
    }

    private fun getOrCreateKeystoreMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun aesGcmEncrypt(
        key: ByteArray,
        nonce12: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(128, nonce12)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), spec)
        cipher.updateAAD(aad)
        return cipher.doFinal(plaintext)
    }

    private fun aesGcmDecrypt(
        key: ByteArray,
        nonce12: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val spec = GCMParameterSpec(128, nonce12)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), spec)
        cipher.updateAAD(aad)
        return cipher.doFinal(ciphertext)
    }

    private fun buildDeterministicNonce(epoch: Int, counter: Long): ByteArray {
        return ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(epoch)
            .putLong(counter)
            .array()
    }

    private fun buildGroupNonce(senderHash32: Int, counter: Long): ByteArray {
        return ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(senderHash32)
            .putLong(counter)
            .array()
    }

    private fun senderShortHash(senderId: String): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(senderId.toByteArray(StandardCharsets.UTF_8))
        return ByteBuffer.wrap(digest, 0, 4).order(ByteOrder.BIG_ENDIAN).int
    }

    private fun intToBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val len = minOf(a.size, b.size)
        for (i in 0 until len) {
            val cmp = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (cmp != 0) return cmp
        }
        return a.size - b.size
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "echo_identity_master_key_v1"
        private const val PREFS_CRYPTO = "echo_crypto_identity"
        private const val KEY_WRAPPED_PRIV = "wrapped_priv"
        private const val KEY_WRAPPED_IV = "wrapped_iv"
        private const val KEY_PUBLIC = "pub_key"
        private const val ROTATE_AFTER_PACKETS = 5000L
        private const val ROTATE_AFTER_MS = 15 * 60 * 1000L
    }
}
