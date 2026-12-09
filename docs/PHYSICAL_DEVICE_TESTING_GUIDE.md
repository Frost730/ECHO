# ECHO Physical-Device Testing Guide

Because offline wireless communication (Nearby Connections, Wi-Fi Direct, Bluetooth Classic RFCOMM, Local-Only Hotspot, AudioRecord/AudioTrack acoustic path, and 3-device mesh relaying) cannot be truthfully simulated in a single-device or emulator environment, use **2 or 3 physical Android 10+ smartphones** to execute the following verification protocol.

---

## 1. Pre-Test Isolation Setup (All Devices)

1. Remove SIM cards (or enable **Airplane Mode**, then manually turn **Wi-Fi ON** and **Bluetooth ON**).
2. Confirm **Mobile Data** is OFF and **Wi-Fi is NOT connected** to any router/internet access point.
3. Install `app\build\outputs\apk\debug\app-debug.apk` via `adb install -r` or direct APK install.
4. Launch **ECHO** on all devices and grant Microphone, Bluetooth, and Nearby Wi-Fi permissions when prompted.

---

## 2. Two-Device Direct Voice & Authentication Tests

### Test A — Nearby Connections Discovery & Matching-Digit Pairing
1. On **Device A** and **Device B**, verify Settings -> Transport Mode = `Automatic` (or `Nearby Connections`).
2. Tap **START** on the Radio tab on both devices.
3. Open **Devices** tab; confirm each device discovers the other's alias.
4. Tap **CONNECT** on Device A.
5. Verify both devices show matching 4-character authentication digits in the **AWAITING_VERIFICATION** card.
6. Confirm match on both devices -> status changes to **AUTHENTICATED** and Radio state becomes **READY** (green).

### Test B — Half-Duplex Live PTT Voice & Concurrent Request Arbitration
1. Select `CH-01 OPEN` on both devices.
2. Press and hold the central PTT button on **Device A** and speak continuously.
   - Expected: Device A shows **TRANSMITTING** (bright green) with live microphone waveform and timer; Device B immediately plays live audio as it arrives (**RECEIVING**, blue) without waiting for release.
3. While Device A holds PTT, press PTT on **Device B**.
   - Expected: Device B enters **CHANNEL BUSY** (amber), plays busy tone, and does NOT interrupt Device A.
4. Release PTT on **Device A** -> both return to **READY** immediately; Device A stops recording immediately.

### Test C — Background & Screen-Lock Operation
1. Minimize ECHO on **Device B** and lock its screen.
2. Verify persistent foreground notification displays `ECHO • CH-01 CH-01 OPEN` with peer count and **Open** / **Disconnect** actions.
3. Transmit on **Device A** -> verify **Device B** receives and plays voice while locked.

### Test D — Incoming Call / Audio Focus Interruption
1. While **Device A** is transmitting (or if tested with cellular enabled on a test SIM), trigger an incoming call or media focus hijack.
2. Expected: ECHO immediately halts microphone capture and releases `AudioRecord`.

---

## 3. Alternative Transport & Fallback Tests

1. **Google Play Services Unavailable / Manual Mode**:
   - Switch Settings -> Transport Mode to **Wi-Fi Direct** on both devices, tap **SCAN**, connect, verify 4-digit X25519 SAS match, and test PTT + text.
2. **Bluetooth RFCOMM Fallback**:
   - Switch Transport Mode to **Bluetooth**, pair devices if needed, verify 16 kHz Opus low-bandwidth voice and text.
3. **Local-Only Hotspot Mode**:
   - On Device A, select **Local Hotspot** -> verify SSID, passphrase, and QR code appear with `(NO INTERNET)`.
   - On Device B, open **Devices -> HOTSPOT**, enter SSID/passphrase (or scan Wi-Fi QR and tap **CONNECT TO GATEWAY**), verify X25519 SAS match, and verify PTT voice & text.
4. **Automatic Fallback**:
   - In `Automatic` mode, disable Nearby / toggle Wi-Fi temporarily and verify clean recovery or fallback without crashing and without falling back to the internet.

---

## 4. Channels, Ephemeral Text, SOS, & Mesh (3 Devices)

### Test E — Protected E2EE Group Channel & Ephemeral Cleanup
1. Create a private protected group channel on **Device A**.
2. Share the E2EE channel key with **Device B** (via Devices/Channel Management or QR/Invite URI).
3. Send text and PTT voice; verify **Device B** decrypts and displays `E2EE` badge, while a non-member **Device C** cannot decrypt the protected channel content.
4. Tap **ONLINE -> Stop Session** on Device A -> verify all in-memory messages are cleared immediately.

### Test F — Emergency SOS Broadcast & Acknowledgement
1. Hold **HOLD 3S FOR LOCAL SOS BROADCAST** on **Device A** for 3.0 seconds.
2. Verify **Device B** plays the SOS alert tone and shows the SOS banner with sender alias and timestamp (plus GPS coordinates only if consented).
3. Tap **ACKNOWLEDGE** on Device B -> verify Device A displays `ACK by: <Device B alias>`.
4. Tap **CANCEL SOS** on Device A -> verify cancellation propagates.

### Test G — Three-Device Mesh Relay (`A <-> B <-> C`)
1. Place **Device A** and **Device C** out of direct radio range of each other (verified by 0 direct connection between A and C), with **Device B** positioned in the middle.
2. Enable **Opt-in Mesh Relaying** on **Device B** (and disable it first to verify negative test: A->C must NOT relay when B has relay OFF!).
3. Open **Mesh** tab on Device A -> verify Device B appears as `1H` (solid line, `RELAY`) and Device C appears as `2H` (dashed line).
4. Send a text message and SOS alert from A to C -> verify delivery via B (`2H`), then disconnect B to verify route expiration and cleanup on A.
