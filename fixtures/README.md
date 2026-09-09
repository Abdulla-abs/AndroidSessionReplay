# Cross-project Replay fixtures
#
# Contract: SessionReplayPlayer/docs/IMPLEMENTATION_CROSS_PROJECT_FIXTURES.md
# Format freeze: SessionReplayPlayer/docs/FORMAT_COMPATIBILITY.md
#
# Host staging for pulled device outputs before promote:
#   fixtures/.generated/<name>/
#
# Ad-hoc device pulls (gitignored; never commit delivery assets here):
#   fixtures/pulled/
#
# Formal committed fixtures (source of truth):
#   SessionReplayPlayer/shared/src/commonTest/resources/fixtures/v1/<name>/
#
# Device-generated packages (Full Snapshot today):
#   Do not hand-edit .replay contents. Regenerate via Android instrumentation + promote-fixture.ps1.
#
# Synthetic packages (Diff / Recovery / Screenshot-only until Recorder emits them):
#   full-then-diff, diff-recovery, diff-then-late-full, screenshot-only
#   Sourced from SessionReplayPlayer ReplayFixtures; producer.project = SessionReplayPlayer.
