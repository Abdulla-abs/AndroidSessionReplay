# Encryption fixtures v1 (TEST ONLY)

These vectors prove Android Writer and JVM Player share the same ASRENC01 layout.

**WARNING:** Keys in `vector.json` are for automated tests only. Never reuse them for real recordings.

## Files

| File / dir | Purpose |
|------------|---------|
| `plaintext.replay` | Inner Replay Format v1 JSON used as plaintext |
| `valid-envelope.replay.enc` | Portable-slot encrypted envelope (flat vector) |
| `valid-envelope/` | CrossProjectFixtureRunner package (manifest + `.replay.enc`) |
| `vector.json` | Fixed PAK/DEK/nonces (Base64URL) — TEST ONLY |
| `tampered-ciphertext.replay.enc` | Single-bit flip in ciphertext |
| `truncated-tag.replay.enc` | Missing final GCM tag byte |
| `unsupported-version.replay.enc` | Header `version: 99` |

Generate/refresh via Player JVM test helpers or the shared encoder with the fixed material in `vector.json`.
