# API 19 compatibility plan

The existing artifacts remain API 24+ artifacts. API 19 support is delivered as a
separate, deliberately reduced legacy line.

```text
session-replay-api-base
    ├── session-replay-api          (API 24+: Compose, encryption, multi-window)
    │       └── session-replay-core / session-replay-file / …
    └── session-replay-api-legacy   (API 19: View, plaintext)
            └── session-replay-core-legacy / session-replay-file-legacy / …
```

Shared types (state, privacy, results, errors, `ReplayFile`, …) live in
`session-replay-api-base` (`minSdk 19`). Modern-only surface (Compose capture
scope, encoding, window bindings, Dialog/Popup SPI, encrypted output contract,
and its `SessionReplay` façade) stays in `session-replay-api`. The legacy
façade stays in `session-replay-api-legacy`. Neither façade lives in core; core
only registers the backend via `SessionReplayCoreBootstrap`. The complete
dependency and ABI rules are in [MODULE_ARCHITECTURE.md](MODULE_ARCHITECTURE.md).

## Artifact boundary

```text
session-replay-api-base
session-replay-api-legacy
session-replay-file-legacy
session-replay-core-legacy
session-replay-legacy-smoke
```

The legacy line must not depend on the modern core artifact. It supports View
capture, plaintext replay, integrity checks, and recovery only. Compose capture,
Compose UI dependencies, Android Keystore encryption, and portable encrypted
replay are not part of the API 19 contract.

## Dependency rules

- Keep the current `session-replay-*` modules at minSdk 24.
- Do not put Compose, Activity Compose, RecyclerView, or current AndroidX Core
  dependencies on the legacy runtime classpath.
- Legacy public API must not expose Compose types.
- Legacy file code must not load `java.nio.file.*` or `android.system.Os`.
- Any optional capability unavailable on API 19 must return an explicit
  unsupported result; it must never silently downgrade encrypted output to
  plaintext.

## File publication contract

The legacy writer uses same-directory temporary files, close/flush before
publication, an in-process lock, destination existence checks, and integrity
validation during recovery. `File.renameTo()` is accepted as the API 19
fallback, but the legacy contract does not claim POSIX-level cross-process
move-if-absent atomicity. Failed publication retains the temporary file for
recovery.

`AtomicFileMoves.replace()` must **not** delete an existing final before the new
bytes are published. When a final already exists, legacy uses a sibling `.bak`
move-aside: `final → final.bak`, publish temp, then delete bak; on failure
`final.bak → final` and the temp is retained. An existing `.bak` is first preserved
as `.bak.previous` so a failed publish restores the prior good bak rather than a
corrupt displaced final. If the process dies after `final → final.bak`,
[PendingReplayRecovery] restores bak / bak.previous (temps first, then bak, then
previous). `replace()` refuses to publish while stale backups exist without a final.
Legacy is a **single-process writer**; `moveIfAbsent` never truncates the
destination via `FileOutputStream`.

Default / smoke output directory is `filesDir/replays` (not `cacheDir`).
Smoke can stage a **valid** or **corrupt** pending `.tmp` for force-stop recovery.

## Implementation status

The five modules above are wired in `settings.gradle.kts` (`minSdk 19`):

- `session-replay-api-base` — shared contract for both lines (`minSdk 19`)
- `session-replay-api-legacy` — no Compose types; `ReplayError.Code.Unsupported`; hosts `SessionReplay` façade
- `session-replay-file-legacy` — plaintext I/O; `AtomicFileMoves` via `renameTo` / `.bak` / `.bak.previous` + in-process lock
- `session-replay-core-legacy` — View capture only; no coroutines; Dalvik-safe CAS instead of API 24+ `AtomicInteger.accumulateAndGet`; backend registration only (façade is in api-legacy)
- `session-replay-legacy-smoke` — View-only smoke; `filesDir/replays`; `am start --es smoke_cmd …` automation (`scripts/smoke_api19_device.py`)

Modern `session-replay-*` modules remain `minSdk 24`. `SessionReplay` façade lives in
`session-replay-api` or `session-replay-api-legacy` according to the selected
runtime line; core only implements and registers the backend.

**Device exit criteria PASS** on physical API 19 (Android 4.4.2, `Hi3798MV300H`):
cold start, start/stop plaintext write, valid/corrupt `.tmp` force-stop recovery,
`.bak` / `.bak.previous` restore, idempotent recover, encrypted `Unsupported`
with no `.enc` artifacts.

## Exit criteria

Checklist (API 19 emulator or physical device):

1. [x] Startup + View capture + plaintext write/stop under `filesDir/replays`
2. Process-death recovery:
   - [x] VALID pending `.tmp` → force-stop → relaunch → Recovered
   - [x] CORRUPT pending `.tmp` → force-stop → relaunch → Ignored/Rejected, temp retained
   - [x] Orphan `.bak` / `.bak.previous` restore
3. [x] Idempotent second recovery; encrypted entry returns `Unsupported` (no plaintext downgrade)
4. [x] APK `minSdk=19`; no Compose / RecyclerView / AndroidX Core / coroutines on legacy runtime

Modern API 24+ build/test results must remain unchanged.

## Release readiness

The API 19 line was validated on physical Android 4.4.2 hardware
(`Hi3798MV300H`). The automated smoke driver is
`session-replay-legacy-smoke/scripts/smoke_api19_device.py`; it launches cases
with `am start --es smoke_cmd` to avoid TV overlay interference with UI
automation.

Release status: **ready for artifact publication**. This applies only to the
legacy artifacts; the modern API 24+ contract is unchanged.
