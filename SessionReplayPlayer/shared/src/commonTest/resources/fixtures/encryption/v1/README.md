# Encryption fixtures v1 (TEST ONLY)

These vectors prove Android Writer and JVM Player share the same ASRENC01 layout.

**WARNING:** Keys in `vector.json` are for automated tests only. Never reuse them for real recordings.

## Payload formats

| Envelope | Inner payload |
|----------|---------------|
| Legacy (no `payload` field) | JSON Format v1 |
| `contentType` JSON + `payload.format=json` | JSON Format v1 |
| `contentType` protobuf + `payload.format=protobuf` | ASRP Protobuf v1 |

Desktop opens all via `ReplayContainerDetector.decodeDocument` + PAK.

## Files

| File / dir | Purpose |
|------------|---------|
| `plaintext.replay` | Inner Replay Format v1 JSON used as plaintext |
| `valid-envelope.replay.enc` | Portable-slot encrypted envelope (flat vector, JSON inner) |
| `android-wire-protobuf.replay.enc` | **Android Writer**-produced ASRENC01 with Protobuf inner (fixed vector keys) |
| `valid-envelope/` | CrossProjectFixtureRunner package (manifest + `.replay.enc`) |
| `vector.json` | Fixed PAK/DEK/nonces (Base64URL) — TEST ONLY |
| `tampered-ciphertext.replay.enc` | Single-bit flip in ciphertext |
| `truncated-tag.replay.enc` | Missing final GCM tag byte |
| `unsupported-version.replay.enc` | Header `version: 99` |

Generate/refresh JSON vectors via Player JVM test helpers or the shared encoder with the fixed material in `vector.json`. `android-wire-protobuf.replay.enc` is refreshed by Android `:session-replay-file:testDebugUnitTest` (`writeCrossProjectAndroidWireProtobufEncFixture`).

Desktop opens it via `CrossProjectFixtureRunnerEncryptionTest.androidWireProtobufEncryptedOpensViaDecodeDocument`.

For **ASRENC02** (chunked AEAD) Android→Player vectors, see [`../v2/`](../v2/).
