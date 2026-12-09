package com.echo.offlinecommunications.core.audio

import com.echo.offlinecommunications.domain.AudioCodecType
import java.util.TreeMap

/**
 * Bounded real-time jitter buffer for 20 ms voice frames.
 * - Rejects duplicate sequence numbers
 * - Rejects stale/delayed packets exceeding maxPacketAgeMs or older than playout horizon
 * - Caps buffered frames at maxCapacityFrames to prevent latency drift on congested links
 */
class JitterBuffer(
    private val maxCapacityFrames: Int = 12,
    private val targetPlayoutDelayFrames: Int = 2,
    private val maxPacketAgeMs: Long = 650L
) {
    data class BufferedAudioFrame(
        val sequenceNumber: Long,
        val timestampMs: Long,
        val codecType: AudioCodecType,
        val payload: ByteArray
    )

    sealed interface PlayoutResult {
        data class Frame(val frame: BufferedAudioFrame) : PlayoutResult
        data class ConcealLoss(val missingSeq: Long, val codecType: AudioCodecType) : PlayoutResult
        data object Buffering : PlayoutResult
    }

    private val queue = TreeMap<Long, BufferedAudioFrame>()
    private var nextExpectedSeq: Long = -1L
    private var lastCodec: AudioCodecType = AudioCodecType.OPUS_16K
    private var primed: Boolean = false
    private var playoutStarted: Boolean = false

    var droppedStaleCount: Long = 0L
        private set
    var duplicateCount: Long = 0L
        private set
    var lostCount: Long = 0L
        private set

    @Synchronized
    fun push(
        sequenceNumber: Long,
        packetTimestampMs: Long,
        nowMs: Long,
        codecType: AudioCodecType,
        payload: ByteArray,
        enforceWallClockAge: Boolean = false
    ): Boolean {
        if (enforceWallClockAge && (nowMs - packetTimestampMs) > maxPacketAgeMs) {
            droppedStaleCount++
            return false
        }
        if (playoutStarted && nextExpectedSeq >= 0L && sequenceNumber < nextExpectedSeq) {
            // If sequence jumped far backwards (e.g., sender restarted app/session), treat as new stream
            if (nextExpectedSeq - sequenceNumber > 25L && queue.isEmpty()) {
                nextExpectedSeq = sequenceNumber
            } else {
                droppedStaleCount++
                return false
            }
        }
        if (queue.containsKey(sequenceNumber)) {
            duplicateCount++
            return false
        }

        lastCodec = codecType
        queue[sequenceNumber] = BufferedAudioFrame(sequenceNumber, packetTimestampMs, codecType, payload)

        // Enforce strict upper bound by dropping oldest frames if buffer grows beyond capacity.
        while (queue.size > maxCapacityFrames) {
            val oldest = queue.pollFirstEntry() ?: break
            nextExpectedSeq = oldest.key + 1
            playoutStarted = true
            droppedStaleCount++
        }

        if (!primed && queue.size >= targetPlayoutDelayFrames) {
            primed = true
            if (!playoutStarted || nextExpectedSeq < 0L) {
                nextExpectedSeq = queue.firstKey()
            }
            playoutStarted = true
        }
        return true
    }

    @Synchronized
    fun popForPlayout(): PlayoutResult {
        if (!primed) {
            if (queue.isEmpty() || queue.size < targetPlayoutDelayFrames) {
                return PlayoutResult.Buffering
            }
            primed = true
            if (!playoutStarted || nextExpectedSeq < 0L) {
                nextExpectedSeq = queue.firstKey()
            }
            playoutStarted = true
        }
        if (queue.isEmpty()) {
            primed = false
            return PlayoutResult.Buffering
        }

        val exact = queue.remove(nextExpectedSeq)
        if (exact != null) {
            nextExpectedSeq++
            return PlayoutResult.Frame(exact)
        }

        val earliestKey = queue.firstKey()
        if (earliestKey - nextExpectedSeq > 3) {
            // Large gap or stream restart: jump playout cursor forward cleanly
            val skipped = earliestKey - nextExpectedSeq
            lostCount += skipped
            nextExpectedSeq = earliestKey
            val frame = queue.remove(earliestKey)!!
            nextExpectedSeq++
            return PlayoutResult.Frame(frame)
        }

        val missing = nextExpectedSeq
        nextExpectedSeq++
        lostCount++
        return PlayoutResult.ConcealLoss(missing, lastCodec)
    }

    @Synchronized
    fun depth(): Int = queue.size

    @Synchronized
    fun reset() {
        queue.clear()
        nextExpectedSeq = -1L
        primed = false
        playoutStarted = false
    }
}
