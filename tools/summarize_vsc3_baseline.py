#!/usr/bin/env python3
"""Summarize repeated baseline runs and quantify image arrival on a 20-ms grid."""

import argparse
import base64
import csv
from hashlib import sha256
import json
import math
from pathlib import Path
import re
from statistics import median
from struct import unpack_from

from visual_live_decode import chunks, decode


MIB = 1024**2


def percentile(values, fraction):
    ordered = sorted(values)
    return ordered[math.ceil(fraction * len(ordered)) - 1]


def vsc2_rows(file, duration_ms):
    document = decode(file.read_bytes())
    for resource in document["resources"]:
        data = base64.b64decode(resource["data"], validate=True)
        assert resource["mimeType"] == "image/png" and data.startswith(b"\x89PNG\r\n\x1a\n"), file
        assert 1 <= resource["width"] <= 256 and 1 <= resource["height"] <= 256, file
    states = []
    for frame in document["frames"]:
        images = [n for w in frame["windows"] for n in w["nodes"] if n["type"] == "image"]
        states.append((frame["timestampMs"], len(images), sum(n.get("resourceId") is not None for n in images)))
    times = list(range(0, duration_ms + 1, 20))
    if times[-1] != duration_ms:
        times.append(duration_ms)
    position = -1
    for time_ms in times:
        while position + 1 < len(states) and states[position + 1][0] <= time_ms:
            position += 1
        yield (time_ms, *(states[position][1:] if position >= 0 else (0, 0)))


def resource_usage(file, mode):
    data = file.read_bytes()
    sizes = []
    unique = {}
    events = 0
    if mode == "vsc2":
        for kind, body in chunks(data):
            if kind == 2:
                metadata_size, = unpack_from(">I", body)
                image = body[4 + metadata_size:]
                if image:
                    sizes.append(len(image))
                    unique[sha256(image).digest()] = len(image)
            elif kind == 3:
                batch = json.loads(body)
                events += len(batch) if isinstance(batch, list) else 1
    else:
        assert data.startswith((b"ASRVSC3\x01", b"ASRVSC3\x02")), file
        offset = 8
        while offset < len(data):
            kind, codec, _, size, _ = unpack_from(">BBIII", data, offset)
            offset += 14
            if kind == 1:
                assert codec == 0 and data.startswith(b"\x89PNG\r\n\x1a\n", offset), file
                width, height = unpack_from(">II", data, offset + 16)
                assert 1 <= width <= 256 and 1 <= height <= 256, file
                sizes.append(size)
                unique[sha256(data[offset:offset + size]).digest()] = size
            elif kind == 4:
                events += 1
            offset += size
        assert offset == len(data), file
    return {"resourceCount": len(sizes), "resourceBytes": sum(sizes),
            "repeatedResourceBytes": sum(sizes) - sum(unique.values()), "eventCount": events}


def arrival(rows):
    assert rows and all(0 <= ready <= total for _, total, ready in rows)
    first = next((time for time, _, ready in rows if ready), None)
    complete = next((time for time, total, ready in rows if total and total == ready), None)
    visible_ms = ready_ms = 0
    for (time, total, ready), (next_time, _, _) in zip(rows, rows[1:]):
        duration = max(0, next_time - max(time, 2_000))
        visible_ms += total * duration
        ready_ms += ready * duration
    return {"firstImageMs": first, "firstCompleteMs": complete,
            "coverageAfter2sPercent": 100 * ready_ms / visible_ms if visible_ms else None,
            "lastImages": rows[-1][1], "lastReadyImages": rows[-1][2],
            "peakVisibleImages": max(total for _, total, _ in rows)}


def read(path):
    return json.loads(path.read_bytes())


def measure(root, entry):
    run = root / entry["name"]
    raw = read(run / "metrics.json")
    before, after = raw["runtimeBefore"], raw["runtimeAfter"]
    elapsed_s = raw["workloadMs"] / 1000
    result = {"scene": raw["scene"], "mode": raw["mode"], "repeat": entry["repeat"], "workloadMs": raw["workloadMs"],
              "mainUiP50Ms": percentile(raw["uiFrameWorkMs"], .50),
              "frameIntervalP50Ms": percentile(raw["frameIntervalsMs"], .50),
              "mainUiP95Ms": percentile(raw["uiFrameWorkMs"], .95), "mainUiP99Ms": percentile(raw["uiFrameWorkMs"], .99),
              "frameIntervalP95Ms": percentile(raw["frameIntervalsMs"], .95), "frameIntervalP99Ms": percentile(raw["frameIntervalsMs"], .99),
              "frameSamples": len(raw["uiFrameWorkMs"]), "frameMetricDrops": raw["frameMetricDrops"],
              "processCpuMsPerSec": raw["processCpuMs"] / elapsed_s, "mainCpuMsPerSec": raw["mainCpuMs"] / elapsed_s,
              "peakPssMiB": max(item["pssKb"] for item in raw["memory"]) / 1024,
              "peakJavaMiB": max(item["javaBytes"] for item in raw["memory"]) / MIB,
              "peakNativeMiB": max(item["nativeBytes"] for item in raw["memory"]) / MIB}
    if "variant" in entry:
        result["variant"] = entry["variant"]
    if "art.gc.bytes-allocated" in before and "art.gc.bytes-allocated" in after:
        result["javaAllocatedMiB"] = (int(after["art.gc.bytes-allocated"]) - int(before["art.gc.bytes-allocated"])) / MIB
    for runtime_key, column in (("art.gc.gc-count", "gcCount"), ("art.gc.gc-time", "gcMs"),
                                ("art.gc.blocking-gc-count", "blockingGcCount"),
                                ("art.gc.blocking-gc-time", "blockingGcMs")):
        if before.get(runtime_key) is not None and after.get(runtime_key) is not None:
            result[column] = int(after[runtime_key]) - int(before[runtime_key])
    battery = (run / f"battery-{entry['attempt']}.txt").read_text(encoding="utf-8")
    if match := re.search(r"^\s+temperature: (\d+)", battery, re.MULTILINE):
        result["batteryTemperatureC"] = int(match[1]) / 10
    if raw["mode"] == "none":
        return result
    result.update({key: raw[key] for key in ("bytes", "durationMs", "frames", "queuePeak", "queueCapacity", "dropped",
                                            "queuePeakBytes", "queueCapacityBytes", "samples", "maxSampleGapMs",
                                            "peakImagesInFlight", "peakImageCacheBytes", "reusedImageBindings",
                                            "rejectedCritical", "finalizeMs") if key in raw})
    result["kibPerSec"] = raw["bytes"] / 1024 / (raw["durationMs"] / 1000)
    timeline = run / "image-timeline.json"
    if raw["mode"] == "vsc2":
        recording = run / "recording.replay.vsc"
        rows = list(vsc2_rows(recording, raw["durationMs"]))
        timeline.write_text(json.dumps(rows, separators=(",", ":")) + "\n", encoding="utf-8")
        result.update(resource_usage(recording, "vsc2"))
    else:
        rows = read(timeline)
        usage = (resource_usage(run / "recording.vsc3", "vsc3") if raw["mode"] == "vsc3"
                 else read(run / "recording-counts.json"))
        result.update(usage)
    result.update(arrival(rows))
    result["nonResourceBytes"] = raw["bytes"] - result["resourceBytes"]
    if raw["scene"] != "list" and result["firstImageMs"] is None:
        raise ValueError(f"{entry['name']} recorded no resolvable images")
    return result


def aggregate(runs):
    grouped = {}
    for run in runs:
        grouped.setdefault((run["scene"], run["mode"], run.get("variant")), []).append(run)
    summaries = []
    for (scene, mode, variant), group in grouped.items():
        row = {"scene": scene, "mode": mode, "runs": len(group)}
        if variant:
            row["variant"] = variant
        for key in group[0]:
            if key in ("scene", "mode", "repeat", "variant"):
                continue
            values = [r[key] for r in group if r.get(key) is not None]
            if not values:
                row[key] = None
            elif key in ("queuePeak", "queuePeakBytes", "peakImagesInFlight", "peakImageCacheBytes", "maxSampleGapMs"):
                row[key] = max(values)
            elif key in ("dropped", "frameMetricDrops", "rejectedCritical"):
                row[key] = sum(values)
            else:
                row[key] = median(values)
                if variant and key.startswith(("mainUiP", "frameIntervalP")):
                    row[key + "Min"] = min(values)
                    row[key + "Max"] = max(values)
        if mode != "none":
            row["completeRuns"] = sum(r["firstCompleteMs"] is not None for r in group)
        summaries.append(row)
    return summaries


def write_csv(path, rows):
    columns = list(dict.fromkeys(key for row in rows for key in row))
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.DictWriter(stream, columns)
        writer.writeheader()
        writer.writerows(rows)


def paired_latency(runs):
    metrics = ("mainUiP50Ms", "mainUiP95Ms", "mainUiP99Ms",
               "frameIntervalP50Ms", "frameIntervalP95Ms", "frameIntervalP99Ms")
    final = {(row["scene"], row["repeat"]): row for row in runs
             if row["variant"] == "final" and row["mode"] == "vsc3"}
    return [
        {"scene": row["scene"], "repeat": row["repeat"], **{
            key + "FinalMinusBaseline": final[row["scene"], row["repeat"]][key] - row[key]
            for key in metrics
        }}
        for row in runs if row["variant"] == "baseline"
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    args = parser.parse_args()
    manifest = read(args.root / "manifest.json")
    expected = len(manifest["arguments"]["scenes"]) * len(manifest["arguments"]["modes"]) * manifest["arguments"]["repeats"]
    if "baselineApkSha256" in manifest:
        expected += len(manifest["arguments"]["scenes"]) * manifest["arguments"]["repeats"]
    if len(manifest["runs"]) != expected or any(entry.get("status") != "ok" for entry in manifest["runs"]):
        raise SystemExit("The run matrix is incomplete")
    runs = [measure(args.root, entry) for entry in manifest["runs"]]
    summary = aggregate(runs)
    write_csv(args.root / "runs.csv", runs)
    write_csv(args.root / "summary.csv", summary)
    if "baselineApkSha256" in manifest:
        write_csv(args.root / "paired-latency.csv", paired_latency(runs))
    (args.root / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(f"Summarized {len(runs)} runs into {len(summary)} groups")


if __name__ == "__main__":
    main()
