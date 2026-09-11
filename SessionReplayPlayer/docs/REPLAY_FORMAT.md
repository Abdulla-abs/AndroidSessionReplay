# Replay File Format

> 本文档保留作为设计背景和演进说明。当前冻结的 v1 协议以 [REPLAY_FORMAT_V1.md](REPLAY_FORMAT_V1.md) 为准；多窗口 Format v2 见 [REPLAY_FORMAT_V2.md](REPLAY_FORMAT_V2.md)。

## Design goals

- Versioned and forward-compatible.
- Debuggable during MVP.
- Recoverable after a damaged Diff Frame.
- Independent from Android View classes.
- Able to represent structured frames, events and screenshot keyframes.

## Top-level structure

```text
ReplayFile
├── Header
├── Metadata
├── Resources
└── Timeline
    ├── FullSnapshot
    ├── DiffFrame
    ├── Event
    └── ScreenshotFrame
```

## Header

Required fields:

- `format`: `android-session-replay`
- `version`: integer format version
- `createdAtMs`
- `screenWidthPx`, `screenHeightPx`
- `density`
- `orientation`
- `recorderVersion`

## Node model

Each node should contain:

- stable `id`
- `parentId`
- `type`
- child order
- `left`, `top`, `right`, `bottom`
- `visibility`
- `alpha`, `translationX`, `translationY`
- text and content description, subject to masking
- interaction flags
- scroll position
- visual flags and resource references

## Frame rules

- A Full Snapshot is self-contained.
- A Diff Frame references the previous valid state.
- A Full Snapshot must be emitted when a page/window changes.
- A periodic Full Snapshot should be emitted every 5–10 seconds.
- The final frame should be a Full Snapshot when possible.
- Unknown Diff operations must fail the current segment, not the entire file.

## Event model

Events use monotonic `timestampMs` relative to recording start. Initial event types:

- `touchDown`, `touchUp`
- `click`
- `scroll`
- `activityChanged`
- `windowChanged`
- `recordingStarted`, `recordingPaused`, `recordingResumed`, `recordingStopped`

## Compatibility

The decoder must reject unknown major versions with a readable error. Unknown optional fields and event types should be ignored when safe. Every frame should carry enough metadata to report its failure location.

The detailed initial implementation plan for the shared model, JSON decoder and Full Snapshot timeline is documented in [IMPLEMENTATION_REPLAY_CORE.md](IMPLEMENTATION_REPLAY_CORE.md).
