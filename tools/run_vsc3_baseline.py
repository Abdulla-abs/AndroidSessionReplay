#!/usr/bin/env python3
"""Collect isolated, same-workload Protobuf, VSC2 and VSC3 device runs."""

import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import time
from uuid import uuid4


PACKAGE = "fun.abbas.replay.glidetest"
SCENES = ("images", "images-unique", "list", "animation")
MODES = ("none", "protobuf", "vsc2", "vsc3")
FILES = {"protobuf": "recording.replay.pb", "vsc2": "recording.replay.vsc", "vsc3": "recording.vsc3"}
APK_DIR = Path(__file__).resolve().parents[1] / "AndroidSessionReplay/app/build/outputs/apk"
TRACE_CONFIG = """buffers { size_kb: 65536 fill_policy: RING_BUFFER }
duration_ms: 90000
data_sources { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch"
  ftrace_events: "sched/sched_waking"
  ftrace_events: "task/task_newtask"
  ftrace_events: "task/task_rename"
  ftrace_events: "power/cpu_frequency"
  ftrace_events: "power/cpu_idle"
  atrace_categories: "dalvik"
  atrace_categories: "view"
  atrace_categories: "gfx"
  atrace_apps: "fun.abbas.replay.glidetest"
} } }
data_sources { config { name: "linux.process_stats" process_stats_config {
  scan_all_processes_on_start: true
  proc_stats_poll_ms: 500
} } }
data_sources { config { name: "linux.sys_stats" sys_stats_config { cpufreq_period_ms: 100 } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--root", type=Path, required=True, help="New directory for raw results")
    parser.add_argument("--apk-dir", type=Path, help="Directory containing the preserved app and test APKs")
    parser.add_argument("--baseline-apk-dir", type=Path,
                        help="Alternate preserved VSC3 baseline APKs with the current APKs each repeat")
    parser.add_argument("--seconds", type=int, default=12, choices=range(3, 31), metavar="3..30")
    parser.add_argument("--repeats", type=int, default=3)
    parser.add_argument("--scenes", nargs="+", default=SCENES, choices=SCENES)
    parser.add_argument("--modes", nargs="+", default=MODES, choices=MODES)
    parser.add_argument("--perfetto", action="store_true", help="Save a diagnostic trace for each run")
    parser.add_argument("--aligned-frames", action="store_true",
                        help="Use the current test APK for both builds and export per-frame timestamps and stages")
    parser.add_argument("--resume", action="store_true", help="Continue an interrupted matrix in the same directory")
    args = parser.parse_args()
    if args.repeats < 1:
        parser.error("--repeats must be positive")
    if args.baseline_apk_dir and set(args.modes) not in ({"vsc3"}, {"none", "vsc3"}):
        parser.error("--baseline-apk-dir requires vsc3, with optional none")

    def adb(*command, check=True, timeout=30):
        return subprocess.run(["adb", "-s", args.serial, *command], stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, timeout=timeout, check=check).stdout

    def prop(name):
        return adb("shell", "getprop", name).decode().strip()

    sdk = prop("ro.build.version.sdk")
    if sdk != "36":
        raise SystemExit(f"Expected Android 16 (API 36), got {sdk}")
    args.root.mkdir(parents=True, exist_ok=args.resume)
    apks = [APK_DIR / "debug/app-debug.apk", APK_DIR / "androidTest/debug/app-debug-androidTest.apk"]
    if args.apk_dir:
        apks = [args.apk_dir / path.name for path in apks]
    baseline_apks = [args.baseline_apk_dir / path.name for path in apks] if args.baseline_apk_dir else []
    if baseline_apks and args.aligned_frames:
        baseline_apks[1] = apks[1]
    arguments = {key: value for key, value in vars(args).items() if key != "resume"}
    manifest = {"arguments": arguments, "sdk": sdk, "model": prop("ro.product.model"),
                "buildFingerprint": prop("ro.build.fingerprint"), "workload": {"sampleMs": 100, "image": "PNG",
                    "imageMaxEdgePx": 256, "maxInFlightImages": 2},
                "apkSha256": {apk.name: hashlib.sha256(apk.read_bytes()).hexdigest() for apk in apks}, "runs": []}
    manifest_path = args.root / "manifest.json"
    if baseline_apks:
        manifest["baselineApkSha256"] = {apk.name: hashlib.sha256(apk.read_bytes()).hexdigest()
                                         for apk in baseline_apks}
    if args.resume:
        previous = json.loads(manifest_path.read_text(encoding="utf-8"))
        expected = json.loads(json.dumps(manifest, default=str))
        for key in expected.keys() - {"runs", "arguments"}:
            if previous.get(key) != expected[key]:
                raise SystemExit(f"Cannot resume with different {key}")
        prior_args = {"aligned_frames": False, **previous["arguments"]}
        if prior_args != expected["arguments"]:
            raise SystemExit("Cannot resume with different arguments")
        manifest["runs"] = [entry for entry in previous["runs"] if entry.get("status") == "ok"]
        if not all((args.root / entry["name"] / "metrics.json").is_file() for entry in manifest["runs"]):
            raise SystemExit("A completed run is missing metrics")

    def write_manifest():
        manifest_path.write_text(json.dumps(manifest, default=str, indent=2) + "\n", encoding="utf-8")

    write_manifest()
    def install(pair):
        for apk in pair:
            print(adb("install", "-r", "-d", str(apk), timeout=90).decode().strip(), flush=True)

    if not baseline_apks:
        install(apks)
    campaign = uuid4().hex[:10]
    if args.perfetto:
        local_config = args.root / "trace-config.pbtxt"
        local_config.write_text(TRACE_CONFIG, encoding="utf-8")
        remote_config = f"/data/misc/perfetto-configs/replay-{campaign}.pbtxt"
        adb("push", str(local_config), remote_config)
    installed = None
    completed = {(entry["repeat"], entry.get("variant")): 0 for entry in manifest["runs"]}
    for entry in manifest["runs"]:
        completed[entry["repeat"], entry.get("variant")] += 1
    for repeat in range(args.repeats):
        variants = ["baseline", "final"] if repeat % 2 == 0 else ["final", "baseline"]
        if not baseline_apks:
            variants = [None]
        for variant in variants:
            mode_count = 1 if variant == "baseline" else len(args.modes)
            if completed.get((repeat + 1, variant), 0) == len(args.scenes) * mode_count:
                continue
            if variant is not None and installed != variant:
                print(f"INSTALL {variant}", flush=True)
                install(baseline_apks if variant == "baseline" else apks)
                installed = variant
            run_block(repeat, variant, args, adb, campaign, manifest, write_manifest,
                      remote_config if args.perfetto else None)
    if args.perfetto:
        adb("shell", "rm", remote_config)


def run_block(repeat, variant, args, adb, campaign, manifest, write_manifest, remote_config):
    scene_offset = repeat % len(args.scenes)
    scene_order = args.scenes[scene_offset:] + args.scenes[:scene_offset]
    for scene in scene_order:
        mode_offset = (repeat + args.scenes.index(scene)) % len(args.modes)
        modes = args.modes[mode_offset:] + args.modes[:mode_offset]
        for mode in modes:
            if variant == "baseline" and mode == "none":
                continue
            name = f"{scene}-{variant + '-' if variant else ''}{mode}-{repeat + 1}"
            if any(entry["name"] == name for entry in manifest["runs"]):
                continue
            print(f"START {name}", flush=True)
            local = args.root / name
            local.mkdir(exist_ok=args.resume)
            result = {"name": name, "scene": scene, "mode": mode, "repeat": repeat + 1}
            if variant:
                result["variant"] = variant
            manifest["runs"].append(result)
            for attempt in range(1, 3):
                run_id = f"{campaign}-{name}-{attempt}"
                adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
                battery = adb("shell", "dumpsys", "battery").decode(errors="replace")
                (local / f"battery-{attempt}.txt").write_text(battery, encoding="utf-8")
                if args.perfetto:
                    remote_trace = f"/data/misc/perfetto-traces/replay-{run_id}.pftrace"
                    started = adb("shell", "perfetto", "--background-wait", "--txt",
                                  "-c", remote_config, "-o", remote_trace).decode().strip()
                    trace_pid = started.rpartition("\n")[2].strip()
                    if not trace_pid.isdecimal():
                        raise RuntimeError(f"Perfetto did not return a PID: {started}")
                try:
                    log = adb("shell", "am", "instrument", "-w", "-r",
                              "-e", "class", "fun.abbas.replay.performance.VisualBaselineInstrumentedTest",
                              "-e", "scene", scene, "-e", "mode", mode, "-e", "run", run_id,
                              "-e", "seconds", str(args.seconds),
                              "-e", "alignedFrames", str(args.aligned_frames).lower(),
                              PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner", check=False, timeout=100)
                finally:
                    if args.perfetto:
                        adb("shell", "kill", "-TERM", trace_pid, check=False)
                        time.sleep(2)
                        trace = local / f"recording-{attempt}.pftrace"
                        adb("pull", remote_trace, str(trace), timeout=90)
                        adb("shell", "rm", remote_trace)
                (local / f"instrument-{attempt}.log").write_bytes(log)
                if b"OK (1 test)" in log:
                    filenames = ["metrics.json"] + ([FILES[mode]] if mode in FILES else [])
                    for filename in filenames:
                        content = adb("exec-out", "run-as", PACKAGE, "cat", f"files/visual-baseline/{run_id}/{filename}")
                        (local / filename).write_bytes(content)
                    metrics = json.loads((local / "metrics.json").read_bytes())
                    if mode in FILES and (local / FILES[mode]).stat().st_size != metrics["bytes"]:
                        raise RuntimeError(f"Incomplete file transfer: {name}")
                    result.update(attempt=attempt, status="ok")
                    if args.perfetto:
                        result["trace"] = trace.name
                    write_manifest()
                    print(f"DONE  {name}", flush=True)
                    break
                time.sleep(2)
            else:
                result.update(status="failed")
                write_manifest()
                raise RuntimeError(f"{name} failed twice. See {local}")


if __name__ == "__main__":
    main()
