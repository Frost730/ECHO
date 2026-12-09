package com.echo.offlinecommunications.core.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Versioned binary wire protocol for ECHO offline communications.
 *
 * Frame layout (Big Endian):
 * [0..1]   Magic bytes: 'E', 'C' (0x45, 0x43)
 * [2]      Protocol version: 0x01
 * [3]      PacketType code
 * [4..7]   Payload length (uint32, bounded <= MAX_PAYLOAD_BYTES)
 * [8..N]   Packet-specific header + payload
 *
 * Every packet carries strict bounds validation so malformed or oversized frames are rejected
 * immediately without allocating excessive memory.
 */
object EchoProtocol {
    const val MAGIC_0: Byte = 0x45 // 'E'
    const val MAGIC_1: Byte = 0x43 // 'C'
    const val PROTOCOL_VERSION: Byte = 0x01
    const val HEADER_SIZE = 8
    const val MAX_PAYLOAD_BYTES = 64 * 1024 // 64 KiB strict upper bound
    const val MAX_AUDIO_FRAME_BYTES = 4096
    const val MAX_TEXT_BYTES = 4096
    const val MAX_ALIAS_BYTES = 48

    enum class PacketType(val code: Byte) {
        HELLO(0x01),
        AUTH_CHALLENGE(0x02),
        AUTH_CONFIRM(0x03),
        PTT_REQUEST(0x10),
        PTT_GRANT(0x11),
        PTT_BUSY(0x12),
        PTT_RELEASE(0x13),
        AUDIO_FRAME(0x20),
        TEXT_MESSAGE(0x30),
        TEXT_ACK(0x31),
        CHANNEL_SYNC(0x40),
        CHANNEL_KEY_DIST(0x41),
        CHANNEL_JOIN_REQUEST(0x42),
        CHANNEL_JOIN_DECISION(0x43),
        SOS_ALERT(0x50),
        SOS_ACK(0x51),
        SOS_CANCEL(0x52),
        MESH_TOPOLOGY(0x60),
        MESH_ENVELOPE(0x61),
        PING(0x70),
        PONG(0x71),
        KEY_ROTATE(0x72),
        DISCONNECT(0x7F);

        companion object {
            private val map = entries.associateBy { it.code }
            fun fromCode(code: Byte): PacketType? = map[code]
        }
    }

    data class WireFrame(
        val version: Byte,
        val type: PacketType,
        val payload: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is WireFrame) return false
            return version == other.version && type == other.type && payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = version.toInt()
            result = 31 * result + type.hashCode()
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    fun encodeFrame(type: PacketType, payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PAYLOAD_BYTES) {
            "Payload size ${payload.size} exceeds max $MAX_PAYLOAD_BYTES"
        }
        val buffer = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(MAGIC_0)
        buffer.put(MAGIC_1)
        buffer.put(PROTOCOL_VERSION)
        buffer.put(type.code)
        buffer.putInt(payload.size)
        buffer.put(payload)
        return buffer.array()
    }

    fun decodeFrame(bytes: ByteArray): Result<WireFrame> {
        if (bytes.size < HEADER_SIZE) {
            return Result.failure(IllegalArgumentException("Frame too short: ${bytes.size}"))
        }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val m0 = buffer.get()
        val m1 = buffer.get()
        if (m0 != MAGIC_0 || m1 != MAGIC_1) {
            return Result.failure(IllegalArgumentException("Invalid magic bytes"))
        }
        val version = buffer.get()
        if (version != PROTOCOL_VERSION) {
            return Result.failure(IllegalArgumentException("Unsupported protocol version: $version"))
        }
        val typeCode = buffer.get()
        val type = PacketType.fromCode(typeCode)
            ?: return Result.failure(IllegalArgumentException("Unknown packet type: $typeCode"))
        val length = buffer.int
        if (length < 0 || length > MAX_PAYLOAD_BYTES) {
            return Result.failure(IllegalArgumentException("Invalid payload length: $length"))
        }
        if (bytes.size != HEADER_SIZE + length) {
            return Result.failure(
                IllegalArgumentException("Payload length mismatch: declared=$length actual=${bytes.size - HEADER_SIZE}")
            )
        }
        val payload = ByteArray(length)
        buffer.get(payload)
        return Result.success(WireFrame(version, type, payload))
    }

    /**
     * Compact binary audio packet format to minimize framing overhead on low-bandwidth links.
     * [0..1]   Codec code (0 = OPUS16, 1 = OPUS48, 2 = PCM16)
     * [2..5]   Sequence number (uint32)
     * [6..13]  Timestamp ms (int64)
     * [14..15] Channel ID length (uint16)
     * [16..17] Sender ID length (uint16)
     * [18]     Flags (bit 0 = encrypted)
     * [19..22] Key epoch (int32)
     * [23..26] Audio payload length (uint32)
     * followed by channelId bytes, senderId bytes, audio bytes.
     */
    data class AudioPacket(
        val codecCode: Byte,
        val sequenceNumber: Long,
        val timestampMs: Long,
        val channelId: String,
        val senderId: String,
        val isEncrypted: Boolean,
        val keyEpoch: Int,
        val audioBytes: ByteArray
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioPacket) return false
            return codecCode == other.codecCode &&
                sequenceNumber == other.sequenceNumber &&
                timestampMs == other.timestampMs &&
                channelId == other.channelId &&
                senderId == other.senderId &&
                isEncrypted == other.isEncrypted &&
                keyEpoch == other.keyEpoch &&
                audioBytes.contentEquals(other.audioBytes)
        }

        override fun hashCode(): Int {
            var result = codecCode.toInt()
            result = 31 * result + sequenceNumber.hashCode()
            result = 31 * result + timestampMs.hashCode()
            result = 31 * result + channelId.hashCode()
            result = 31 * result + senderId.hashCode()
            result = 31 * result + isEncrypted.hashCode()
            result = 31 * result + keyEpoch
            result = 31 * result + audioBytes.contentHashCode()
            return result
        }
    }

    fun encodeAudioPacket(packet: AudioPacket): ByteArray {
        val chBytes = packet.channelId.toByteArray(StandardCharsets.UTF_8)
        val senderBytes = packet.senderId.toByteArray(StandardCharsets.UTF_8)
        require(chBytes.size <= 128 && senderBytes.size <= 128)
        require(packet.audioBytes.size <= MAX_AUDIO_FRAME_BYTES)

        val total = 26 + chBytes.size + senderBytes.size + packet.audioBytes.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.put(packet.codecCode)
        buf.putInt(packet.sequenceNumber.toInt())
        buf.putLong(packet.timestampMs)
        buf.putShort(chBytes.size.toShort())
        buf.putShort(senderBytes.size.toShort())
        buf.put(if (packet.isEncrypted) 1.toByte() else 0.toByte())
        buf.putInt(packet.keyEpoch)
        buf.putInt(packet.audioBytes.size)
        buf.put(chBytes)
        buf.put(senderBytes)
        buf.put(packet.audioBytes)
        return buf.array()
    }

    fun decodeAudioPacket(payload: ByteArray): Result<AudioPacket> {
        if (payload.size < 26) {
            return Result.failure(IllegalArgumentException("Audio packet too small: ${payload.size}"))
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val codec = buf.get()
        val seq = buf.int.toLong() and 0xFFFFFFFFL
        val ts = buf.long
        val chLen = buf.short.toInt() and 0xFFFF
        val senderLen = buf.short.toInt() and 0xFFFF
        val flags = buf.get().toInt()
        val keyEpoch = buf.int
        val audioLen = buf.int

        if (chLen > 128 || senderLen > 128 || audioLen < 0 || audioLen > MAX_AUDIO_FRAME_BYTES) {
            return Result.failure(IllegalArgumentException("Audio packet bounds invalid"))
        }
        val expected = 26 + chLen + senderLen + audioLen
        if (payload.size != expected) {
            return Result.failure(IllegalArgumentException("Audio packet size mismatch"))
        }
        val chBytes = ByteArray(chLen).also { buf.get(it) }
        val senderBytes = ByteArray(senderLen).also { buf.get(it) }
        val audioBytes = ByteArray(audioLen).also { buf.get(it) }
        return Result.success(
            AudioPacket(
                codecCode = codec,
                sequenceNumber = seq,
                timestampMs = ts,
                channelId = String(chBytes, StandardCharsets.UTF_8),
                senderId = String(senderBytes, StandardCharsets.UTF_8),
                isEncrypted = (flags and 0x01) != 0,
                keyEpoch = keyEpoch,
                audioBytes = audioBytes
            )
        )
    }
}
