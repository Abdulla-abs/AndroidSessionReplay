# Architecture

## Layering

```text
composeApp / platform host
        ↓
player-compose
        ↓
replay-core
  ├── model
  ├── decoder
  ├── diff
  ├── timeline
  └── coordinate
```

## Responsibilities

### `shared` / `replay-core`

- Define versioned replay models.
- Decode the file format.
- Validate headers and frame ordering.
- Restore a state from a Full Snapshot and Diffs.
- Maintain a timeline independent of UI.
- Transform recorded coordinates into player coordinates.
- Expose deterministic APIs suitable for unit tests.

### Compose player UI

- Render the current `ReplayState`.
- Own playback controls and user interaction.
- Request state changes from a player controller.
- Never parse raw files directly.

### Platform hosts

- Select files using platform APIs.
- Provide file bytes or streams to the shared decoder.
- Provide platform image loading when required.
- Host the Compose UI.

## Suggested core APIs

```kotlin
interface ReplayDecoder {
    suspend fun decode(source: ReplaySource): Result<ReplayDocument>
}

interface ReplayTimeline {
    fun stateAt(positionMs: Long): ReplayState
}

interface ReplayRendererModel {
    val state: StateFlow<PlayerState>
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    fun setSpeed(speed: Float)
}
```

## State flow

```text
file source → decoder → ReplayDocument → timeline → ReplayState → Compose renderer
```

The decoder must be deterministic and side-effect free. File IO, clock scheduling and UI rendering remain outside the format layer.
