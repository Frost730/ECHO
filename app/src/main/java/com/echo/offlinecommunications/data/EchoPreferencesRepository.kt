package com.echo.offlinecommunications.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.echo.offlinecommunications.domain.AudioOutputRoute
import com.echo.offlinecommunications.domain.AudioQualityProfile
import com.echo.offlinecommunications.domain.TransportSelectionMode
import com.echo.offlinecommunications.domain.UserSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.SecureRandom

@Serializable
data class TrustedPeerRecord(
    val deviceId: String,
    val alias: String,
    val publicKeyBase64: String,
    val fingerprint: String,
    val trustedAtMs: Long = System.currentTimeMillis()
)

private val Context.echoDataStore: DataStore<Preferences> by preferencesDataStore(name = "echo_settings")

class EchoPreferencesRepository(private val context: Context) {

    private object Keys {
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DEVICE_ALIAS = stringPreferencesKey("device_alias")
        val TRANSPORT_MODE = stringPreferencesKey("transport_mode")
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val OUTPUT_ROUTE = stringPreferencesKey("output_route")
        val NOTIFICATION_SOUNDS = booleanPreferencesKey("notification_sounds")
        val HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback")
        val MESH_RELAY_ENABLED = booleanPreferencesKey("mesh_relay_enabled")
        val MESH_MAX_HOPS = intPreferencesKey("mesh_max_hops")
        val EXPERIMENTAL_MESH_VOICE = booleanPreferencesKey("experimental_mesh_voice")
        val BATTERY_SAVING_MODE = booleanPreferencesKey("battery_saving_mode")
        val MAX_PTT_DURATION_SEC = intPreferencesKey("max_ptt_duration_sec")
        val SOS_INCLUDE_LOCATION = booleanPreferencesKey("sos_include_location")
        val AUTO_TRUST_KNOWN_PEERS = booleanPreferencesKey("auto_trust_known_peers")
        val BLOCKED_DEVICE_IDS = stringPreferencesKey("blocked_device_ids")
        val TRUSTED_PEERS_JSON = stringPreferencesKey("trusted_peers_json")
    }

    private val json = Json { ignoreUnknownKeys = true }

    val settingsFlow: Flow<UserSettings> = context.echoDataStore.data.map { prefs ->
        UserSettings(
            deviceAlias = prefs[Keys.DEVICE_ALIAS] ?: defaultAlias(),
            transportMode = prefs[Keys.TRANSPORT_MODE]
                ?.let { runCatching { TransportSelectionMode.valueOf(it) }.getOrNull() }
                ?: TransportSelectionMode.AUTOMATIC,
            audioQuality = prefs[Keys.AUDIO_QUALITY]
                ?.let { runCatching { AudioQualityProfile.valueOf(it) }.getOrNull() }
                ?: AudioQualityProfile.BALANCED,
            preferredOutputRoute = prefs[Keys.OUTPUT_ROUTE]
                ?.let { runCatching { AudioOutputRoute.valueOf(it) }.getOrNull() }
                ?: AudioOutputRoute.SPEAKER,
            notificationSoundsEnabled = prefs[Keys.NOTIFICATION_SOUNDS] ?: true,
            hapticFeedbackEnabled = prefs[Keys.HAPTIC_FEEDBACK] ?: true,
            meshRelayEnabled = prefs[Keys.MESH_RELAY_ENABLED] ?: false,
            meshMaxHops = (prefs[Keys.MESH_MAX_HOPS] ?: 2).coerceIn(1, 3),
            experimentalMeshVoiceEnabled = prefs[Keys.EXPERIMENTAL_MESH_VOICE] ?: false,
            batterySavingMode = prefs[Keys.BATTERY_SAVING_MODE] ?: false,
            maxPttDurationSec = (prefs[Keys.MAX_PTT_DURATION_SEC] ?: 30).coerceIn(10, 60),
            sosIncludeLocation = prefs[Keys.SOS_INCLUDE_LOCATION] ?: false,
            autoTrustKnownPeers = prefs[Keys.AUTO_TRUST_KNOWN_PEERS] ?: true
        )
    }

    val trustedPeersFlow: Flow<Map<String, TrustedPeerRecord>> = context.echoDataStore.data.map { prefs ->
        val raw = prefs[Keys.TRUSTED_PEERS_JSON] ?: return@map emptyMap()
        runCatching {
            json.decodeFromString<List<TrustedPeerRecord>>(raw).associateBy { it.deviceId }
        }.getOrDefault(emptyMap())
    }

    val blockedDeviceIdsFlow: Flow<Set<String>> = context.echoDataStore.data.map { prefs ->
        prefs[Keys.BLOCKED_DEVICE_IDS]
            ?.split(",")
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()
    }

    suspend fun getOrCreateLocalDeviceId(): String {
        val existing = context.echoDataStore.data.first()[Keys.DEVICE_ID]
        if (!existing.isNullOrBlank()) return existing
        val generated = generateRandomId()
        context.echoDataStore.edit { prefs ->
            prefs[Keys.DEVICE_ID] = generated
            if (prefs[Keys.DEVICE_ALIAS].isNullOrBlank()) {
                prefs[Keys.DEVICE_ALIAS] = "ECHO-${generated.take(4).uppercase()}"
            }
        }
        return generated
    }

    suspend fun updateSettings(transform: (UserSettings) -> UserSettings) {
        val current = settingsFlow.first()
        val updated = transform(current)
        context.echoDataStore.edit { prefs ->
            prefs[Keys.DEVICE_ALIAS] = updated.deviceAlias.trim().take(24).ifBlank { defaultAlias() }
            prefs[Keys.TRANSPORT_MODE] = updated.transportMode.name
            prefs[Keys.AUDIO_QUALITY] = updated.audioQuality.name
            prefs[Keys.OUTPUT_ROUTE] = updated.preferredOutputRoute.name
            prefs[Keys.NOTIFICATION_SOUNDS] = updated.notificationSoundsEnabled
            prefs[Keys.HAPTIC_FEEDBACK] = updated.hapticFeedbackEnabled
            prefs[Keys.MESH_RELAY_ENABLED] = updated.meshRelayEnabled
            prefs[Keys.MESH_MAX_HOPS] = updated.meshMaxHops.coerceIn(1, 3)
            prefs[Keys.EXPERIMENTAL_MESH_VOICE] = updated.experimentalMeshVoiceEnabled
            prefs[Keys.BATTERY_SAVING_MODE] = updated.batterySavingMode
            prefs[Keys.MAX_PTT_DURATION_SEC] = updated.maxPttDurationSec.coerceIn(10, 60)
            prefs[Keys.SOS_INCLUDE_LOCATION] = updated.sosIncludeLocation
            prefs[Keys.AUTO_TRUST_KNOWN_PEERS] = updated.autoTrustKnownPeers
        }
    }

    suspend fun saveTrustedPeer(record: TrustedPeerRecord) {
        context.echoDataStore.edit { prefs ->
            val existing = prefs[Keys.TRUSTED_PEERS_JSON]?.let { raw ->
                runCatching { json.decodeFromString<List<TrustedPeerRecord>>(raw) }.getOrNull()
            }.orEmpty().associateBy { it.deviceId }.toMutableMap()
            existing[record.deviceId] = record
            prefs[Keys.TRUSTED_PEERS_JSON] = json.encodeToString(existing.values.toList())
        }
    }

    suspend fun removeTrustedPeer(deviceId: String) {
        context.echoDataStore.edit { prefs ->
            val existing = prefs[Keys.TRUSTED_PEERS_JSON]?.let { raw ->
                runCatching { json.decodeFromString<List<TrustedPeerRecord>>(raw) }.getOrNull()
            }.orEmpty().filterNot { it.deviceId == deviceId }
            prefs[Keys.TRUSTED_PEERS_JSON] = json.encodeToString(existing)
        }
    }

    suspend fun clearTrustedPeers() {
        context.echoDataStore.edit { prefs ->
            prefs.remove(Keys.TRUSTED_PEERS_JSON)
        }
    }

    suspend fun blockDevice(deviceId: String) {
        context.echoDataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_DEVICE_IDS]?.split(",")?.filter { it.isNotBlank() }?.toMutableSet()
                ?: mutableSetOf()
            current.add(deviceId)
            prefs[Keys.BLOCKED_DEVICE_IDS] = current.joinToString(",")
        }
    }

    suspend fun unblockDevice(deviceId: String) {
        context.echoDataStore.edit { prefs ->
            val current = prefs[Keys.BLOCKED_DEVICE_IDS]?.split(",")?.filter { it.isNotBlank() }?.toMutableSet()
                ?: mutableSetOf()
            current.remove(deviceId)
            prefs[Keys.BLOCKED_DEVICE_IDS] = current.joinToString(",")
        }
    }

    suspend fun resetAll(): String {
        val freshId = generateRandomId()
        context.echoDataStore.edit { prefs ->
            prefs.clear()
            prefs[Keys.DEVICE_ID] = freshId
            prefs[Keys.DEVICE_ALIAS] = "ECHO-${freshId.take(4).uppercase()}"
        }
        return freshId
    }

    private fun generateRandomId(): String {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun defaultAlias(): String = "ECHO-UNIT"
}
