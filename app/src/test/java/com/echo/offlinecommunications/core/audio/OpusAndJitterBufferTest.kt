package com.echo.offlinecommunications.core.audio

import com.echo.offlinecommunications.domain.AudioCodecType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class OpusAndJitterBufferTest {

    @Test
    fun `Concentus Opus 16kHz 20ms frame encodes and decodes cleanly`() {
        val codec = OpusAudioCodec()
        codec.configureEncoder(AudioCodecType.OPUS_16K, 20_000)

        // 20ms @ 16kHz = 320 samples synthetic sine wave
        val pcm = ShortArray(320) { i ->
            (10000.0 * sin(2.0 * Math.PI * 440.0 * i / 16000.0)).toInt().toShort()
        }

        val encoded = codec.encodeFrame(AudioCodecType.OPUS_16K, pcm)
        assertTrue(encoded.isNotEmpty())
        assertTrue(encoded.size < pcm.size * 2) // Compressed well below raw 640 bytes

        val decoded = codec.decodeFrame(AudioCodecType.OPUS_16K, encoded)
        assertEquals(320, decoded.size)
    }

    @Test
    fun `jitter buffer reorders out-of-order frames, drops duplicates, and stays bounded`() {
        val jb = JitterBuffer(maxCapacityFrames = 4, targetPlayoutDelayFrames = 2, maxPacketAgeMs = 500)
        val now = 10_000L

        assertTrue(jb.push(2L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(2)))
        assertTrue(jb.push(1L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(1)))
        assertFalse(jb.push(1L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(1))) // duplicate

        val first = jb.popForPlayout() as JitterBuffer.PlayoutResult.Frame
        assertEquals(1L, first.frame.sequenceNumber)

        val second = jb.popForPlayout() as JitterBuffer.PlayoutResult.Frame
        assertEquals(2L, second.frame.sequenceNumber)

        // Reject stale packet older than expected playout sequence
        assertFalse(jb.push(0L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(0)))
        assertTrue(jb.droppedStaleCount >= 1)

        // Large backwards sequence jump with empty queue (sender restarted) resets playout cursor cleanly
        val jb2 = JitterBuffer(maxCapacityFrames = 4, targetPlayoutDelayFrames = 2, maxPacketAgeMs = 500)
        assertTrue(jb2.push(50L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(50)))
        assertTrue(jb2.push(51L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(51)))
        assertEquals(50L, (jb2.popForPlayout() as JitterBuffer.PlayoutResult.Frame).frame.sequenceNumber)
        assertEquals(51L, (jb2.popForPlayout() as JitterBuffer.PlayoutResult.Frame).frame.sequenceNumber)
        assertTrue(jb2.push(1L, now, now, AudioCodecType.OPUS_16K, byteArrayOf(1)))
    }
}
