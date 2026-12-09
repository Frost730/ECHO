package com.echo.offlinecommunications.core.audio

import android.media.MediaCodecList
import android.media.MediaFormat
import com.echo.offlinecommunications.domain.AudioCodecType
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusDecoder
import io.github.jaredmdobson.concentus.OpusEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real-time voice codec supporting RFC 6716 Opus (via Concentus) at 16 kHz and 48 kHz (20 ms frames)
 * with adaptive bitrate (12-32 kbps) and in-band FEC, plus 16-bit PCM fallback.
 * Also probes hardware/platform MediaCodec audio/opus availability for diagnostics.
 */
class OpusAudioCodec {

    private var encoder: OpusEncoder? = null
    private var decoder: OpusDecoder? = null
    private var activeEncoderType: AudioCodecType? = null
    private var activeDecoderType: AudioCodecType? = null
    private var configuredBitrateBps: Int = 20_000

    fun isPlatformMediaCodecOpusAvailable(): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any {
                    it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, ignoreCase = true)
                }
            }
        }.getOrDefault(false)
    }

    @Synchronized
    fun configureEncoder(codecType: AudioCodecType, bitrateBps: Int) {
        configuredBitrateBps = bitrateBps.coerceIn(8_000, 48_000)
        if (codecType == AudioCodecType.PCM_16K) {
            encoder = null
            activeEncoderType = codecType
            return
        }
        val sampleRate = sampleRateFor(codecType)
        if (encoder == null || activeEncoderType != codecType) {
            encoder = OpusEncoder(sampleRate, 1, OpusApplication.OPUS_APPLICATION_VOIP).apply {
                bitrate = configuredBitrateBps
                complexity = 5
                useInbandFEC = true
                packetLossPercent = 10
                useVBR = true
            }
            activeEncoderType = codecType
        } else {
            encoder?.bitrate = configuredBitrateBps
        }
    }

    @Synchronized
    fun encodeFrame(codecType: AudioCodecType, pcmSamples: ShortArray): ByteArray {
        if (codecType == AudioCodecType.PCM_16K) {
            val out = ByteArray(pcmSamples.size * 2)
            ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcmSamples)
            return out
        }
        if (encoder == null || activeEncoderType != codecType) {
            configureEncoder(codecType, configuredBitrateBps)
        }
        val enc = encoder ?: error("Opus encoder not initialized")
        val outBuf = ByteArray(MAX_ENCODED_FRAME_BYTES)
        val encodedLen = enc.encode(pcmSamples, 0, pcmSamples.size, outBuf, 0, outBuf.size)
        return outBuf.copyOf(encodedLen)
    }

    @Synchronized
    fun decodeFrame(codecType: AudioCodecType, encodedBytes: ByteArray): ShortArray {
        val frameSamples = frameSamplesFor(codecType)
        if (codecType == AudioCodecType.PCM_16K) {
            val count = encodedBytes.size / 2
            val out = ShortArray(count)
            ByteBuffer.wrap(encodedBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
            return out
        }
        val dec = ensureDecoder(codecType)
        val outPcm = ShortArray(frameSamples)
        val decodedCount = dec.decode(encodedBytes, 0, encodedBytes.size, outPcm, 0, frameSamples, false)
        return if (decodedCount == frameSamples) outPcm else outPcm.copyOf(decodedCount.coerceAtLeast(0))
    }

    @Synchronized
    fun decodePacketLossConcealment(codecType: AudioCodecType): ShortArray {
        val frameSamples = frameSamplesFor(codecType)
        if (codecType == AudioCodecType.PCM_16K) {
            return ShortArray(frameSamples)
        }
        val dec = ensureDecoder(codecType)
        val outPcm = ShortArray(frameSamples)
        dec.decode(null, 0, 0, outPcm, 0, frameSamples, false)
        return outPcm
    }

    fun negotiateBestCodec(remoteSupported: List<String>, preferredSampleRate: Int): AudioCodecType {
        val remoteSet = remoteSupported.toSet()
        return when {
            preferredSampleRate == 48000 && remoteSet.contains(AudioCodecType.OPUS_48K.wireName) ->
                AudioCodecType.OPUS_48K
            remoteSet.contains(AudioCodecType.OPUS_16K.wireName) ->
                AudioCodecType.OPUS_16K
            remoteSet.contains(AudioCodecType.OPUS_48K.wireName) ->
                AudioCodecType.OPUS_48K
            else -> AudioCodecType.PCM_16K
        }
    }

    private fun ensureDecoder(codecType: AudioCodecType): OpusDecoder {
        val rate = sampleRateFor(codecType)
        if (decoder == null || activeDecoderType != codecType) {
            decoder = OpusDecoder(rate, 1)
            activeDecoderType = codecType
        }
        return decoder!!
    }

    @Synchronized
    fun reset() {
        encoder = null
        decoder = null
        activeEncoderType = null
        activeDecoderType = null
    }

    companion object {
        const val FRAME_DURATION_MS = 20
        private const val MAX_ENCODED_FRAME_BYTES = 1275

        fun sampleRateFor(codecType: AudioCodecType): Int = when (codecType) {
            AudioCodecType.OPUS_48K -> 48_000
            AudioCodecType.OPUS_16K, AudioCodecType.PCM_16K -> 16_000
        }

        fun frameSamplesFor(codecType: AudioCodecType): Int =
            sampleRateFor(codecType) * FRAME_DURATION_MS / 1000

        fun fromWireCode(code: Byte): AudioCodecType = when (code.toInt()) {
            0 -> AudioCodecType.OPUS_16K
            1 -> AudioCodecType.OPUS_48K
            else -> AudioCodecType.PCM_16K
        }

        fun toWireCode(codecType: AudioCodecType): Byte = when (codecType) {
            AudioCodecType.OPUS_16K -> 0
            AudioCodecType.OPUS_48K -> 1
            AudioCodecType.PCM_16K -> 2
        }
    }
}
