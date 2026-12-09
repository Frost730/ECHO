package com.echo.offlinecommunications.core.mesh

import com.echo.offlinecommunications.core.protocol.EchoProtocol
import com.echo.offlinecommunications.core.protocol.MeshEnvelopePayload
import com.echo.offlinecommunications.core.protocol.MeshNeighborEntry
import com.echo.offlinecommunications.core.protocol.MeshTopologyPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MeshRouterTest {

    @Test
    fun `discovers 2-hop indirect route via opt-in relay and removes it when relay disconnects`() {
        val routerA = MeshRouter()
        routerA.updateDirectNeighbor("node-B", "Relay-B", isRelayOptIn = true, qualityScore = 90)

        val topoB = MeshTopologyPayload(
            originDeviceId = "node-B",
            originAlias = "Relay-B",
            isRelayOptIn = true,
            sequence = 1L,
            neighbors = listOf(
                MeshNeighborEntry("node-C", "Peer-C", hopCount = 1, isRelayOptIn = false, qualityScore = 85)
            )
        )
        routerA.ingestTopology("node-A", topoB, nowMs = 10_000L)

        val routeToC = routerA.routes.value["node-C"]
        assertNotNull(routeToC)
        assertEquals(2, routeToC?.hopCount)
        assertEquals("node-B", routeToC?.nextHopDeviceId)
        assertEquals(false, routeToC?.isDirect)

        // Relay disconnects -> indirect route cleared cleanly
        routerA.removeDirectNeighbor("node-B")
        assertNull(routerA.routes.value["node-C"])
    }

    @Test
    fun `relay consent, duplicate suppression, and TTL limit prevent loops and unauthorized forwarding`() {
        val router = MeshRouter()
        val env = MeshEnvelopePayload(
            packetId = "pkt-123",
            originDeviceId = "node-A",
            destinationDeviceId = "node-C",
            channelId = "ch-1",
            hopCount = 0,
            ttl = 2,
            innerPacketType = EchoProtocol.PacketType.TEXT_MESSAGE.code,
            innerPayloadBase64 = "AAAA"
        )

        // Opt-in disabled -> must NOT relay
        assertNull(
            router.evaluateRelay(
                localDeviceId = "node-B",
                envelope = env,
                relayEnabled = false,
                maxConfiguredHops = 2,
                experimentalMeshVoiceEnabled = false,
                batteryPercent = 80,
                batterySavingMode = false
            )
        )

        // Fresh packet with opt-in enabled -> relayed with hopCount = 1
        val relayed = router.evaluateRelay(
            localDeviceId = "node-B",
            envelope = env.copy(packetId = "pkt-124"),
            relayEnabled = true,
            maxConfiguredHops = 2,
            experimentalMeshVoiceEnabled = false,
            batteryPercent = 80,
            batterySavingMode = false
        )
        assertNotNull(relayed)
        assertEquals(1, relayed?.hopCount)

        // Duplicate packet -> suppressed
        assertNull(
            router.evaluateRelay(
                localDeviceId = "node-B",
                envelope = env.copy(packetId = "pkt-124"),
                relayEnabled = true,
                maxConfiguredHops = 2,
                experimentalMeshVoiceEnabled = false,
                batteryPercent = 80,
                batterySavingMode = false
            )
        )

        // Hop limit reached -> dropped
        assertNull(
            router.evaluateRelay(
                localDeviceId = "node-B",
                envelope = env.copy(packetId = "pkt-125", hopCount = 1),
                relayEnabled = true,
                maxConfiguredHops = 2,
                experimentalMeshVoiceEnabled = false,
                batteryPercent = 80,
                batterySavingMode = false
            )
        )
    }
}
