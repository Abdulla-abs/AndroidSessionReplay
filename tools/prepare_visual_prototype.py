"""Prepare real repository recordings and clearly labeled diagnostic cases."""
import argparse
import base64
import copy
import json
from pathlib import Path
import struct
import subprocess
import zlib


ROOT = Path(__file__).resolve().parents[1]


def png():
    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    rows = b"".join(b"\0" + bytes(v for x in range(64) for v in
                    ((240, 40, 80, 255) if (x // 8 + y // 8) % 2 else (30, 180, 240, 128))) for y in range(64))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 64, 64, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))


def resource_diagnostic():
    def node(ident, kind, bounds, **extra):
        return dict(id=ident, type=kind, left=bounds[0], top=bounds[1], right=bounds[2], bottom=bounds[3],
                    visibility="visible", alpha=1.0, children=[], **extra)
    root = node(1, "container", [0, 0, 320, 480])
    root["children"] = [2]
    parent = node(2, "container", [30, 40, 280, 410], parentId=1)
    parent.update(alpha=0.5, children=[3, 4], backgroundColorArgb=4292927712)
    frames = []
    for t in range(36):
        y = 20 + 5 * t
        images = [node(3, "image", [10, y, 150, y + 140], parentId=2, resourceId="a"),
                  node(4, "image", [160, y + 80, 300, y + 220], parentId=2, resourceId="b")]
        frames.append({"type": "full", "timestampMs": t * 100, "nodes": [copy.deepcopy(root), copy.deepcopy(parent), *images]})
    data = png()
    return {"format": "android-session-replay", "version": 1,
            "header": {"createdAtMs": 0, "screenWidthPx": 320, "screenHeightPx": 480,
                       "density": 1.0, "orientation": "portrait", "recorderVersion": "diagnostic-only"},
            "frames": frames, "events": [],
            "resources": [dict(id=ident, type="image", mimeType="image/png", width=64, height=64,
                               byteSize=len(data), data=base64.b64encode(data).decode()) for ident in ["a", "b"]]}


def prepare(out, serial=None):
    inputs = out / "inputs"
    inputs.mkdir(parents=True, exist_ok=True)
    paths = [("demo", ROOT / "pulled-replays/demo-session.replay", "device-recording"),
             ("legacy", ROOT / "AndroidSessionReplay/session-replay-legacy-smoke/pulled-replays/session.replay", "device-recording")]
    for ext in ("replay", "replay.pb"):
        target = inputs / ("phone." + ext)
        if serial and not target.exists():
            result = subprocess.run(["adb", "-s", serial, "exec-out", "run-as", "fun.abbas.replay", "cat",
                                     "cache/replays/demo-session." + ext], check=True, capture_output=True)
            target.write_bytes(result.stdout)
        if target.exists():
            paths.append(("phone-json" if ext == "replay" else "phone-pb", target, "device-recording"))
    fixture = ROOT / "SessionReplayPlayer/shared/src/commonTest/resources/fixtures"
    for name in ("basic-view", "recycler-scroll", "compose-controls", "mixed-view-compose", "screen-navigation", "privacy-controls"):
        paths.append((name, fixture / "v1" / name / (name + ".replay"), "repository-fixture"))
    paths += [("transparent-overlay", fixture / "v1/transparent-overlay/transparent-overlay.replay", "diagnostic-fixture"),
              ("multi-window", fixture / "v2/minimal-scene/session.replay", "diagnostic-fixture")]
    target = inputs / "diagnostic-resources.replay"
    target.write_text(json.dumps(resource_diagnostic(), ensure_ascii=False), encoding="utf-8")
    paths.append(("diagnostic-resources", target, "synthetic-diagnostic"))
    (out / "cases.json").write_text(json.dumps([
        {"name": name, "source": str(path.resolve()), "provenance": provenance}
        for name, path, provenance in paths], indent=2), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "build/visual-prototype")
    parser.add_argument("--phone-serial", help="Optional: read existing app recordings, never starts a recording")
    args = parser.parse_args()
    prepare(args.out, args.phone_serial)
