package com.echo.offlinecommunications.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoProtocolTest {

    @Test
    fun `encode and decode control wire frame preserves type and payload`() {
        val payload = "ECHO-TEST-PAYLOAD".toByteArray()
        val encoded = EchoProtocol.encodeFrame(EchoProtocol.PacketType.TEXT_MESSAGE, payload)
        val decoded = EchoProtocol.decodeFrame(encoded)

        assertTrue(decoded.isSuccess)
        val frame = decoded.getOrThrow()
        assertEquals(EchoProtocol.PROTOCOL_VERSION, frame.version)
        assertEquals(EchoProtocol.PacketType.TEXT_MESSAGE, frame.type)
        assertArrayEquals(payload, frame.payload)
    }

    @Test
    fun `malformed frame with bad magic or truncated payload is rejected`() {
        val badMagic = byteArrayOf(0x00, 0x01, 0x01, 0x30, 0x00, 0x00, 0x00, 0x00)
        assertTrue(EchoProtocol.decodeFrame(badMagic).isFailure)

        val truncated = byteArrayOf(0x45, 0x43, 0x01, 0x30, 0x00, 0x00, 0x00, 0x10, 0x01, 0x02)
        assertTrue(EchoProtocol.decodeFrame(truncated).isFailure)

        val badVersion = byteArrayOf(0x45, 0x43, 0x7F, 0x30, 0x00, 0x00, 0x00, 0x00)
        assertTrue(EchoProtocol.decodeFrame(badVersion).isFailure)
    }

    @Test
    fun `compact binary audio packet round-trips accurately`() {
        val audioData = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val pkt = EchoProtocol.AudioPacket(
            codecCode = 0,
            sequenceNumber = 42L,
            timestampMs = 1_700_000_000_000L,
            channelId = "ch-open-1",
            senderId = "peer-abc123",
            isEncrypted = true,
            keyEpoch = 3,
            audioBytes = audioData
        )
        val bytes = EchoProtocol.encodeAudioPacket(pkt)
        val decoded = EchoProtocol.decodeAudioPacket(bytes).getOrThrow()

        assertEquals(pkt, decoded)
    }

    @Test
    fun `channel beacon codec encodes and decodes public, private, and plain aliases`() {
        val plain = ChannelBeaconCodec.encode("Echo-Alpha", null, false)
        assertEquals("Echo-Alpha", plain)
        val decodedPlain = ChannelBeaconCodec.decode(plain)
        assertEquals("Echo-Alpha", decodedPlain.peerAlias)
        assertEquals(null, decodedPlain.advertisedChannelName)
        assertEquals(false, decodedPlain.isPrivateProtected)

        val pub = ChannelBeaconCodec.encode("Echo|Alpha", "SQUAD-1", false)
        assertEquals("EchoAlpha|P:SQUAD-1", pub)
        val decodedPub = ChannelBeaconCodec.decode(pub)
        assertEquals("EchoAlpha", decodedPub.peerAlias)
        assertEquals("SQUAD-1", decodedPub.advertisedChannelName)
        assertEquals(false, decodedPub.isPrivateProtected)

        val priv = ChannelBeaconCodec.encode("Bravo", "OPS-SEC", true)
        assertEquals("Bravo|L:OPS-SEC", priv)
        val decodedPriv = ChannelBeaconCodec.decode(priv)
        assertEquals("Bravo", decodedPriv.peerAlias)
        assertEquals("OPS-SEC", decodedPriv.advertisedChannelName)
        assertEquals(true, decodedPriv.isPrivateProtected)
    }

    @Test
    fun `channel join request and decision payloads round-trip`() {
        val req = ChannelJoinRequestPayload(
            channelId = "ch-1234",
            channelName = "OPS",
            requesterDeviceId = "dev-2",
            requesterAlias = "Bravo",
            timestampMs = 123456L
        )
        val reqFrame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.CHANNEL_JOIN_REQUEST, ControlCodec.encode(req))
        val decodedReqWire = EchoProtocol.decodeFrame(reqFrame).getOrThrow()
        assertEquals(EchoProtocol.PacketType.CHANNEL_JOIN_REQUEST, decodedReqWire.type)
        assertEquals(req, ControlCodec.decode<ChannelJoinRequestPayload>(decodedReqWire.payload).getOrThrow())

        val dec = ChannelJoinDecisionPayload(
            channelId = "ch-1234",
            channelName = "OPS",
            ownerDeviceId = "dev-1",
            ownerAlias = "Alpha",
            requesterDeviceId = "dev-2",
            approved = true,
            reason = ""
        )
        val decFrame = EchoProtocol.encodeFrame(EchoProtocol.PacketType.CHANNEL_JOIN_DECISION, ControlCodec.encode(dec))
        val decodedDecWire = EchoProtocol.decodeFrame(decFrame).getOrThrow()
        assertEquals(EchoProtocol.PacketType.CHANNEL_JOIN_DECISION, decodedDecWire.type)
        assertEquals(dec, ControlCodec.decode<ChannelJoinDecisionPayload>(decodedDecWire.payload).getOrThrow())
    }
}
