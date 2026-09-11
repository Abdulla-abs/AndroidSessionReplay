# Recorder SDK module architecture

## Purpose

The SDK maintains two runtime lines: a reduced API 19 line and a modern API
24+ line. They share only stable recording contracts. Platform capabilities and
implementations stay in their respective line so that modern dependencies never
leak into an API 19 application.

```text
session-replay-api-base                         minSdk 19
    shared states, privacy, results, errors, ReplayFile, recovery result, ids
    |
    +-- session-replay-api                        minSdk 24
    |     modern config/output/SPI, encryption port (output + key provider),
    |     SessionReplay facade
    |     +-- session-replay-core
    |     |     lifecycle and capture orchestration, backend registration
    |     |     +-- session-replay-file
    |     |           writers, default encryption impl, recovery, integrity
    |     +-- session-replay-fragment             optional Fragment integration
    |
    +-- session-replay-api-legacy                 minSdk 19
          legacy config/output/SPI, SessionReplay facade
          +-- session-replay-core-legacy
          |     View-only capture and backend registration
          +-- session-replay-file-legacy
                plaintext writer, recovery, integrity
```

`session-replay-protocol` is a separate JVM artifact shared by the modern
writer and Player. It owns the protobuf wire schema and framing; it is not a
public Android facade and is intentionally absent from the API 19 line.

## Dependency and ABI rules

- `session-replay-api-base` is the common ABI. It must remain `minSdk 19` and
  must not depend on AndroidX, Compose, coroutines, protobuf, crypto
  implementations, `java.nio.file`, or `android.system.Os`.
- `session-replay-api` and `session-replay-api-legacy` each own the
  `SessionReplay` facade and their line-specific SPI. A host chooses exactly
  one of them; both facades intentionally use the same Kotlin package name.
- Core modules implement and register their backend through
  `SessionReplayInstaller`. The facade soft-loads the corresponding Bootstrap
  class with `Class.forName`, so API modules have no compile-time dependency on
  core.
- A public signature in either API module may expose only its own API types or
  types from `session-replay-api-base`. File/core implementation types must not
  escape the ABI.
- `session-replay-fragment` re-exports `session-replay-api` only. It has a
  runtime implementation dependency on `session-replay-core` for backend
  registration and must not expose core or file types in its public API.

## Encryption boundary

`session-replay-api` owns the encryption **port**: `ReplayEncryptedOutput`,
`ReplayPortableKeyProvider`, and `ReplayPortableKeyMaterial`. These types carry
the stable parameters core needs (output path, portable key acquisition, local
recovery policy).

`session-replay-file` supplies the default implementation
(`EncryptedReplayOutput`, `ReplayPortableKey`, envelope writers, Android
Keystore). Core consumes the API port only and must not cast to or require the
file concrete type. Alternate key providers or output strategies can implement
the API contracts without changing core.

Encryption is deliberately not part of the API 19 line. Requests for an
unavailable capability must return `Unsupported`; they must never produce a
plaintext fallback.

## Runtime bootstrap

```text
host Application.onCreate()
  -> SessionReplay.initialize(...)
  -> Class.forName(SessionReplayCoreBootstrap)
  -> SessionReplayInstaller.register(...)
  -> SessionReplayInstaller.create(...)
  -> backend.initialize()
```

This keeps the host-facing API independent of recorder implementations while
allowing the existing core artifacts to remain the runtime dependency that
provides capture and file writing.

## Format boundary

Android runtime compatibility and replay-file compatibility are independent.
The API 19 line may continue to read/write its supported legacy replay data;
it does not require the modern runtime or protobuf protocol. Format versioning
and Player reader policy are defined in `SessionReplayPlayer/docs/FORMAT_COMPATIBILITY.md`.

