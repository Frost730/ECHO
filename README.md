# ECHO — Offline Communications

**ECHO** is a decentralized, serverless, offline-first Android push-to-talk (PTT) walkie-talkie and short-text communication application built in native Kotlin and Jetpack Compose.

ECHO operates **without** internet connectivity, cellular towers, SIM cards, mobile data, external servers, Firebase, cloud accounts, or conventional Wi-Fi routers. It uses smartphone Wi-Fi and Bluetooth radios directly.

> **Important Safety Notice:** ECHO is a peer-to-peer local radio-link application. Communication range depends on smartphone antennas, physical obstacles, and wireless interference. ECHO does **not** contact emergency services, cellular networks, or satellites, and must not be used as a replacement for certified emergency communication equipment.

---

## Download & Install (Pre-Built APK)

1. Download the latest `.apk` from the repository **[Releases](../../releases)** page (or from the latest workflow run under **[Actions](../../actions)** -> `ECHO-debug-apk` artifact).
2. On your Android phone (`Android 10+`), open the downloaded `.apk` and allow **Install unknown apps** if prompted.
3. Grant Microphone, Bluetooth, Nearby Wi-Fi / Location permissions when ECHO asks.
4. Keep **Wi-Fi ON**, **Bluetooth ON**, and **Location ON**.
   - **Using Local Hotspot mode?** Leave your phone's system **Portable Hotspot / Tethering OFF** — open **Devices -> HOTSPOT -> HOST HOTSPOT (GENERATE QR)** on one phone, and **Devices -> HOTSPOT -> SCAN HOST QR CODE** on teammate phones.

---

## Key Capabilities

- **Four Real Hardware Offline Transports**:
  - `NearbyTransport` (Primary): Google Nearby Connections (`P2P_CLUSTER` for multi-peer groups) with matching digit verification and batched multi-peer audio delivery.
  - `WifiDirectTransport`: Android `WifiP2pManager` peer discovery, group owner/client negotiation, and local TCP sockets (no router or Google Play Services required).
  - `BluetoothTransport`: Insecure Bluetooth Classic RFCOMM sockets secured by ECHO's X25519 + SAS layer + BLE discovery beacon advertising/scanning.
  - `LocalHotspotTransport`: Android `startLocalOnlyHotspot()` (strictly local-only, no internet routing) with in-app live Camera2 QR scanning, star-host relay across clients, and automatic offline P2P failover if the host drops.
- **Walkie-Talkie Channels (`CH-01 OPEN`..`CH-08 STANDBY`) + Custom Public & Private E2EE Channels**:
  - Half-duplex Push-To-Talk floor control (`PttFloorController`), tactical roger/squelch beeps, custom channel discovery beacons, host approval for Private E2EE channels, and host key rotation on member leave/removal.
- **Intelligent Automatic Transport Manager**: Evaluates hardware state, permissions, Google Play Services availability, and radio reliability with switch cooldown debouncing. Never falls back to the internet.
- **Real-Time Half-Duplex PTT & Opus Voice Engine**:
  - `AudioRecord` + `AudioTrack` low-latency streaming with `NoiseSuppressor` and `AutomaticGainControl` (when supported by device hardware).
  - RFC 6716 Opus (`Concentus`) at 16 kHz / 48 kHz mono (20 ms frames, 12–32 kbps) with packet-loss concealment (PLC) and 16-bit PCM fallback.
  - Bounded `JitterBuffer`, sequence tracking, stale/duplicate frame rejection, deterministic PTT floor-control arbitration, and real microphone/playback waveforms.
- **Channels & In-Memory Text**:
  - Open and E2EE-protected group channels, private 1-to-1 E2EE channels, QR/URI channel invites, ownership transfer, and in-memory-only session messaging with ACKs and quick tactical presets.
- **Opt-In Decentralized Mesh Networking**:
  - Multi-hop topology discovery, shortest-path route table, TTL/hop limits (1–3 hops), duplicate suppression, loop prevention, opt-in relay consent, and experimental voice relay toggle.
- **Security & Privacy by Default**:
  - Random ephemeral local device ID (no IMEI, phone number, or accounts).
  - Hybrid static + ephemeral X25519 key agreement, HKDF-SHA-256 directional keys, AES-256-GCM authenticated encryption, 64-packet sliding replay window, and Android Keystore wrapping for the local private key.
- **Background Foreground Service**:
  - Persistent radio status notification with Open & Disconnect actions and `connectedDevice|microphone` foreground service types.

---

## Development Environment & Build Instructions

- **Minimum SDK**: Android 10 (API 29)
- **Target / Compile SDK**: Android 16 (API 36)
- **JDK**: JDK 17 / JDK 21 (bytecode target JVM 17)
- **Gradle**: Wrapper `8.14.3` | **AGP**: `8.13.2` | **Kotlin**: `2.4.21`

### Build Debug APK (Windows)

```powershell
.\gradlew.bat assembleDebug
```

Output APK path:
`app\build\outputs\apk\debug\app-debug.apk`

### Install via ADB

```powershell
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### Run Unit Tests & Lint

```powershell
.\gradlew.bat testDebugUnitTest lintDebug
```

### Release Build & Secure Signing Instructions

Release builds have minification (`R8`) and resource shrinking enabled in `app/build.gradle.kts`. Never commit keystore files or credentials to version control (`.gitignore` excludes `*.jks` and `*.keystore`).

1. Generate a release keystore outside the repo:
   ```powershell
   keytool -genkey -v -keystore C:\secure\echo-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias echo-release
   ```
2. Configure a `signingConfigs { create("release") { ... } }` block reading credentials from environment variables (`ECHO_KEYSTORE_PATH`, `ECHO_STORE_PASS`, `ECHO_KEY_ALIAS`, `ECHO_KEY_PASS`) or a git-ignored `keystore.properties`.
3. Build with `.\gradlew.bat assembleRelease`.
