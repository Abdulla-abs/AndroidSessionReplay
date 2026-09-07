# Player Specification

## Player states

```text
Idle → Loading → Ready → Playing
                       ↘ Paused
                       ↘ Completed
Loading → Error
```

The UI must keep the last valid frame visible when a later frame fails to decode.

## Controls

- Play/pause.
- Seek by dragging the timeline.
- Playback speeds: 0.25x, 0.5x, 1x, 2x, 4x.
- Jump to start/end.
- Toggle touch and scroll markers.
- Toggle node bounds and labels.
- Fit recording to viewport.

## Seeking

1. Find the nearest Full Snapshot at or before the target time.
2. Restore that snapshot.
3. Apply Diffs in timestamp order until the target.
4. Apply events whose timestamp is visible at the target.
5. Render the resulting state.

## Timing

Playback follows recorded timestamps, not the number of frames. If frames were dropped during recording, the player keeps the original time gaps.

## Error behavior

- Invalid header: show file-format error.
- Unsupported major version: show compatibility error.
- Damaged Diff: jump to the next Full Snapshot and show a non-blocking warning.
- Missing resource: render a placeholder and keep playback running.
