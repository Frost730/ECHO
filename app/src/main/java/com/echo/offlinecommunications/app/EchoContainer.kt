package com.echo.offlinecommunications.app

import android.content.Context
import com.echo.offlinecommunications.core.audio.EchoAudioEngine
import com.echo.offlinecommunications.core.audio.OpusAudioCodec
import com.echo.offlinecommunications.core.diagnostics.DiagnosticsLogger
import com.echo.offlinecommunications.core.mesh.MeshRouter
import com.echo.offlinecommunications.core.network.SosLocationProvider
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import com.echo.offlinecommunications.core.security.EchoCryptoManager
import com.echo.offlinecommunications.core.session.EchoSessionCoordinator
import com.echo.offlinecommunications.core.session.PttFloorController
import com.echo.offlinecommunications.core.transport.BluetoothTransport
import com.echo.offlinecommunications.core.transport.LocalHotspotTransport
import com.echo.offlinecommunications.core.transport.NearbyTransport
import com.echo.offlinecommunications.core.transport.TransportManager
import com.echo.offlinecommunications.core.transport.WifiDirectTransport
import com.echo.offlinecommunications.data.EchoPreferencesRepository

class EchoContainer(context: Context) {
    private val appContext = context.applicationContext

    val logger = DiagnosticsLogger()
    val preferences = EchoPreferencesRepository(appContext)
    val permissionManager = EchoPermissionManager(appContext)
    val cryptoManager = EchoCryptoManager(appContext)
    val opusCodec = OpusAudioCodec()
    val audioEngine = EchoAudioEngine(appContext, opusCodec, logger)
    val floorController = PttFloorController()
    val meshRouter = MeshRouter()
    val sosLocationProvider = SosLocationProvider(appContext, permissionManager)

    val nearbyTransport = NearbyTransport(appContext, permissionManager, logger)
    val wifiDirectTransport = WifiDirectTransport(appContext, permissionManager, logger)
    val bluetoothTransport = BluetoothTransport(appContext, permissionManager, logger)
    val localHotspotTransport = LocalHotspotTransport(appContext, permissionManager, logger)

    val transportManager = TransportManager(
        context = appContext,
        nearbyTransport = nearbyTransport,
        wifiDirectTransport = wifiDirectTransport,
        bluetoothTransport = bluetoothTransport,
        localHotspotTransport = localHotspotTransport,
        logger = logger
    )

    val sessionCoordinator = EchoSessionCoordinator(
        context = appContext,
        preferences = preferences,
        permissionManager = permissionManager,
        crypto = cryptoManager,
        transportManager = transportManager,
        audioEngine = audioEngine,
        opusCodec = opusCodec,
        floorController = floorController,
        meshRouter = meshRouter,
        sosLocationProvider = sosLocationProvider,
        logger = logger
    )
}
