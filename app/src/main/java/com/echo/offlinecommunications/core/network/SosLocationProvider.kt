package com.echo.offlinecommunications.core.network

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import com.echo.offlinecommunications.core.permissions.EchoPermissionManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Pure offline GPS/GNSS hardware location helper using Android's LocationManager.
 * Used ONLY when the user explicitly enables GPS coordinates for SOS broadcasts.
 * Never runs background location tracking.
 */
class SosLocationProvider(
    private val context: Context,
    private val permissionManager: EchoPermissionManager
) {
    data class Coordinates(
        val latitude: Double,
        val longitude: Double,
        val accuracyMeters: Float
    )

    @SuppressLint("MissingPermission")
    suspend fun getFreshOrCachedCoordinatesIfConsented(includeLocation: Boolean): Coordinates? {
        if (!includeLocation) return null
        if (!permissionManager.audit().sosLocationGranted) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null

        val cached = getBestLastKnownLocation(lm)
        val nowMs = System.currentTimeMillis()
        if (cached != null && (nowMs - cached.time) <= MAX_CACHED_AGE_MS) {
            return cached.toCoordinates()
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fresh = withTimeoutOrNull(FRESH_FIX_TIMEOUT_MS) {
                requestSingleFix(lm, LocationManager.GPS_PROVIDER)
                    ?: requestSingleFix(lm, LocationManager.NETWORK_PROVIDER)
            }
            if (fresh != null) {
                return fresh.toCoordinates()
            }
        }
        return cached?.toCoordinates()
    }

    @SuppressLint("MissingPermission")
    fun getLastKnownCoordinatesIfConsented(includeLocation: Boolean): Coordinates? {
        if (!includeLocation) return null
        if (!permissionManager.audit().sosLocationGranted) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return getBestLastKnownLocation(lm)?.toCoordinates()
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastKnownLocation(lm: LocationManager): Location? {
        val candidates = listOfNotNull(
            runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull(),
            runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        )
        return candidates.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleFix(lm: LocationManager, provider: String): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        if (!runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)) return null
        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            runCatching {
                lm.getCurrentLocation(provider, signal, context.mainExecutor) { loc ->
                    if (cont.isActive) cont.resume(loc)
                }
            }.onFailure {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private fun Location.toCoordinates(): Coordinates = Coordinates(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = accuracy
    )

    companion object {
        private const val MAX_CACHED_AGE_MS = 120_000L
        private const val FRESH_FIX_TIMEOUT_MS = 2_500L
    }
}
