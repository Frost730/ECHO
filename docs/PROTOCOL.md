# ECHO Communication Protocol Specification (`v1`)

Implemented in `core/protocol/EchoProtocol.kt` and `core/protocol/ControlPayloads.kt`.

## 1. Binary Wire Frame Layout

Every packet transmitted over Nearby Connections, Wi-Fi Direct TCP sockets, Bluetooth RFCOMM, or Local Hotspot TCP sockets uses a big-endian length-checked binary frame:

| Offset | Size | Field | Description |
|---|---|---|---|
| `0` | 2 bytes | `Magic` | `0x45`, `0x43` (`"EC"`) |
| `2` | 1 byte | `Version` | `0x01` (`PROTOCOL_VERSION`) |
| `3` | 1 byte | `PacketType` | Message type discriminator |
| `4` | 4 bytes | `PayloadLength` | `uint32` bounded `0 <= len <= 65536` |
| `8` | `N` bytes | `Payload` | Type-specific binary or UTF-8 JSON body |

Frames failing magic, version, packet type, or length bounds checks are immediately dropped and logged.

## 2. Packet Types

- `0x01 HELLO`: Device ID, alias, X25519 static & ephemeral public keys, supported codecs (`OPUS16`, `OPUS48`, `PCM16`), relay opt-in flag, supported transports.
- `0x03 AUTH_CONFIRM`: Confirms Short Authentication String (SAS) / Nearby digit verification.
- `0x10 PTT_REQUEST`, `0x11 PTT_GRANT`, `0x12 PTT_BUSY`, `0x13 PTT_RELEASE`: Half-duplex floor-control arbitration with deterministic coordinator election and lease timeout.
- `0x20 AUDIO_FRAME`: Compact binary header (`codecCode`, `uint32 seq`, `int64 timestampMs`, `channelId`, `senderId`, `encryptedFlag`, `keyEpoch`, `audioBytes`).
- `0x30 TEXT_MESSAGE`, `0x31 TEXT_ACK`: Ephemeral text messaging envelope and delivery acknowledgement.
- `0x40 CHANNEL_SYNC`, `0x41 CHANNEL_KEY_DIST`: Channel metadata synchronization and pairwise-encrypted protected group key distribution.
- `0x50 SOS_ALERT`, `0x51 SOS_ACK`, `0x52 SOS_CANCEL`: Emergency assistance broadcast, explicit acknowledgement, and sender cancellation.
- `0x60 MESH_TOPOLOGY`, `0x61 MESH_ENVELOPE`: Neighbor table dissemination and multi-hop forwarding wrapper with `packetId`, `hopCount`, and `ttl`.
- `0x70 PING`, `0x71 PONG`: Link latency (RTT) measurement.
- `0x72 KEY_ROTATE`: Ephemeral X25519 key ratchet trigger.
- `0x7F DISCONNECT`: Graceful session termination.
