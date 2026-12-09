package com.echo.offlinecommunications.core.security

/**
 * 64-packet sliding window replay detector per (peer/sender, epoch).
 * Rejects duplicate sequence/counter values and packets older than window size.
 */
class ReplayWindow {
    private var currentEpoch: Int = -1
    private var highestCounter: Long = -1L
    private var bitmap: Long = 0L

    @Synchronized
    fun checkAndAccept(epoch: Int, counter: Long): Boolean {
        if (counter < 0L || epoch < 0) return false
        if (epoch < currentEpoch) return false
        if (epoch > currentEpoch) {
            currentEpoch = epoch
            highestCounter = counter
            bitmap = 1L
            return true
        }

        if (counter > highestCounter) {
            val shift = counter - highestCounter
            bitmap = if (shift >= 64L) {
                1L
            } else {
                (bitmap shl shift.toInt()) or 1L
            }
            highestCounter = counter
            return true
        }

        val diff = highestCounter - counter
        if (diff >= 64L) return false
        val mask = 1L shl diff.toInt()
        if ((bitmap and mask) != 0L) return false
        bitmap = bitmap or mask
        return true
    }

    @Synchronized
    fun reset() {
        currentEpoch = -1
        highestCounter = -1L
        bitmap = 0L
    }
}
