# ADR 0003: KMP Platform Boundaries

## Decision

Replay models, decoding, Diff application, timeline logic and coordinate transforms live in shared KMP code. File pickers, platform image loading and host lifecycle remain platform-specific.

## Rationale

The replay protocol and reconstruction logic should behave identically on Desktop, Android and iOS. Platform APIs should not leak into the file format or timeline layer.

## Consequences

- Shared code can be tested without a UI.
- The Desktop player can be the first complete implementation.
- Platform-specific features must be exposed through small interfaces.
