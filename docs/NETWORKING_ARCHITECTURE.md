# ECHO Networking & Mesh Architecture

## 1. Modular Transport Abstraction

All transports implement `EchoTransport` (`core/transport/EchoTransport.kt`):

1. **`NearbyTransport`** (Primary): Google Nearby Connections (`Strategy.P2P_CLUSTER` by default, `P2P_POINT_TO_POINT` supported). Checks `GoogleApiAvailability` and fails over cleanly on devices without Google Play Services.
2. **`WifiDirectTransport`**: Android `WifiP2pManager` discovery + group negotiation + framed TCP sockets (`port 45882`). Requires no external router.
3. **`BluetoothTransport`**: Bluetooth Classic RFCOMM (`UUID e540b010-4c6f-4d28-9f0a-7c8d11ec0001`) for audio/data + BLE service UUID `0000EC40-...` beacon discovery. Forces low-bandwidth 16 kHz Opus profile on RFCOMM.
4. **`LocalHotspotTransport`**: Android `WifiManager.startLocalOnlyHotspot` (`port 45883`) + QR credentials (`WIFI:T:WPA;...`) + `WifiNetworkSpecifier` client request without `NET_CAPABILITY_INTERNET`.

Only one hardware transport is active at a time (`TransportManager`) to avoid Wi-Fi/P2P/Hotspot radio conflicts. Automatic fallback is debounced by a 15-second cooldown and **never** uses cellular or internet connections.

## 2. Application-Layer Mesh Networking

Implemented in `core/mesh/MeshRouter.kt`:

- **Opt-In Relaying**: Nodes only forward `MESH_ENVELOPE` packets when `meshRelayEnabled == true`. Battery-saving mode or battery `< 15%` suspends routine relaying while permitting high-priority SOS alerts.
- **Loop Prevention**:
  - Origin check (`originDeviceId != localDeviceId`)
  - Bounded LRU `seenPackets` deduplication cache (`1024` IDs, 60 s window)
  - Strict hop counter (`hopCount + 1 < min(ttl, maxConfiguredHops)`)
- **Topology & Routing**: Periodic `MESH_TOPOLOGY` announcements build a shortest-path `MeshRouteInfo` table distinguishing direct 1-hop peers from 2–3 hop indirect peers, with 45-second route expiration and automatic recomputation on disconnect.
- **Voice Relaying**: Disabled by default and marked **Experimental** (`experimentalMeshVoiceEnabled`), prioritizing direct links for real-time PTT audio.
