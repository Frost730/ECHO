# ECHO — Offline Communications

**ECHO** is a decentralized, serverless, offline-first Android push-to-talk (PTT) walkie-talkie and short-text communication application built in native Kotlin and Jetpack Compose.

ECHO operates **without** internet connectivity, cellular towers, SIM cards, mobile data, external servers, Firebase, cloud accounts, or conventional Wi-Fi routers. It uses smartphone Wi-Fi and Bluetooth radios directly.

> **Note:** ECHO is an offline peer-to-peer local radio communication app. Range depends on device antennas, physical obstacles, and wireless interference. It does not connect to cellular networks, satellites, or emergency services.

---

## Download & Install (Pre-Built APK)

1. Download the latest `.apk` from the repository **[Releases](../../releases)** page (or from the latest workflow run under **[Actions](../../actions)** -> `ECHO-debug-apk` artifact).
2. On your Android phone (`Android 10+`), open the downloaded `.apk` and allow **Install unknown apps** if prompted.
3. Grant Microphone, Bluetooth, Nearby Wi-Fi / Location permissions when ECHO asks.
4. Keep **Wi-Fi ON**, **Bluetooth ON**, and **Location ON**.
   - **Using Local Hotspot mode?** Leave your phone's system **Portable Hotspot / Tethering OFF** — open **Devices -> HOTSPOT -> HOST HOTSPOT (GENERATE QR)** on one phone, and **Devices -> HOTSPOT -> SCAN HOST QR CODE** on teammate phones.

---

## Key Capabilities

- **Multi-Transport Offline Networking**:
  - **Google Nearby Connections**: Primary multi-peer cluster discovery and group voice/text delivery.
  - **Wi-Fi Direct**: Peer-to-peer Wi-Fi discovery and local connections without a router or Google Play Services.
  - **Bluetooth Classic & BLE**: Direct Bluetooth discovery beacons and peer audio/text transport.
  - **Local Hotspot**: Local-only Android hotspot mode with in-app live Camera2 QR scanning, star-host group relay, and automatic offline P2P failover if the host disconnects.
- **Walkie-Talkie Channels (`CH-01 OPEN`..`CH-08 STANDBY`) & Custom Channels**:
  - Half-duplex Push-To-Talk (PTT) floor control, tactical roger/squelch beeps, custom channel discovery beacons, and host approval when joining private channels.
- **Automatic Transport Switching**: Evaluates hardware state, permissions, Google Play Services availability, and link stability without falling back to the internet.
- **Real-Time Half-Duplex PTT Voice & Text**:
  - Low-latency microphone capture and playback with `Opus` (`Concentus`) at 16 kHz / 48 kHz mono (20 ms frames, 12–32 kbps), packet-loss concealment (PLC), and 16-bit PCM fallback.
  - Jitter buffering, duplicate/stale frame handling, deterministic PTT floor arbitration, and real-time audio waveforms.
  - Group and 1-to-1 channel messaging with delivery acknowledgments, quick tactical presets, and QR/URI channel invites.
- **Opt-In Decentralized Mesh Relay**:
  - Multi-hop topology discovery, shortest-path routing, configurable hop limits (1–3 hops), loop prevention, opt-in text relay, and experimental voice relay toggle.
- **Foreground Radio Service**:
  - Persistent status notification with Open & Disconnect actions to keep active sessions running reliably.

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
