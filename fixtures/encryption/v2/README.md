# Encryption fixtures v2 (TEST ONLY)

These vectors prove Android Writer and JVM Player share the same **ASRENC02** chunked AEAD layout
(nonce derivation, per-chunk AAD, key-slot AAD with `ASRENC02` magic).

**WARNING:** Keys in `vector.json` are for automated tests only. Never reuse them for real recordings.

## Files

| File | Purpose |
|------|---------|
| `vector.json` | Fixed PAK/DEK/nonces (Base64URL) — TEST ONLY (same bytes as v1, V2 AAD domain) |
| `android-wire-json.replay.enc` | **Android Writer** ASRENC02 + JSON Format v1 inner |
| `android-wire-protobuf.replay.enc` | **Android Writer** ASRENC02 + ASRP Protobuf v1 inner |

Refresh via Android `:session-replay-file:testDebugUnitTest` —
`writeCrossProjectAndroidWireAsrenc02EncFixtures`.

Desktop opens them via `CrossProjectFixtureRunnerEncryptionTest.androidWireAsrenc02*`.
