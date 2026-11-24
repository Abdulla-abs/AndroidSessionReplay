#!/usr/bin/env python3
"""Run the native VSC3 long-recording fixture on one adb device."""
from __future__ import annotations

import argparse
import csv
from pathlib import Path
import re
import subprocess
import time


PACKAGE = "fun.abbas.replay.v3.smoke"
APK = (
    Path(__file__).resolve().parents[1]
    / "AndroidSessionReplay/replay-v3-smoke/build/outputs/apk/debug/replay-v3-smoke-debug.apk"
)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path, help="New directory for the recording and samples")
    parser.add_argument("--apk", type=Path, default=APK)
    parser.add_argument("--seconds", type=int, default=720, choices=range(5, 3601), metavar="5..3600")
    args = parser.parse_args()
    args.output.mkdir(parents=True)

    def adb(*command: str) -> bytes:
        return subprocess.run(
            ["adb", "-s", args.serial, *command], capture_output=True, check=True, timeout=30,
        ).stdout

    def shell(*command: str) -> str:
        return adb("shell", *command).decode(errors="replace")

    model = shell("getprop", "ro.product.model").strip()
    sdk = shell("getprop", "ro.build.version.sdk").strip()
    (args.output / "device.txt").write_text(f"model={model}\napi={sdk}\nseconds={args.seconds}\n", encoding="utf-8")
    print(f"{model} API {sdk}, recording for {args.seconds}s", flush=True)
    adb("install", "-r", str(args.apk))
    shell("am", "force-stop", PACKAGE)
    start = shell(
        "am", "start", "-W", "-n", f"{PACKAGE}/.SmokeActivity",
        "--es", "smoke_cmd", "long", "--ei", "smoke_seconds", str(args.seconds),
    )
    if "Status: ok" not in start:
        raise RuntimeError(start)
    pid = shell("pidof", PACKAGE).strip()
    if not pid.isdecimal():
        raise RuntimeError(f"Expected one process for {PACKAGE}, got {pid!r}")

    def read_log() -> str:
        return adb("logcat", "-d", "--pid", pid, "-s", "Vsc3Smoke", "AndroidRuntime").decode(errors="replace")

    def meminfo() -> dict[str, int]:
        raw = shell("dumpsys", "meminfo", pid)
        with (args.output / "meminfo.txt").open("a", encoding="utf-8") as trace:
            trace.write(f"\n[{time.monotonic() - launched:.2f}s]\n{raw}")
        fields = {
            "total_pss_kib": r"TOTAL PSS:\s*(\d+)",
            "total_rss_kib": r"TOTAL RSS:\s*(\d+)",
            "swap_pss_kib": r"TOTAL SWAP(?: PSS| \(KB\)):\s*(\d+)",
            "java_kib": r"Java Heap:\s*(\d+)",
            "native_kib": r"Native Heap:\s*(\d+)",
        }
        return {key: int(match[1]) for key, pattern in fields.items() if (match := re.search(pattern, raw))}

    launched = time.monotonic()
    started = None
    published = None
    next_sample = launched
    deadline = launched + args.seconds + 90
    seen_log = set()
    columns = ["elapsed_s", "phase", "total_pss_kib", "total_rss_kib", "swap_pss_kib", "java_kib", "native_kib"]
    with (args.output / "memory.csv").open("w", newline="", encoding="utf-8") as memory, \
         (args.output / "device.log").open("w", encoding="utf-8") as transcript:
        writer = csv.DictWriter(memory, columns)
        writer.writeheader()
        while time.monotonic() < deadline:
            now = time.monotonic()
            log = read_log()
            for line in log.splitlines():
                if line not in seen_log:
                    seen_log.add(line)
                    transcript.write(line + "\n")
            transcript.flush()
            if started is None and "long started" in log:
                started = now
                next_sample = now
            match = re.search(r"long published (\w+) (replay-[\w-]+\.vsc3)", log)
            if match and published is None:
                published = now
                next_sample = now
                reason, name = match.groups()
                recording = adb("exec-out", "run-as", PACKAGE, "cat", f"files/replays-v3/{name}")
                if not recording.startswith((b"ASRVSC3\x01", b"ASRVSC3\x02")):
                    raise RuntimeError("Invalid recording transfer")
                (args.output / "long.vsc3").write_bytes(recording)
                print(f"Published {reason}, {len(recording):,} bytes", flush=True)
                if reason != "Stopped":
                    raise RuntimeError(f"Unexpected terminal reason: {reason}")
                final = re.search(r"long final diagnostics=VisualRecordingDiagnostics\(([^)]+)\)", log)
                if final is None:
                    raise RuntimeError("Missing final recorder diagnostics")
                stats = {name: int(value) for name, value in re.findall(r"(\w+)=(\d+)", final[1])}
                if not (0 < stats["peakQueueItems"] <= 32 and 0 < stats["peakQueueBytes"] <= 8 * 1024 * 1024
                        and 0 < stats["peakImagesInFlight"] <= 2):
                    raise RuntimeError(f"Queue or image task count outside its budget: {stats}")
            if "long failed" in log or "FATAL EXCEPTION" in log:
                raise RuntimeError(f"Device recording failed. See {args.output / 'device.log'}")
            if now >= next_sample:
                phase = "finished" if published else "recording" if started else "warmup"
                values = meminfo()
                if "total_pss_kib" not in values:
                    raise RuntimeError("Missing total PSS in dumpsys meminfo")
                elapsed = now - started if started is not None else now - launched
                writer.writerow({"elapsed_s": f"{elapsed:.2f}", "phase": phase, **values})
                memory.flush()
                next_sample = now + (5 if phase == "warmup" else 15)
            if published is not None and now - published >= 16:
                return
            time.sleep(1)
    raise RuntimeError(f"Timed out waiting for publication. See {args.output / 'device.log'}")


if __name__ == "__main__":
    main()
