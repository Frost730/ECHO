package com.echo.offlinecommunications.core.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class EchoPermissionGroup {
    MICROPHONE,
    BLUETOOTH,
    WIFI_DISCOVERY,
    NOTIFICATIONS,
    SOS_LOCATION
}

data class PermissionDescriptor(
    val permission: String,
    val group: EchoPermissionGroup,
    val title: String,
    val rationale: String,
    val isRequiredForCore: Boolean
)

data class PermissionAuditSnapshot(
    val microphoneGranted: Boolean,
    val bluetoothGranted: Boolean,
    val wifiDiscoveryGranted: Boolean,
    val notificationsGranted: Boolean,
    val sosLocationGranted: Boolean,
    val missingCorePermissions: List<PermissionDescriptor>,
    val missingOptionalPermissions: List<PermissionDescriptor>
) {
    val canTransmitAudio: Boolean get() = microphoneGranted
    val canDiscoverPeers: Boolean get() = bluetoothGranted || wifiDiscoveryGranted
}

class EchoPermissionManager(private val context: Context) {

    fun getCorePermissions(): List<PermissionDescriptor> {
        val list = mutableListOf<PermissionDescriptor>()

        list += PermissionDescriptor(
            permission = Manifest.permission.RECORD_AUDIO,
            group = EchoPermissionGroup.MICROPHONE,
            title = "Microphone",
            rationale = "Captures your voice only while you press and hold Push-To-Talk. Never records in the background.",
            isRequiredForCore = true
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            list += PermissionDescriptor(
                permission = Manifest.permission.BLUETOOTH_SCAN,
                group = EchoPermissionGroup.BLUETOOTH,
                title = "Bluetooth Scan",
                rationale = "Discovers nearby ECHO devices over Bluetooth without using internet or location tracking.",
                isRequiredForCore = true
            )
            list += PermissionDescriptor(
                permission = Manifest.permission.BLUETOOTH_ADVERTISE,
                group = EchoPermissionGroup.BLUETOOTH,
                title = "Bluetooth Advertise",
                rationale = "Allows nearby ECHO radios to detect your device when scanning.",
                isRequiredForCore = true
            )
            list += PermissionDescriptor(
                permission = Manifest.permission.BLUETOOTH_CONNECT,
                group = EchoPermissionGroup.BLUETOOTH,
                title = "Bluetooth Connect",
                rationale = "Establishes peer-to-peer Bluetooth links and supports Bluetooth headsets.",
                isRequiredForCore = true
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list += PermissionDescriptor(
                permission = Manifest.permission.NEARBY_WIFI_DEVICES,
                group = EchoPermissionGroup.WIFI_DISCOVERY,
                title = "Nearby Wi-Fi Devices",
                rationale = "Enables Nearby Connections, Wi-Fi Direct, and Local Hotspot peer discovery without GPS.",
                isRequiredForCore = true
            )
            list += PermissionDescriptor(
                permission = Manifest.permission.POST_NOTIFICATIONS,
                group = EchoPermissionGroup.NOTIFICATIONS,
                title = "Notifications",
                rationale = "Shows the active radio foreground session status and incoming SOS alerts.",
                isRequiredForCore = false
            )
        }

        // Required by Google Nearby Connections (BLE/Bluetooth/Wi-Fi mediums) and Wi-Fi Direct
        // across Android 10-16. Android 12+ requires requesting FINE and COARSE together.
        list += PermissionDescriptor(
            permission = Manifest.permission.ACCESS_FINE_LOCATION,
            group = EchoPermissionGroup.WIFI_DISCOVERY,
            title = "Nearby Radio Discovery (Precise)",
            rationale = "Required by Android & Nearby Connections for offline Bluetooth/BLE/Wi-Fi peer discovery. ECHO does not track your location.",
            isRequiredForCore = true
        )
        list += PermissionDescriptor(
            permission = Manifest.permission.ACCESS_COARSE_LOCATION,
            group = EchoPermissionGroup.WIFI_DISCOVERY,
            title = "Nearby Radio Discovery (Coarse)",
            rationale = "Required alongside Precise Location by Google Nearby Connections on Android 12+.",
            isRequiredForCore = true
        )

        return list
    }

    fun getSosLocationPermissions(): List<PermissionDescriptor> = listOf(
        PermissionDescriptor(
            permission = Manifest.permission.ACCESS_FINE_LOCATION,
            group = EchoPermissionGroup.SOS_LOCATION,
            title = "Precise Location (Optional SOS)",
            rationale = "Included ONLY inside an SOS Emergency broadcast if you explicitly enable GPS coordinates.",
            isRequiredForCore = false
        ),
        PermissionDescriptor(
            permission = Manifest.permission.ACCESS_COARSE_LOCATION,
            group = EchoPermissionGroup.SOS_LOCATION,
            title = "Approximate Location (Optional SOS)",
            rationale = "Fallback coordinates included only when you activate SOS with coordinates enabled.",
            isRequiredForCore = false
        )
    )

    fun isSystemLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            ?: return true
        return lm.isLocationEnabled
    }

    fun hasNearbyLocationPermissions(): Boolean {
        return isGranted(Manifest.permission.ACCESS_COARSE_LOCATION) &&
            isGranted(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    fun isGranted(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun audit(): PermissionAuditSnapshot {
        val core = getCorePermissions()
        val sos = getSosLocationPermissions()

        val mic = isGranted(Manifest.permission.RECORD_AUDIO)
        val bt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            isGranted(Manifest.permission.BLUETOOTH_SCAN) &&
                isGranted(Manifest.permission.BLUETOOTH_ADVERTISE) &&
                isGranted(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            isGranted(Manifest.permission.BLUETOOTH)
        }

        val wifi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.NEARBY_WIFI_DEVICES) && hasNearbyLocationPermissions()
        } else {
            hasNearbyLocationPermissions()
        }

        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }

        val sosLoc = isGranted(Manifest.permission.ACCESS_FINE_LOCATION) ||
            isGranted(Manifest.permission.ACCESS_COARSE_LOCATION)

        val missingCore = core.filter { it.isRequiredForCore && !isGranted(it.permission) }
        val missingOptional = (core.filter { !it.isRequiredForCore } + sos)
            .distinctBy { it.permission }
            .filter { !isGranted(it.permission) }

        return PermissionAuditSnapshot(
            microphoneGranted = mic,
            bluetoothGranted = bt,
            wifiDiscoveryGranted = wifi,
            notificationsGranted = notif,
            sosLocationGranted = sosLoc,
            missingCorePermissions = missingCore,
            missingOptionalPermissions = missingOptional
        )
    }

    fun requiredRuntimePermissionsForSession(): Array<String> {
        return getCorePermissions()
            .filter { !isGranted(it.permission) }
            .map { it.permission }
            .distinct()
            .toTypedArray()
    }
}
