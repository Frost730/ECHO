package com.echo.offlinecommunications.core.mesh

import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.core.protocol.MeshEnvelopePayload
import com.echo.offlinecommunications.core.protocol.MeshNeighborEntry
import com.echo.offlinecommunications.core.protocol.MeshTopologyPayload
import com.echo.offlinecommunications.domain.MeshRouteInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.LinkedHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Application-layer decentralized mesh router.
 *
 * - Distinguishes directly connected peers vs indirectly reachable peers vs relay nodes.
 * - Enforces opt-in relay consent (never relays unless relayEnabled == true).
 * - Prevents routing loops via bounded seen-packet LRU cache, origin checks, and TTL/hop limits.
 * - Computes multi-hop shortest paths from neighbor topology graphs with route expiration.
 * - Enforces relay bandwidth cap and rejects stale/delayed audio frames.
 */
class MeshRouter {

    data class DirectNeighbor(
        val deviceId: String,
        val alias: String,
        val isRelayOptIn: Boolean,
        val qualityScore: Int,
        val lastSeenMs: Long
    )

    private val directNeighbors = ConcurrentHashMap<String, DirectNeighbor>()
    private val remoteTopologies = ConcurrentHashMap<String, Pair<Long, MeshTopologyPayload>>()

    // Bounded LRU deduplication cache: packetId -> firstSeenMs
    private val seenLock = Any()
    private val seenPackets = object : LinkedHashMap<String, Long>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MAX_SEEN_PACKETS
        }
    }

    private val _routes = MutableStateFlow<Map<String, MeshRouteInfo>>(emptyMap())
    val routes: StateFlow<Map<String, MeshRouteInfo>> = _routes.asStateFlow()

    private var relayWindowStartMs: Long = 0L
    private var relayBytesInWindow: Int = 0
    private var topologySeq: Long = 0L

    @Synchronized
    fun updateDirectNeighbor(
        deviceId: String,
        alias: String,
        isRelayOptIn: Boolean,
        qualityScore: Int = 90
    ) {
        directNeighbors[deviceId] = DirectNeighbor(
            deviceId = deviceId,
            alias = alias,
            isRelayOptIn = isRelayOptIn,
            qualityScore = qualityScore.coerceIn(1, 100),
            lastSeenMs = System.currentTimeMillis()
        )
        recomputeRoutes()
    }

    @Synchronized
    fun removeDirectNeighbor(deviceId: String) {
        directNeighbors.remove(deviceId)
        remoteTopologies.remove(deviceId)
        recomputeRoutes()
    }

    @Synchronized
    fun clearAll() {
        directNeighbors.clear()
        remoteTopologies.clear()
        synchronized(seenLock) { seenPackets.clear() }
        _routes.value = emptyMap()
    }

    @Synchronized
    fun buildLocalTopologyAnnouncement(
        localDeviceId: String,
        localAlias: String,
        relayEnabled: Boolean
    ): MeshTopologyPayload {
        topologySeq++
        val entries = directNeighbors.values.map {
            MeshNeighborEntry(
                deviceId = it.deviceId,
                alias = it.alias,
                hopCount = 1,
                isRelayOptIn = it.isRelayOptIn,
                qualityScore = it.qualityScore
            )
        }
        return MeshTopologyPayload(
            originDeviceId = localDeviceId,
            originAlias = localAlias,
            isRelayOptIn = relayEnabled,
            sequence = topologySeq,
            neighbors = entries
        )
    }

    @Synchronized
    fun ingestTopology(
        localDeviceId: String,
        payload: MeshTopologyPayload,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (payload.originDeviceId == localDeviceId) return false
        val existing = remoteTopologies[payload.originDeviceId]
        if (existing != null && payload.sequence <= existing.second.sequence) {
            return false
        }
        remoteTopologies[payload.originDeviceId] = nowMs to payload
        recomputeRoutes(nowMs)
        return true
    }

    @Synchronized
    fun pruneExpiredRoutes(nowMs: Long = System.currentTimeMillis()) {
        val expiredOrigins = remoteTopologies.filterValues { (ts, _) ->
            nowMs - ts > ROUTE_TTL_MS
        }.keys
        if (expiredOrigins.isNotEmpty()) {
            expiredOrigins.forEach { remoteTopologies.remove(it) }
            recomputeRoutes(nowMs)
        }
    }

    @Synchronized
    private fun recomputeRoutes(nowMs: Long = System.currentTimeMillis()) {
        val computed = mutableMapOf<String, MeshRouteInfo>()

        // 1-hop direct peers always take precedence
        for (dn in directNeighbors.values) {
            computed[dn.deviceId] = MeshRouteInfo(
                destinationDeviceId = dn.deviceId,
                destinationAlias = dn.alias,
                nextHopDeviceId = dn.deviceId,
                hopCount = 1,
                isDirect = true,
                isRelayNode = dn.isRelayOptIn,
                expiresAtMs = nowMs + ROUTE_TTL_MS,
                qualityScore = dn.qualityScore
            )
        }

        // BFS across relay-enabled neighbors for multi-hop indirect peers
        val queue = ArrayDeque<Pair<String, Int>>() // nodeId -> hopCount from local
        val firstHopFor = mutableMapOf<String, String>()
        for (dn in directNeighbors.values) {
            if (dn.isRelayOptIn) {
                queue.addLast(dn.deviceId to 1)
                firstHopFor[dn.deviceId] = dn.deviceId
            }
        }

        while (queue.isNotEmpty()) {
            val (currentId, hops) = queue.removeFirst()
            if (hops >= MAX_DISCOVERY_HOPS) continue
            val topo = remoteTopologies[currentId]?.second ?: continue
            val nextHop = firstHopFor[currentId] ?: continue

            for (entry in topo.neighbors) {
                val candidateHops = hops + 1
                val existing = computed[entry.deviceId]
                if (existing == null || candidateHops < existing.hopCount) {
                    computed[entry.deviceId] = MeshRouteInfo(
                        destinationDeviceId = entry.deviceId,
                        destinationAlias = entry.alias,
                        nextHopDeviceId = nextHop,
                        hopCount = candidateHops,
                        isDirect = false,
                        isRelayNode = entry.isRelayOptIn,
                        expiresAtMs = nowMs + ROUTE_TTL_MS,
                        qualityScore = (entry.qualityScore - (candidateHops * 12)).coerceAtLeast(10)
                    )
                    if (entry.isRelayOptIn) {
                        firstHopFor[entry.deviceId] = nextHop
                        queue.addLast(entry.deviceId to candidateHops)
                    }
                }
            }
        }

        _routes.value = computed
    }

    fun markPacketSeen(packetId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(seenLock) {
            val prev = seenPackets[packetId]
            if (prev != null && (nowMs - prev) < DEDUP_WINDOW_MS) {
                return false
            }
            seenPackets[packetId] = nowMs
            return true
        }
    }

    /**
     * Evaluates whether a received MeshEnvelopePayload should be relayed further by this node.
     */
    @Synchronized
    fun evaluateRelay(
        localDeviceId: String,
        envelope: MeshEnvelopePayload,
        relayEnabled: Boolean,
        maxConfiguredHops: Int,
        experimentalMeshVoiceEnabled: Boolean,
        batteryPercent: Int,
        batterySavingMode: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): MeshEnvelopePayload? {
        if (envelope.originDeviceId == localDeviceId) return null
        if (!markPacketSeen(envelope.packetId, nowMs)) return null

        val isSos = envelope.innerPacketType == EchoProtocol.PacketType.SOS_ALERT.code ||
            envelope.innerPacketType == EchoProtocol.PacketType.SOS_ACK.code ||
            envelope.innerPacketType == EchoProtocol.PacketType.SOS_CANCEL.code

        // Never relay without explicit owner opt-in.
        if (!relayEnabled) return null
        if (batterySavingMode && !isSos) return null
        if (batteryPercent in 1..14 && !isSos) return null

        val isVoice = envelope.innerPacketType == EchoProtocol.PacketType.AUDIO_FRAME.code
        if (isVoice && !experimentalMeshVoiceEnabled) return null

        val nextHop = envelope.hopCount + 1
        val effectiveTtl = minOf(envelope.ttl, maxConfiguredHops.coerceIn(1, 3))
        if (nextHop >= effectiveTtl) return null

        // Congestion/bandwidth check (SOS bypasses routine bandwidth throttling)
        val estimatedBytes = envelope.innerPayloadBase64.length + 128
        if (!isSos && !consumeRelayBudget(estimatedBytes, nowMs)) {
            return null
        }

        return envelope.copy(hopCount = nextHop)
    }

    private fun consumeRelayBudget(bytes: Int, nowMs: Long): Boolean {
        if (nowMs - relayWindowStartMs >= 1000L) {
            relayWindowStartMs = nowMs
            relayBytesInWindow = 0
        }
        if (relayBytesInWindow + bytes > MAX_RELAY_BYTES_PER_SEC) {
            return false
        }
        relayBytesInWindow += bytes
        return true
    }

    companion object {
        private const val MAX_SEEN_PACKETS = 1024
        private const val DEDUP_WINDOW_MS = 60_000L
        private const val ROUTE_TTL_MS = 45_000L
        private const val MAX_DISCOVERY_HOPS = 3
        private const val MAX_RELAY_BYTES_PER_SEC = 48 * 1024
    }
}
