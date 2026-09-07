# ADR 0001: Use Visual Replay

## Decision

The player reconstructs recorded visual states instead of re-running user actions or business logic.

## Context

Re-running actions would depend on network responses, device speed, application state, feature flags and backend data. The same actions would not reliably produce the same screen.

## Consequences

- Replay is deterministic.
- The file must contain enough visual state to render each point in time.
- The player does not need the original application or its dependencies.
- File size and visual fidelity must be managed through structured frames and screenshot fallbacks.
