#!/usr/bin/env python3
"""Build manifest.json / expected.json from a real Recorder .replay (host-side)."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import sys
import time
import uuid
from pathlib import Path

NAME_RE = re.compile(r"^[a-z0-9]+(?:-[a-z0-9]+)*$")


def fail(kind: str, fixture_id: str, message: str) -> None:
    print(f"{kind}: fixtureId={fixture_id} — {message}", file=sys.stderr)
    sys.exit(1)


def full_frames(doc: dict) -> list[dict]:
    return [f for f in doc.get("frames", []) if f.get("type") == "full"]


def first_ts_with_text(doc: dict, text: str) -> int | None:
    for frame in full_frames(doc):
        for node in frame.get("nodes", []):
            if node.get("text") == text:
                return int(frame["timestampMs"])
    return None


def assert_non_decreasing(doc: dict, fixture_id: str) -> None:
    prev = -1
    for i, frame in enumerate(doc.get("frames", [])):
        ts = int(frame["timestampMs"])
        if ts < prev:
            fail("ContractFailed", fixture_id, f"frame[{i}] timestamp decreased")
        prev = ts
    prev = -1
    for i, event in enumerate(doc.get("events", [])):
        ts = int(event["timestampMs"])
        if ts < prev:
            fail("ContractFailed", fixture_id, f"event[{i}] timestamp decreased")
        prev = ts


def build_for_scenario(name: str, doc: dict) -> tuple[dict, dict]:
    fixture_id = f"v1/{name}"
    event_types = {e["type"] for e in doc.get("events", [])}
    full_count = len(full_frames(doc))

    if name == "basic-view":
        required = ["recordingStarted", "click", "scroll", "recordingStopped"]
        minimum = 3
        missing = [e for e in required if e not in event_types]
        if missing:
            fail("ContractFailed", fixture_id, f"missing events={missing}")
        if full_count < minimum:
            fail("ContractFailed", fixture_id, f"fullSnapshots={full_count} minimum={minimum}")
        initial = first_ts_with_text(doc, "Dynamic text: 0")
        after = first_ts_with_text(doc, "Dynamic text: 1")
        if initial is None or after is None:
            fail("ContractFailed", fixture_id, "missing Dynamic text checkpoints")
        expected = {
            "fixtureId": fixture_id,
            "checkpoints": [
                {
                    "name": "initial",
                    "positionMs": initial,
                    "requiredNodeTexts": ["Dynamic text: 0"],
                },
                {
                    "name": "after-text-change",
                    "positionMs": after,
                    "requiredNodeTexts": ["Dynamic text: 1"],
                },
            ],
            "requiredEventTypes": ["click", "scroll"],
            "forbiddenPlainTexts": [],
        }
    elif name == "pause-resume":
        required = [
            "recordingStarted",
            "recordingPaused",
            "recordingResumed",
            "recordingStopped",
        ]
        minimum = 3
        missing = [e for e in required if e not in event_types]
        if missing:
            fail("ContractFailed", fixture_id, f"missing events={missing}")
        if full_count < minimum:
            fail("ContractFailed", fixture_id, f"fullSnapshots={full_count} minimum={minimum}")
        paused = next(e["timestampMs"] for e in doc["events"] if e["type"] == "recordingPaused")
        resumed = next(e["timestampMs"] for e in doc["events"] if e["type"] == "recordingResumed")
        expected = {
            "fixtureId": fixture_id,
            "checkpoints": [
                {
                    "name": "before-pause",
                    "positionMs": paused,
                    "requiredNodeTexts": ["Dynamic text: 0"],
                },
                {
                    "name": "after-resume",
                    "positionMs": resumed,
                    "requiredNodeTexts": ["Dynamic text: 0"],
                },
            ],
            "requiredEventTypes": ["recordingPaused", "recordingResumed"],
            "forbiddenPlainTexts": [],
        }
    elif name == "privacy-edit-text":
        required = ["recordingStarted", "recordingStopped"]
        minimum = 2
        missing = [e for e in required if e not in event_types]
        if missing:
            fail("ContractFailed", fixture_id, f"missing events={missing}")
        if full_count < minimum:
            fail("ContractFailed", fixture_id, f"fullSnapshots={full_count} minimum={minimum}")
        has_edit = any(
            n.get("type") == "editText"
            for f in full_frames(doc)
            for n in f.get("nodes", [])
        )
        if not has_edit:
            fail("ContractFailed", fixture_id, "missing editText nodes")
        for forbidden in ("secret-password", "plain-secret-value"):
            raw = json.dumps(doc, ensure_ascii=False)
            if forbidden in raw:
                fail("PrivacyFailed", fixture_id, "forbidden plaintext present")
        end_at = int(doc["frames"][-1]["timestampMs"]) if doc.get("frames") else 0
        expected = {
            "fixtureId": fixture_id,
            "checkpoints": [
                {
                    "name": "final",
                    "positionMs": end_at,
                    "requiredNodeTypes": ["editText"],
                }
            ],
            "requiredEventTypes": [],
            "forbiddenPlainTexts": ["secret-password", "plain-secret-value"],
        }
    elif name == "recycler-scroll":
        required = ["recordingStarted", "scroll", "recordingStopped"]
        minimum = 3
        missing = [e for e in required if e not in event_types]
        if missing:
            fail("ContractFailed", fixture_id, f"missing events={missing}")
        if full_count < minimum:
            fail("ContractFailed", fixture_id, f"fullSnapshots={full_count} minimum={minimum}")
        initial = first_ts_with_text(doc, "Item 1")
        after_text = None
        after = None
        for candidate in ("Item 20", "Item 18", "Item 15", "Item 12"):
            ts = first_ts_with_text(doc, candidate)
            if ts is not None:
                after_text = candidate
                after = ts
                break
        if initial is None or after is None or after_text is None:
            fail("ContractFailed", fixture_id, "missing Item 1 / post-scroll item checkpoints")
        expected = {
            "fixtureId": fixture_id,
            "checkpoints": [
                {
                    "name": "initial-list",
                    "positionMs": initial,
                    "requiredNodeTexts": ["Item 1"],
                    "requiredScreenId": "MainActivity",
                },
                {
                    "name": "after-scroll",
                    "positionMs": after,
                    "requiredNodeTexts": [after_text],
                    "requiredScreenId": "MainActivity",
                },
            ],
            "requiredEventTypes": ["scroll"],
            "forbiddenPlainTexts": [],
        }
    elif name == "screen-navigation":
        required = ["recordingStarted", "activityChanged", "recordingStopped"]
        minimum = 4
        missing = [e for e in required if e not in event_types]
        if missing:
            fail("ContractFailed", fixture_id, f"missing events={missing}")
        if full_count < minimum:
            fail("ContractFailed", fixture_id, f"fullSnapshots={full_count} minimum={minimum}")

        def first_ts_with_screen(screen_id: str) -> int | None:
            for frame in full_frames(doc):
                if frame.get("screenId") == screen_id:
                    return int(frame["timestampMs"])
            return None

        home = first_ts_with_screen("MainActivity")
        detail = first_ts_with_screen("DetailActivity")
        if home is None or detail is None:
            fail("ContractFailed", fixture_id, "missing MainActivity / DetailActivity Full")
        home_return = None
        for frame in full_frames(doc):
            if frame.get("screenId") == "MainActivity" and int(frame["timestampMs"]) > detail:
                home_return = int(frame["timestampMs"])
                break
        if home_return is None:
            fail("ContractFailed", fixture_id, "missing return-to-Main Full")
        expected = {
            "fixtureId": fixture_id,
            "checkpoints": [
                {
                    "name": "home",
                    "positionMs": home,
                    "requiredNodeTexts": ["Screen: Home"],
                    "requiredScreenId": "MainActivity",
                },
                {
                    "name": "detail",
                    "positionMs": detail,
                    "requiredNodeTexts": ["Screen: Detail"],
                    "requiredScreenId": "DetailActivity",
                },
                {
                    "name": "home-return",
                    "positionMs": home_return,
                    "requiredNodeTexts": ["Screen: Home"],
                    "requiredScreenId": "MainActivity",
                },
            ],
            "requiredEventTypes": ["activityChanged"],
            "forbiddenPlainTexts": [],
        }
    else:
        fail("ContractFailed", fixture_id, f"unknown scenario {name}")

    assert_non_decreasing(doc, fixture_id)
    if doc.get("format") != "android-session-replay" or int(doc.get("version", -1)) != 1:
        fail("ContractFailed", fixture_id, "format/version must be android-session-replay v1")

    manifest = {
        "fixtureId": fixture_id,
        "format": doc["format"],
        "version": int(doc["version"]),
        "producer": {
            "project": "AndroidSessionReplay",
            "recorderVersion": doc["header"]["recorderVersion"],
            "scenario": name,
        },
        "replayFile": f"{name}.replay",
        "requirements": {
            "minimumFullSnapshots": minimum,
            "requiredEvents": required,
            "timestampsNonDecreasing": True,
        },
    }
    return manifest, expected


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--name", required=True)
    parser.add_argument("--replay", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--promote", action="store_true")
    parser.add_argument("--replace", action="store_true")
    parser.add_argument(
        "--repo-root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
    )
    args = parser.parse_args()

    if not NAME_RE.match(args.name):
        fail("ContractFailed", f"v1/{args.name}", "invalid fixture name")
    if not args.replay.is_file() or args.replay.stat().st_size <= 0:
        fail("GenerationFailed", f"v1/{args.name}", "replay missing or empty")

    doc = json.loads(args.replay.read_text(encoding="utf-8"))
    manifest, expected = build_for_scenario(args.name, doc)

    args.out.mkdir(parents=True, exist_ok=True)
    target_replay = args.out / f"{args.name}.replay"
    if args.replay.resolve() != target_replay.resolve():
        shutil.copy2(args.replay, target_replay)
    replay_bytes = target_replay.read_bytes()
    summary = {
        "fixtureId": manifest["fixtureId"],
        "scenario": args.name,
        "status": "ok",
        "runId": str(uuid.uuid4()),
        "generatedAtMs": int(time.time() * 1000),
        "deviceFingerprint": "host-build-fixture-artifacts",
        "recorderVersion": manifest["producer"]["recorderVersion"],
        "replaySha256": hashlib.sha256(replay_bytes).hexdigest(),
        "replayBytes": len(replay_bytes),
        "frameCount": len(doc.get("frames", [])),
        "eventCount": len(doc.get("events", [])),
        "deviceOutputDir": "host-side",
    }
    (args.out / "manifest.json").write_text(
        json.dumps(manifest, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (args.out / "expected.json").write_text(
        json.dumps(expected, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    (args.out / "summary.json").write_text(
        json.dumps(summary, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    print(f"Wrote {args.out} runId={summary['runId']}")

    if args.promote:
        formal = (
            args.repo_root
            / "SessionReplayPlayer"
            / "shared"
            / "src"
            / "commonTest"
            / "resources"
            / "fixtures"
            / "v1"
            / args.name
        )
        if formal.exists() and not args.replace:
            fail("ContractFailed", f"v1/{args.name}", "formal fixture exists; pass --replace")
        if formal.exists():
            shutil.rmtree(formal)
        formal.mkdir(parents=True)
        shutil.copy2(target_replay, formal / f"{args.name}.replay")
        shutil.copy2(args.out / "manifest.json", formal / "manifest.json")
        shutil.copy2(args.out / "expected.json", formal / "expected.json")
        print(f"Promoted to {formal}")


if __name__ == "__main__":
    main()
