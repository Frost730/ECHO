# ECHO Security & Privacy Model

## 1. Privacy by Default

- **No accounts, emails, phone numbers, IMEI, MACs, analytics, ads, cloud storage, or Firebase.**
- **Random Local Identity**: `deviceId` is a 64-bit random hex identifier generated via `SecureRandom` and stored only in local Jetpack DataStore.
- **Ephemeral Messaging & Zero Voice Persistence**: Text messages exist strictly in RAM (`EchoSessionCoordinator`) and are cleared when leaving a channel, stopping a session, or resetting data. Voice audio is streamed directly through memory buffers and never written to disk.
- **Optional SOS GPS**: Location permissions are requested separately only when the user enables GPS coordinates for SOS alerts, using hardware `LocationManager` with zero background tracking.

## 2. Cryptographic Primitives

Implemented in `core/security/EchoCryptoManager.kt` using Google Tink (`com.google.crypto.tink:tink-android`) and Android JCA/Keystore:

- **At-Rest Identity Protection**: Local X25519 private key is encrypted using an Android Keystore `AES-256-GCM` master key (`echo_identity_master_key_v1`).
- **Key Agreement**: Hybrid static + ephemeral **X25519** ECDH (`staticSS || ephSS`).
- **Key Derivation**: **HKDF-SHA-256** deriving directional 256-bit `txKey` / `rxKey` and a deterministic 4-digit Short Authentication String (SAS).
- **Authenticated Encryption**: **AES-256-GCM** with deterministic 96-bit nonces (`epoch || counter`) and explicit Associated Data (`senderId || channelId || context || nonce`).
- **Replay Protection**: 64-packet sliding `ReplayWindow` per `(peer/sender, epoch)`.
- **Key Rotation**: Automatic ephemeral X25519 key rotation every `5000` packets or `15` minutes.

## 3. Security Limitations & Honest Disclosures

- **Open Channels (`CH-01 OPEN`)**: Explicitly labeled `OPEN (UNENCRYPTED)` so users are never misled about broadcast visibility.
- **Protected Group Channels**: Encrypted with a 256-bit symmetric `channelKey` distributed pairwise over E2EE sessions (`CHANNEL_KEY_DIST`). Non-member relay nodes only inspect the routing envelope and cannot decrypt channel payloads. Key revocation relies on owner rotation upon member departure.
- **Google Play Services**: `NearbyTransport` relies on Google Play Services, which may collect its own platform diagnostics independently of ECHO. De-Googled devices automatically use Wi-Fi Direct, Local Hotspot, or Bluetooth RFCOMM without Google Play Services.
- **Ephemeral Deletion**: Clearing local messages removes them from the local device's memory only; it cannot force deletion on remote peers.
