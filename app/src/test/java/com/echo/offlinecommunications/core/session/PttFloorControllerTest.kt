package com.echo.offlinecommunications.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PttFloorControllerTest {

    @Test
    fun `concurrent PTT requests grant first speaker and return busy for second speaker`() {
        val controller = PttFloorController()
        val now = 1000L

        val first = controller.handleRequest("ch-1", "coord-1", "alice", "Alice", 30_000L, now)
        assertEquals("alice", first.speakerDeviceId)
        assertEquals("GRANTED", first.reason)

        val second = controller.handleRequest("ch-1", "coord-1", "bob", "Bob", 30_000L, now + 500L)
        assertEquals("alice", second.speakerDeviceId)
        assertTrue(second.reason?.contains("busy", ignoreCase = true) == true)
    }

    @Test
    fun `speaker disconnect releases floor and coordinator failover picks next deterministic node`() {
        val controller = PttFloorController()
        val now = 5000L
        controller.handleRequest("ch-1", "node-a", "node-b", "Bob", 30_000L, now)

        assertTrue(controller.releaseSpeaker("ch-1", "node-b"))
        assertNull(controller.getFloor("ch-1")?.activeSpeakerId)

        controller.handleRequest("ch-1", "node-a", "node-a", "Alice", 30_000L, now + 100L)
        controller.onPeerDisconnected("node-a") {
            controller.determineCoordinator("node-c", "node-a", setOf("node-b", "node-c"))
        }

        val updated = controller.getFloor("ch-1")
        assertNull(updated?.activeSpeakerId)
        assertEquals("node-b", updated?.coordinatorDeviceId)
    }

    @Test
    fun `expired floor lease automatically clears stuck speaker`() {
        val controller = PttFloorController()
        controller.handleRequest("ch-1", "coord", "alice", "Alice", 10_000L, 1000L)

        assertTrue(controller.checkExpiredFloors(5000L).isEmpty())
        val expired = controller.checkExpiredFloors(12_000L)
        assertEquals(listOf("ch-1"), expired)
        assertNull(controller.getFloor("ch-1")?.activeSpeakerId)
        assertFalse(controller.releaseSpeaker("ch-1", "alice"))
    }
}
