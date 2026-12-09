package com.echo.offlinecommunications.core.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.domain.AudioCodecType
import com.echo.offlinecommunications.domain.AudioMetricsSnapshot
import com.echo.offlinecommunications.domain.AudioOutputRoute
import com.echo.offlinecommunications.domain.AudioQualityProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.sqrt

/**
 * Dedicated real-time half-duplex audio engine for ECHO.
 *
 * - Captures microphone audio ONLY while PTT is actively transmitting (never continuous).
 * - Uses AudioRecord + NoiseSuppressor + AutomaticGainControl (when hardware supports it).
 * - Encodes 20 ms mono frames with Opus (Concentus) or PCM fallback.
 * - Streams incoming audio immediately via AudioTrack + bounded JitterBuffer.
 * - Manages audio focus, wired/Bluetooth headset routing, and real waveform samples.
 * - Never writes or persists recorded audio to disk.
 */
@SuppressLint("MissingPermission")
class EchoAudioEngine(
    private val context: Context,
    private val codec: OpusAudioCodec,
    private val logger: DiagnosticsLogger
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager: AudioManager? by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    private val jitterBuffer = JitterBuffer()
    private val waveformHistory = ArrayDeque<Float>(WAVEFORM_BARS)

    private val _metrics = MutableStateFlow(
        AudioMetricsSnapshot(
            activeCodec = AudioCodecType.OPUS_16K,
            sampleRateHz = 16000,
            bitrateBps = 20000,
            outputRoute = AudioOutputRoute.SPEAKER,
            jitterBufferDepthFrames = 0,
            droppedStalePackets = 0,
            lostPackets = 0,
            estimatedLatencyMs = 40L,
            waveformSamples = List(WAVEFORM_BARS) { 0f }
        )
    )
    val metrics: StateFlow<AudioMetricsSnapshot> = _metrics.asStateFlow()

    private val _availableRoutes = MutableStateFlow(setOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE))
    val availableRoutes: StateFlow<Set<AudioOutputRoute>> = _availableRoutes.asStateFlow()

    @Volatile
    private var qualityProfile: AudioQualityProfile = AudioQualityProfile.BALANCED
    @Volatile
    private var preferredRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER
    @Volatile
    private var onAudioFocusLostCallback: (() -> Unit)? = null

    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var agc: AutomaticGainControl? = null
    private var focusRequest: AudioFocusRequest? = null
    private var deviceCallbackRegistered = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshAvailableOutputRoutes()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshAvailableOutputRoutes()
            val removedBtOrWired = removedDevices?.any {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } == true
            if (removedBtOrWired) {
                logger.log("AUDIO", "Headset disconnected -> falling back to ${preferredRoute.displayName}")
                applyAudioRouting(preferredRoute)
            }
        }
    }

    init {
        repeat(WAVEFORM_BARS) { waveformHistory.addLast(0f) }
        registerDeviceCallback()
        refreshAvailableOutputRoutes()
    }

    fun updateSettings(profile: AudioQualityProfile, route: AudioOutputRoute) {
        qualityProfile = profile
        preferredRoute = route
        val activeCodec = if (profile == AudioQualityProfile.HIGH_CLARITY) {
            AudioCodecType.OPUS_48K
        } else {
            AudioCodecType.OPUS_16K
        }
        codec.configureEncoder(activeCodec, profile.opusBitrateBps)
        applyAudioRouting(route)
        _metrics.value = _metrics.value.copy(
            activeCodec = activeCodec,
            sampleRateHz = profile.sampleRateHz,
            bitrateBps = profile.opusBitrateBps,
            outputRoute = resolveEffectiveRoute(route)
        )
    }

    fun setAudioFocusLostHandler(handler: () -> Unit) {
        onAudioFocusLostCallback = handler
    }

    fun startCapture(
        codecType: AudioCodecType,
        onEncodedFrame: (ByteArray) -> Unit
    ): Result<Unit> {
        stopCapture()
        val sampleRate = OpusAudioCodec.sampleRateFor(codecType)
        val frameSamples = OpusAudioCodec.frameSamplesFor(codecType)
        codec.configureEncoder(codecType, qualityProfile.opusBitrateBps)

        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(frameSamples * 2 * 4)

        val record = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBufBytes
            )
        }.getOrElse { ex ->
            logger.log("AUDIO", "AudioRecord creation failed: ${ex.message}", isError = true)
            return Result.failure(ex)
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return Result.failure(IllegalStateException("AudioRecord failed to initialize"))
        }

        requestVoiceAudioFocus()
        attachAudioEffects(record.audioSessionId)
        audioRecord = record

        return runCatching {
            record.startRecording()
            captureJob = scope.launch {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val pcmFrame = ShortArray(frameSamples)
                try {
                    while (isActive && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        var readTotal = 0
                        while (readTotal < frameSamples && isActive) {
                            val n = record.read(pcmFrame, readTotal, frameSamples - readTotal)
                            if (n <= 0) break
                            readTotal += n
                        }
                        if (readTotal == frameSamples) {
                            pushWaveformFromPcm(pcmFrame)
                            val encoded = codec.encodeFrame(codecType, pcmFrame)
                            onEncodedFrame(encoded)
                        }
                    }
                } finally {
                    clearWaveform()
                }
            }
            logger.log("AUDIO", "Mic capture started (${codecType.wireName} @ ${sampleRate}Hz)")
        }.onFailure {
            stopCapture()
        }
    }

    fun stopCapture(deferAudioFocusRelease: Boolean = false) {
        captureJob?.cancel()
        captureJob = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { agc?.release() }
        agc = null
        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            runCatching { rec.release() }
        }
        audioRecord = null
        clearWaveform()
        if (!deferAudioFocusRelease) {
            abandonVoiceAudioFocusIfIdle()
        }
    }

    fun enqueueIncomingAudioFrame(
        sequenceNumber: Long,
        timestampMs: Long,
        codecType: AudioCodecType,
        encodedBytes: ByteArray
    ) {
        val accepted = jitterBuffer.push(
            sequenceNumber = sequenceNumber,
            packetTimestampMs = timestampMs,
            nowMs = System.currentTimeMillis(),
            codecType = codecType,
            payload = encodedBytes,
            enforceWallClockAge = false
        )
        if (accepted && (playbackJob == null || playbackJob?.isActive != true)) {
            startPlaybackLoop(codecType)
        }
    }

    fun resetPlaybackJitter() {
        jitterBuffer.reset()
    }

    fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        jitterBuffer.reset()
        audioTrack?.let { track ->
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
        audioTrack = null
        clearWaveform()
        abandonVoiceAudioFocusIfIdle()
    }

    private fun startPlaybackLoop(initialCodec: AudioCodecType) {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            var currentCodec = initialCodec
            var activeTrack: AudioTrack = createAudioTrack(OpusAudioCodec.sampleRateFor(currentCodec)) ?: run {
                logger.log("AUDIO", "Failed to create AudioTrack", isError = true)
                return@launch
            }
            audioTrack = activeTrack
            requestVoiceAudioFocus()
            applyAudioRouting(preferredRoute)
            runCatching { activeTrack.play() }

            var idleTicks = 0
            try {
                while (isActive) {
                    when (val result = jitterBuffer.popForPlayout()) {
                        is JitterBuffer.PlayoutResult.Frame -> {
                            idleTicks = 0
                            if (result.frame.codecType != currentCodec) {
                                currentCodec = result.frame.codecType
                                activeTrack.release()
                                activeTrack = createAudioTrack(OpusAudioCodec.sampleRateFor(currentCodec)) ?: break
                                audioTrack = activeTrack
                                activeTrack.play()
                            }
                            val pcm = codec.decodeFrame(currentCodec, result.frame.payload)
                            pushWaveformFromPcm(pcm)
                            activeTrack.write(pcm, 0, pcm.size)
                        }
                        is JitterBuffer.PlayoutResult.ConcealLoss -> {
                            idleTicks++
                            val plc = codec.decodePacketLossConcealment(result.codecType)
                            activeTrack.write(plc, 0, plc.size)
                        }
                        JitterBuffer.PlayoutResult.Buffering -> {
                            idleTicks++
                            delay(OpusAudioCodec.FRAME_DURATION_MS.toLong())
                            if (idleTicks > 50) { // ~1 second of silence -> release playback resources
                                break
                            }
                        }
                    }
                    updateAudioMetrics(currentCodec)
                }
            } finally {
                clearWaveform()
                jitterBuffer.reset()
                runCatching { activeTrack.stop() }
                runCatching { activeTrack.release() }
                if (audioTrack === activeTrack) audioTrack = null
                abandonVoiceAudioFocusIfIdle()
            }
        }
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack? {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(sampleRate / 25 * 2)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        return runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        }.getOrNull()
    }

    fun playNotificationTone(
        toneType: EchoTone,
        enabled: Boolean,
        abandonFocusAfter: Boolean = false
    ) {
        if (!enabled) {
            if (abandonFocusAfter) abandonVoiceAudioFocusIfIdle()
            return
        }
        scope.launch {
            try {
                runCatching {
                    val pcm = when (toneType) {
                        EchoTone.PTT_GRANT -> synthesizeToneSequence(
                            segments = listOf(1250.0 to 18, 1650.0 to 20),
                            amplitude = 0.22
                        )
                        EchoTone.PTT_RELEASE -> synthesizeToneSequence(
                            segments = listOf(1850.0 to 42, 0.0 to 12, 1420.0 to 55),
                            amplitude = 0.26
                        )
                        EchoTone.RX_SQUELCH_TAIL -> synthesizeToneSequence(
                            segments = listOf(1100.0 to 24),
                            amplitude = 0.18
                        )
                        EchoTone.CHANNEL_BUSY -> synthesizeToneSequence(
                            segments = listOf(420.0 to 65, 0.0 to 25, 360.0 to 75),
                            amplitude = 0.28
                        )
                        EchoTone.SOS_ALERT -> synthesizeToneSequence(
                            segments = listOf(
                                2050.0 to 90, 0.0 to 35,
                                1550.0 to 90, 0.0 to 35,
                                2050.0 to 120
                            ),
                            amplitude = 0.35
                        )
                    }
                    playStaticPcmTone(pcm)
                }
            } finally {
                if (abandonFocusAfter) {
                    abandonVoiceAudioFocusIfIdle()
                }
            }
        }
    }

    private fun synthesizeToneSequence(
        segments: List<Pair<Double, Int>>,
        amplitude: Double,
        sampleRate: Int = 16_000
    ): ShortArray {
        val totalSamples = segments.sumOf { (_, ms) -> (sampleRate * ms) / 1000 }
        val out = ShortArray(totalSamples)
        var cursor = 0
        for ((freqHz, ms) in segments) {
            val count = (sampleRate * ms) / 1000
            val rampSamples = (count / 6).coerceIn(1, 40)
            for (i in 0 until count) {
                if (freqHz <= 0.0) {
                    out[cursor++] = 0
                } else {
                    val env = when {
                        i < rampSamples -> i.toDouble() / rampSamples
                        i > count - rampSamples -> (count - i).toDouble() / rampSamples
                        else -> 1.0
                    }.coerceIn(0.0, 1.0)
                    val sample = kotlin.math.sin(2.0 * Math.PI * freqHz * i / sampleRate) * amplitude * env
                    out[cursor++] = (sample * Short.MAX_VALUE).toInt().toShort()
                }
            }
        }
        return out
    }

    private suspend fun playStaticPcmTone(samples: ShortArray, sampleRate: Int = 16_000) {
        if (samples.isEmpty()) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(samples.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        try {
            track.write(samples, 0, samples.size)
            track.play()
            delay((samples.size * 1000L / sampleRate) + 40L)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    fun applyAudioRouting(route: AudioOutputRoute) {
        val am = audioManager ?: return
        val effective = resolveEffectiveRoute(route)
        runCatching {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = when (effective) {
                    AudioOutputRoute.BLUETOOTH_HEADSET -> AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    AudioOutputRoute.WIRED_HEADSET -> AudioDeviceInfo.TYPE_WIRED_HEADSET
                    AudioOutputRoute.EARPIECE -> AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    AudioOutputRoute.SPEAKER -> AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                }
                val match = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                if (match != null) {
                    am.setCommunicationDevice(match)
                } else {
                    am.clearCommunicationDevice()
                }
            } else {
                @Suppress("DEPRECATION")
                when (effective) {
                    AudioOutputRoute.SPEAKER -> {
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                        am.isSpeakerphoneOn = true
                    }
                    AudioOutputRoute.BLUETOOTH_HEADSET -> {
                        am.isSpeakerphoneOn = false
                        am.startBluetoothSco()
                        am.isBluetoothScoOn = true
                    }
                    AudioOutputRoute.EARPIECE, AudioOutputRoute.WIRED_HEADSET -> {
                        am.stopBluetoothSco()
                        am.isBluetoothScoOn = false
                        am.isSpeakerphoneOn = false
                    }
                }
            }
        }
    }

    private fun resolveEffectiveRoute(desired: AudioOutputRoute): AudioOutputRoute {
        val available = _availableRoutes.value
        if (available.contains(desired)) return desired
        if (available.contains(AudioOutputRoute.BLUETOOTH_HEADSET)) return AudioOutputRoute.BLUETOOTH_HEADSET
        if (available.contains(AudioOutputRoute.WIRED_HEADSET)) return AudioOutputRoute.WIRED_HEADSET
        return AudioOutputRoute.SPEAKER
    }

    private fun refreshAvailableOutputRoutes() {
        val am = audioManager ?: return
        val routes = mutableSetOf(AudioOutputRoute.SPEAKER, AudioOutputRoute.EARPIECE)
        val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        devices.forEach { d ->
            when (d.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET -> routes += AudioOutputRoute.WIRED_HEADSET
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET -> routes += AudioOutputRoute.BLUETOOTH_HEADSET
            }
        }
        _availableRoutes.value = routes
    }

    private fun registerDeviceCallback() {
        if (deviceCallbackRegistered) return
        audioManager?.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        deviceCallbackRegistered = true
    }

    private fun attachAudioEffects(sessionId: Int) {
        if (NoiseSuppressor.isAvailable()) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (AutomaticGainControl.isAvailable()) {
            agc = runCatching {
                AutomaticGainControl.create(sessionId)?.apply { enabled = true }
            }.getOrNull()
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            logger.log("AUDIO", "Audio focus lost (code=$change) -> stopping active mic/playback")
            stopCapture()
            onAudioFocusLostCallback?.invoke()
        }
    }

    private fun requestVoiceAudioFocus() {
        val am = audioManager ?: return
        if (focusRequest != null) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = req
        am.requestAudioFocus(req)
    }

    private fun abandonVoiceAudioFocusIfIdle() {
        if (audioRecord != null || audioTrack != null) return
        val req = focusRequest ?: return
        audioManager?.abandonAudioFocusRequest(req)
        focusRequest = null
        runCatching {
            audioManager?.mode = AudioManager.MODE_NORMAL
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager?.clearCommunicationDevice()
            }
        }
    }

    private fun pushWaveformFromPcm(samples: ShortArray) {
        var sumSq = 0.0
        for (s in samples) {
            val f = s / 32768.0
            sumSq += f * f
        }
        val rms = sqrt(sumSq / samples.size.coerceAtLeast(1)).toFloat()
        val normalized = (rms * 4.5f).coerceIn(0f, 1f)
        synchronized(waveformHistory) {
            if (waveformHistory.size >= WAVEFORM_BARS) {
                waveformHistory.removeFirst()
            }
            waveformHistory.addLast(normalized)
            _metrics.value = _metrics.value.copy(waveformSamples = waveformHistory.toList())
        }
    }

    private fun clearWaveform() {
        synchronized(waveformHistory) {
            waveformHistory.clear()
            repeat(WAVEFORM_BARS) { waveformHistory.addLast(0f) }
            _metrics.value = _metrics.value.copy(waveformSamples = waveformHistory.toList())
        }
    }

    private fun updateAudioMetrics(activeCodec: AudioCodecType) {
        val depth = jitterBuffer.depth()
        _metrics.value = _metrics.value.copy(
            activeCodec = activeCodec,
            sampleRateHz = OpusAudioCodec.sampleRateFor(activeCodec),
            outputRoute = resolveEffectiveRoute(preferredRoute),
            jitterBufferDepthFrames = depth,
            droppedStalePackets = jitterBuffer.droppedStaleCount,
            lostPackets = jitterBuffer.lostCount,
            estimatedLatencyMs = (depth * OpusAudioCodec.FRAME_DURATION_MS + 25L)
        )
    }

    fun release() {
        stopCapture()
        stopPlayback()
        if (deviceCallbackRegistered) {
            runCatching { audioManager?.unregisterAudioDeviceCallback(deviceCallback) }
            deviceCallbackRegistered = false
        }
        codec.reset()
    }

    enum class EchoTone {
        PTT_GRANT,
        PTT_RELEASE,
        RX_SQUELCH_TAIL,
        CHANNEL_BUSY,
        SOS_ALERT
    }

    companion object {
        private const val WAVEFORM_BARS = 28
    }
}
