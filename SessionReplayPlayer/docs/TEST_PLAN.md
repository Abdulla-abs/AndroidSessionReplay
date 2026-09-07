# Test Plan

## Unit tests in `commonTest`

- Header parsing and version validation.
- JSON decoding.
- Full Snapshot restoration.
- Add/remove/update Diff operations.
- Timeline ordering and timestamp gaps.
- Seek reconstruction from the nearest Full Snapshot.
- Coordinate scaling and letterboxing.
- Unknown optional fields.
- Damaged Diff recovery.
- Missing resource placeholders.

## Platform tests

- Desktop file picker opens a replay file.
- Android host supplies a file to shared decoding.
- iOS host launches and displays the shared player.
- Platform image loading fails gracefully.

## Compose UI tests

- Loading, ready, playing, paused, completed and error states.
- Play/pause and speed controls.
- Timeline seeking.
- Bounds and event overlay toggles.
- Inspector selection.

## Golden tests

Use fixed replay fixtures to verify:

- basic node layout
- text placement
- click marker position
- Full + Diff rendering
- screenshot keyframe rendering
- viewport scaling

Every format change must add or update a fixture and a compatibility test.
