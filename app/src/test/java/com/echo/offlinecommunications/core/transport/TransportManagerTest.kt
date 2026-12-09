package com.echo.offlinecommunications.core.transport

import android.content.Context
import android.net.wifi.WifiManager
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.TransportType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportManagerTest {

    private inline fun <reified T : EchoTransport> createMockTransport(
        type: TransportType,
        supported: Boolean = true,
        perms: Boolean = true
    ): T {
        return mockk(relaxed = true) {
            every { transportType } returns type
            every { state } returns MutableStateFlow(TransportState.IDLE)
            every { events } returns MutableSharedFlow()
            every { connectedEndpointIds } returns MutableStateFlow(emptySet())
            every { isSupported() } returns supported
            every { hasRequiredPermissions() } returns perms
            coEvery { start(any(), any()) } returns Result.success(Unit)
        }
    }

    private fun createContext(): Context {
        val wifiMgr = mockk<WifiManager>(relaxed = true) {
            every { isWifiEnabled } returns true
        }
        val appCtx = mockk<Context>(relaxed = true) {
            every { getSystemService(Context.WIFI_SERVICE) } returns wifiMgr
        }
        return mockk(relaxed = true) {
            every { applicationContext } returns appCtx
            every { getSystemService(Context.BLUETOOTH_SERVICE) } returns null
        }
    }

    @Test
    fun `hotspot host drop triggers automatic failover out of LOCAL_HOTSPOT_ONLY`() = runTest {
        val nearby = createMockTransport<NearbyTransport>(TransportType.NEARBY)
        val wfd = createMockTransport<WifiDirectTransport>(TransportType.WIFI_DIRECT)
        val bt = createMockTransport<BluetoothTransport>(TransportType.BLUETOOTH)
        val hotspot = mockk<LocalHotspotTransport>(relaxed = true) {
            every { transportType } returns TransportType.LOCAL_HOTSPOT
            every { state } returns MutableStateFlow(TransportState.ACTIVE)
            every { events } returns MutableSharedFlow()
            every { connectedEndpointIds } returns MutableStateFlow(emptySet())
            every { credentials } returns MutableStateFlow(null)
            every { isSupported() } returns true
            every { hasRequiredPermissions() } returns true
            coEvery { start(any(), any()) } returns Result.success(Unit)
        }

        val tm = TransportManager(createContext(), nearby, wfd, bt, hotspot, DiagnosticsLogger())
        tm.joinLocalHotspotAsClient("ECHO-AP", "pass1234", localDisplayName = "Alpha", lowPowerMode = false)

        val nonDrop = tm.attemptFallbackIfNeeded("Socket timeout")
        assertNull(nonDrop)

        val failover = tm.attemptFallbackIfNeeded("${LocalHotspotTransport.HOST_DROPPED_PREFIX} (network lost)")
        assertTrue(failover?.isSuccess == true)
        assertEquals(TransportType.WIFI_DIRECT, failover?.getOrNull())
        coVerify { wfd.start("Alpha", false) }
    }

    @Test
    fun `joinLocalHotspotGateway stops previous transport and binds active hotspot client`() = runTest {
        val nearby = createMockTransport<NearbyTransport>(TransportType.NEARBY)
        val wfd = createMockTransport<WifiDirectTransport>(TransportType.WIFI_DIRECT)
        val bt = createMockTransport<BluetoothTransport>(TransportType.BLUETOOTH)
        val hotspot = mockk<LocalHotspotTransport>(relaxed = true) {
            every { transportType } returns TransportType.LOCAL_HOTSPOT
            every { state } returns MutableStateFlow(TransportState.IDLE)
            every { events } returns MutableSharedFlow()
            every { connectedEndpointIds } returns MutableStateFlow(emptySet())
            every { credentials } returns MutableStateFlow(null)
            every { isSupported() } returns true
            every { hasRequiredPermissions() } returns true
            coEvery { start(any(), any()) } returns Result.success(Unit)
        }

        val tm = TransportManager(createContext(), nearby, wfd, bt, hotspot, DiagnosticsLogger())
        tm.startWithMode(TransportSelectionMode.NEARBY_ONLY, "Bravo", lowPowerMode = false)
        tm.joinLocalHotspotGateway("192.168.43.1", localDisplayName = "Bravo", lowPowerMode = false)

        coVerify { nearby.stop() }
        verify { hotspot.activateClientMode() }
        verify { hotspot.connectToGatewayHost("192.168.43.1", LocalHotspotTransport.HOTSPOT_PORT) }
        assertEquals(TransportType.LOCAL_HOTSPOT, tm.activeTransport.value?.transportType)

        val snap = tm.buildHealthSnapshot(2, 3, avgLatencyMs = 114L, minLatencyMs = 18L, maxLatencyMs = 210L)
        assertEquals(18L, snap.minLatencyMs)
        assertEquals(210L, snap.maxLatencyMs)
        assertEquals(114L, snap.avgLatencyMs)
    }
}
