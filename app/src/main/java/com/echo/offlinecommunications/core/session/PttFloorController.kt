package com.echo.offlinecommunications.core.session

import com.echo.offlinecommunications.core.protocol.PttControlPayload

/**
 * Deterministic half-duplex channel floor controller.
 *
 * Elects the channel coordinator deterministically as the lexicographically lowest
 * authenticated deviceId among active channel participants (or the channel owner if present).
 * Enforces single-speaker exclusivity, transmission lease timeouts, automatic release
 * when the speaker disconnects, and clean recovery when the coordinator disconnects.
 */
class PttFloorController {

    data class FloorState(
        val channelId: String,
        val coordinatorDeviceId: String,
        val activeSpeakerId: String? = null,
        val activeSpeakerAlias: String? = null,
        val grantedAtMs: Long = 0L,
        val leaseDurationMs: Long = 30_000L,
        val floorSequence: Long = 0L
    ) {
        fun isExpired(nowMs: Long): Boolean =
            activeSpeakerId != null && (nowMs - grantedAtMs) >= leaseDurationMs
    }

    private val channelFloors = mutableMapOf<String, FloorState>()

    @Synchronized
    fun determineCoordinator(
        localDeviceId: String,
        ownerDeviceId: String,
        activeParticipantIds: Set<String>
    ): String {
        val all = activeParticipantIds + localDeviceId
        return if (all.contains(ownerDeviceId)) ownerDeviceId else all.minOrNull() ?: localDeviceId
    }

    @Synchronized
    fun getFloor(channelId: String): FloorState? = channelFloors[channelId]

    @Synchronized
    fun handleRequest(
        channelId: String,
        coordinatorDeviceId: String,
        requesterId: String,
        requesterAlias: String,
        requestedLeaseMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): PttControlPayload {
        val current = channelFloors[channelId]
        val leaseMs = requestedLeaseMs.coerceIn(5_000L, 60_000L)

        if (current != null &&
            current.activeSpeakerId != null &&
            current.activeSpeakerId != requesterId &&
            !current.isExpired(nowMs)
        ) {
            return PttControlPayload(
                channelId = channelId,
                speakerDeviceId = current.activeSpeakerId,
                speakerAlias = current.activeSpeakerAlias ?: current.activeSpeakerId,
                coordinatorDeviceId = coordinatorDeviceId,
                leaseDurationMs = current.leaseDurationMs,
                sequence = current.floorSequence,
                reason = "Channel busy (${current.activeSpeakerAlias ?: current.activeSpeakerId})"
            )
        }

        val nextSeq = (current?.floorSequence ?: 0L) + 1L
        val updated = FloorState(
            channelId = channelId,
            coordinatorDeviceId = coordinatorDeviceId,
            activeSpeakerId = requesterId,
            activeSpeakerAlias = requesterAlias,
            grantedAtMs = nowMs,
            leaseDurationMs = leaseMs,
            floorSequence = nextSeq
        )
        channelFloors[channelId] = updated
        return PttControlPayload(
            channelId = channelId,
            speakerDeviceId = requesterId,
            speakerAlias = requesterAlias,
            coordinatorDeviceId = coordinatorDeviceId,
            leaseDurationMs = leaseMs,
            sequence = nextSeq,
            reason = "GRANTED"
        )
    }

    @Synchronized
    fun applyGrant(payload: PttControlPayload, nowMs: Long = System.currentTimeMillis()) {
        val existing = channelFloors[payload.channelId]
        if (existing != null && payload.sequence < existing.floorSequence) return
        channelFloors[payload.channelId] = FloorState(
            channelId = payload.channelId,
            coordinatorDeviceId = payload.coordinatorDeviceId,
            activeSpeakerId = payload.speakerDeviceId,
            activeSpeakerAlias = payload.speakerAlias,
            grantedAtMs = nowMs,
            leaseDurationMs = payload.leaseDurationMs,
            floorSequence = payload.sequence
        )
    }

    @Synchronized
    fun releaseSpeaker(channelId: String, speakerDeviceId: String): Boolean {
        val current = channelFloors[channelId] ?: return false
        if (current.activeSpeakerId != speakerDeviceId) return false
        channelFloors[channelId] = current.copy(
            activeSpeakerId = null,
            activeSpeakerAlias = null,
            grantedAtMs = 0L,
            floorSequence = current.floorSequence + 1L
        )
        return true
    }

    @Synchronized
    fun onPeerDisconnected(peerDeviceId: String, newCoordinatorResolver: (String) -> String) {
        channelFloors.keys.toList().forEach { chId ->
            val current = channelFloors[chId] ?: return@forEach
            val newCoord = newCoordinatorResolver(chId)
            val clearSpeaker = current.activeSpeakerId == peerDeviceId
            channelFloors[chId] = current.copy(
                coordinatorDeviceId = newCoord,
                activeSpeakerId = if (clearSpeaker) null else current.activeSpeakerId,
                activeSpeakerAlias = if (clearSpeaker) null else current.activeSpeakerAlias,
                grantedAtMs = if (clearSpeaker) 0L else current.grantedAtMs
            )
        }
    }

    @Synchronized
    fun checkExpiredFloors(nowMs: Long = System.currentTimeMillis()): List<String> {
        val expired = mutableListOf<String>()
        channelFloors.forEach { (chId, floor) ->
            if (floor.isExpired(nowMs)) {
                channelFloors[chId] = floor.copy(
                    activeSpeakerId = null,
                    activeSpeakerAlias = null,
                    grantedAtMs = 0L,
                    floorSequence = floor.floorSequence + 1L
                )
                expired += chId
            }
        }
        return expired
    }

    @Synchronized
    fun clearAll() {
        channelFloors.clear()
    }
}
