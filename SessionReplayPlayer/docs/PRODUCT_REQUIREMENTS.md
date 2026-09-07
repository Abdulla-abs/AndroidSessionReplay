# Product Requirements

## Goal

Provide a lightweight multiplatform player that opens `.replay` files exported by the Android recorder and reproduces the recorded visual state on a timeline.

## In scope

- Open a local `.replay` file.
- Render structured UI nodes: containers, text, images, backgrounds and basic states.
- Apply Full Snapshots and Diff Frames.
- Display touch, click and scroll events.
- Play, pause, seek and change playback speed.
- Support Desktop first, then Android and iOS hosts.
- Show loading, decoding and corruption errors clearly.

## Out of scope

- Re-running the original application.
- Replaying network requests or business actions.
- Editing the recording.
- Recording another application.
- Promising pixel-perfect output for unsupported custom Canvas content.

## Primary user flow

```text
Open file → Decode metadata → Show first Full Snapshot → Play or seek → Inspect events/nodes
```

## MVP acceptance criteria

- A valid JSON replay file can be opened on Desktop.
- A recording with at least three snapshots can be played in timestamp order.
- Seeking reconstructs the nearest Full Snapshot and following Diffs.
- Click markers are displayed at the correct relative coordinates.
- Unsupported or corrupt files show a recoverable error state.
- Core decoding tests run without a UI or platform runtime.
