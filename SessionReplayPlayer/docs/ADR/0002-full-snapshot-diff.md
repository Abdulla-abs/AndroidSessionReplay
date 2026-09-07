# ADR 0002: Use Full Snapshots, Diffs and Events

## Decision

The format combines periodic Full Snapshots, node-level Diff Frames and independent interaction/lifecycle Events.

## Rationale

Full Snapshots enable recovery and seeking. Diffs reduce file size. Events preserve user interaction context without being required to reconstruct the UI.

## Rules

- Full Snapshot on page/window changes.
- Periodic Full Snapshot every 5–10 seconds.
- Final Full Snapshot when possible.
- A damaged Diff only affects the current segment.
