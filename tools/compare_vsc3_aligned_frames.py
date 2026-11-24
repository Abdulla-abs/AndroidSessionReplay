"""Join FrameMetrics to Perfetto frames from the same recording run."""

import argparse
from bisect import bisect_left
import csv
import json
import os
from pathlib import Path
from statistics import mean
import subprocess

from summarize_vsc3_baseline import percentile, write_csv


def join_frames(samples, schedule):
    # First verify the expected timeline timestamp. The actual VSYNC can differ
    # when Choreographer skips pulses, so use it only to disambiguate matches.
    candidates = sorted((int(row["expected_ns"]), index, row) for index, row in enumerate(schedule)
                        if row["expected_ns"] != "[NULL]")
    times = [time for time, _, _ in candidates]
    used = set()
    offset = int(schedule[0]["monotonic_offset_ns"])
    for intended, vsync, *stages in samples:
        target = intended + offset
        left = bisect_left(times, target - 20_000)
        right = bisect_left(times, target + 20_001)
        matches = [(abs(time - target), abs(int(row["start_ns"]) - vsync - offset), row)
                   for time, _, row in candidates[left:right] if row["id"] not in used]
        if not matches:
            continue
        error, _, row = min(matches, key=lambda match: match[:2])
        used.add(row["id"])
        joined = {
            "vsyncId": int(row["vsync_id"]), "intendedNs": intended, "actualVsyncNs": vsync,
            "clockJoinErrorNs": error, "frameWorkMs": sum(stages) / 1e6,
            **{name + "Ms": value / 1e6 for name, value in zip(("input", "animation", "layout", "draw"), stages)},
            **{key.removesuffix("_ns") + "Ms": (int(row[key]) / 1e6 if row[key] != "[NULL]" else None)
               for key in ("wall_ns", "cpu_ns", "runnable_ns", "blocked_ns", "sleeping_ns")},
        }
        for phase in ("draw", "animation", "scroll"):
            cpu, cycles = row[f"{phase}_cpu_ns"], row[f"{phase}_millicycles"]
            joined[phase + "CpuMs"] = int(cpu) / 1e6 if cpu != "[NULL]" else None
            joined[phase + "MillionCycles"] = int(cycles) / 1e9 if cycles != "[NULL]" else None
        yield joined


def summarize(frames, raw):
    threshold = percentile(raw["uiFrameWorkMs"], .95)
    tail = [frame for frame in frames if frame["frameWorkMs"] >= threshold]
    row = {"frames": len(raw["uiFrameWorkMs"]), "matched": len(frames), "matchedTail": len(tail),
           "p95Ms": threshold, "p99Ms": percentile(raw["uiFrameWorkMs"], .99),
           "frameMetricDrops": raw["frameMetricDrops"],
           "maxJoinErrorNs": max(f["clockJoinErrorNs"] for f in frames)}
    for key in ("frameWorkMs", "inputMs", "animationMs", "layoutMs", "drawMs",
                "wallMs", "cpuMs", "runnableMs", "blockedMs", "sleepingMs"):
        values = [frame[key] for frame in tail if frame[key] is not None]
        row["tail_" + key] = mean(values) if values else None
    for phase in ("draw", "animation", "scroll"):
        cpu, cycles = phase + "CpuMs", phase + "MillionCycles"
        matched = [f for f in tail if f[cycles] is not None and f[cpu]]
        row[f"tail_{phase}FrequencySamples"] = len(matched)
        row["tail_" + cpu] = mean(f[cpu] for f in matched) if matched else None
        row["tail_" + cycles] = mean(f[cycles] for f in matched) if matched else None
        row[f"tail_{phase}WeightedMHz"] = (
            1000 * row["tail_" + cycles] / row["tail_" + cpu] if matched else None)
    return row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, required=True)
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[1]
    query = (repo / "tools/vsc3_aligned_frames.sql").read_text(encoding="utf-8")
    env = os.environ.copy()
    if os.name == "nt" and not env.get("PROCESSOR_ARCHITECTURE"):
        env["PROCESSOR_ARCHITECTURE"] = "AMD64"
    manifest = json.loads((args.root / "manifest.json").read_bytes())
    results = []
    for entry in manifest["runs"]:
        if entry.get("status") != "ok":
            continue
        directory = args.root / entry["name"]
        raw = json.loads((directory / "metrics.json").read_bytes())
        output = subprocess.check_output(
            ["python", str(repo / "trace_processor"), "--query-string", query, str(directory / entry["trace"])],
            env=env, text=True)
        (directory / "schedule.csv").write_text(output, encoding="utf-8")
        schedule = list(csv.DictReader(output.splitlines()))
        frames = list(join_frames(raw["frameDetailsNs"], schedule))
        if len(frames) < .95 * len(raw["frameDetailsNs"]):
            raise RuntimeError(f"Poor frame match in {entry['name']}: {len(frames)}/{len(raw['frameDetailsNs'])}")
        write_csv(directory / "aligned-frames.csv", frames)
        results.append({**entry, **summarize(frames, raw)})
    write_csv(args.root / "aligned-summary.csv", results)


if __name__ == "__main__":
    main()
