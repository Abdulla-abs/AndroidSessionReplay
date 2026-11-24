#!/usr/bin/env python3
"""Run VSC3 recording and recovery checks on a single adb device."""
from __future__ import annotations

import argparse
from pathlib import Path
import re
import subprocess
import time
from uuid import uuid4


PACKAGE = "fun.abbas.replay.v3.smoke"
APK = (
    Path(__file__).resolve().parents[1]
    / "AndroidSessionReplay/replay-v3-smoke/build/outputs/apk/debug/replay-v3-smoke-debug.apk"
)
REPLAY_NAME = r"replay-[\w-]+\.vsc3"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path, help="New directory for recordings and logs")
    parser.add_argument("--apk", type=Path, default=APK)
    parser.add_argument("--disk-full", action="store_true",
                        help="Exercise ENOSPC on the disposable vsc3_enospc AVD only")
    parser.add_argument("--encrypted", action="store_true",
                        help="Use encrypted recording and recovery with --disk-full")
    args = parser.parse_args()
    if args.encrypted and not args.disk_full:
        parser.error("--encrypted requires --disk-full")
    args.output.mkdir(parents=True)
    run_id = uuid4().hex[:12]
    replay_dir = f"files/replays-v3/{run_id}"

    def adb(*command: str) -> bytes:
        result = subprocess.run(
            ["adb", "-s", args.serial, *command], capture_output=True, timeout=45,
        )
        if result.returncode:
            raise RuntimeError(f"adb {command}: {result.stderr.decode(errors='replace').strip()}")
        return result.stdout

    def shell(*command: str) -> str:
        return adb("shell", *command).decode(errors="replace").replace("\r", "").strip()

    def files() -> set[str]:
        return set(shell("run-as", PACKAGE, "ls", replay_dir).splitlines())

    def start(case: str, command: str) -> None:
        shell("am", "force-stop", PACKAGE)
        status = shell(
            "am", "start", "-W", "-n", f"{PACKAGE}/.SmokeActivity",
            "--es", "smoke_cmd", command, "--es", "smoke_run_id", run_id,
            "--es", "smoke_case", case,
        )
        if not re.search(r"^Status:\s+ok$", status, re.MULTILINE):
            raise RuntimeError(status)

    def wait_for(case: str, pattern: str) -> re.Match[str]:
        deadline = time.monotonic() + 15
        tag = f"V3{run_id}{case}"
        log_path = args.output / f"{case}.log"
        while time.monotonic() < deadline:
            log = adb("logcat", "-d", "-v", "raw", f"{tag}:V", "*:S").decode(errors="replace").replace("\r", "")
            log_path.write_text(log, encoding="utf-8")
            match = re.search(pattern, log, re.MULTILINE)
            if match:
                return match
            if re.search(r"^(failed |start Unsupported|recovery Rejected)", log, re.MULTILINE):
                break
            time.sleep(0.3)
        raise RuntimeError(f"{case}: expected {pattern!r}. See {log_path}")

    def pull(name: str, label: str, filename: str | None = None) -> bytes:
        data = adb("exec-out", "run-as", PACKAGE, "cat", f"{replay_dir}/{name}")
        magic = (b"VSC3ENC1", b"VSC3ENC2") if args.encrypted else (b"ASRVSC3\x01", b"ASRVSC3\x02")
        if not data.startswith(magic):
            raise RuntimeError(f"{label}: invalid VSC3 transfer from {name}")
        if label == "limit" and len(data) > 4096:
            raise RuntimeError(f"limit: file exceeds 4096 bytes ({len(data)})")
        (args.output / (filename or f"{label}-{label}.vsc3")).write_bytes(data)
        print(f"{label}: {len(data):,} bytes", flush=True)
        return data

    def disk_full() -> None:
        scratch = f"/data/local/tmp/vsc3-enospc-{run_id}"
        recover_command = "recover-encrypted" if args.encrypted else "recover"
        replay_suffix = ".vsc3.enc" if args.encrypted else ".vsc3"
        start("full", "encrypted-hold" if args.encrypted else "hold")
        wait_for("full", r"^dialog detached$")
        pending, = files()
        if not re.fullmatch(r"replay-[\w-]+" + re.escape(replay_suffix + ".pending"), pending):
            raise RuntimeError(f"Expected an active recording, got {pending}")
        baseline = pull(pending, "baseline", "baseline" + replay_suffix)
        shell("mkdir", scratch)
        try:
            available = int(shell("df", "-k", scratch).splitlines()[-1].split()[3])
            reserve_kib = 32 * 1024
            if not reserve_kib < available <= 8 * 1024 * 1024:
                raise RuntimeError(f"Unexpected free space on test AVD: {available} KiB")
            target_bytes = (available - reserve_kib) * 1024
            chunk_bytes = 512 * 1024 * 1024
            for offset in range(0, target_bytes, chunk_bytes):
                length = min(chunk_bytes, target_bytes - offset)
                shell("fallocate", "-l", str(length), f"{scratch}/fill-{offset // chunk_bytes}")
            pressure = shell(
                f"LC_ALL=C dd if=/dev/zero of={scratch}/tail bs=4096 count=16384 2>&1; df -k {scratch}"
            )
            (args.output / "disk-pressure.log").write_text(pressure + "\n", encoding="utf-8")
            if "No space left on device" not in pressure:
                raise RuntimeError(f"Filler did not reach ENOSPC: {pressure}")
            wait_for("full", rf"^failed Write .*/{re.escape(pending)}\n[\s\S]*?(?:ENOSPC|No space left on device)")
            failure_log = (args.output / "full.log").read_text(encoding="utf-8")
            if len(re.findall(r"^failed ", failure_log, re.MULTILINE)) != 1 or "published " in failure_log:
                raise RuntimeError("ENOSPC must report one failure without publishing")
            if files() != {pending}:
                raise RuntimeError("ENOSPC must leave only the pending recording")
            failed = pull(pending, "failed", "pending" + replay_suffix)
        finally:
            shell(f"rm -f {scratch}/fill-* {scratch}/tail && rmdir {scratch}")
        name = pending.removesuffix(".pending")
        if args.encrypted:
            start("nokey", "recover")
            wait_for("nokey", r"^recovery Rejected\(.*VisualKeyRequired:")
            if files() != {pending}:
                raise RuntimeError("Recovery without a key must retain the encrypted pending file")
        start("recover", recover_command)
        wait_for("recover", rf"^recovery Published\(file=.*?/{re.escape(name)}, completion=RecoveredPartial\)$")
        if files() != {name}:
            raise RuntimeError("ENOSPC recovery must publish only the recovered prefix")
        recovered = pull(name, "recovered", "recovered" + replay_suffix)
        if not failed.startswith(recovered) or not failed.startswith(baseline):
            raise RuntimeError("ENOSPC recovery changed the recorded prefix")
        start("repeat", recover_command)
        wait_for("repeat", r"^recovery finished count=0$")
        if files() != {name}:
            raise RuntimeError("ENOSPC recovery retry changed the recording directory")

    sdk = shell("getprop", "ro.build.version.sdk")
    model = shell("getprop", "ro.product.model")
    if args.disk_full and (
        not re.fullmatch(r"emulator-\d+", args.serial)
        or adb("emu", "avd", "name").decode(errors="replace").splitlines()[0].strip() != "vsc3_enospc"
    ):
        parser.error("--disk-full requires a disposable AVD named vsc3_enospc")
    print(f"{model} API {sdk}, {replay_dir}", flush=True)
    (args.output / "device.txt").write_text(f"model={model}\napi={sdk}\npath={replay_dir}\n", encoding="utf-8")
    adb("install", "-r", str(args.apk))
    try:
        if args.disk_full:
            disk_full()
            return
        for case, reason in (("record", "Stopped"), ("limit", "LimitReached")):
            start(case, case)
            name = wait_for(case, rf"^published {reason} ({REPLAY_NAME})$")[1]
            pull(name, case)

        before = files()
        start("hold", "hold")
        wait_for("hold", r"^dialog detached$")
        shell("am", "force-stop", PACKAGE)
        pending = files() - before
        if len(pending) != 1 or not re.fullmatch(REPLAY_NAME + r"\.pending", next(iter(pending))):
            raise RuntimeError(f"hold: expected one pending replay, got {pending}")
        name = next(iter(pending)).removesuffix(".pending")
        start("recover", "recover")
        wait_for("recover", rf"^recovery Published\(file=.*?/{re.escape(name)}, completion=RecoveredPartial\)$")
        if files() != before | {name}:
            raise RuntimeError("recover: expected pending file to be replaced by the recovered recording")
        pull(name, "recovered")

        before = files()
        start("repeat", "recover")
        wait_for("repeat", r"^recovery finished count=0$")
        start("encrypt", "encrypted-no-provider")
        wait_for("encrypt", r"^encrypted Unsupported$")
        if files() != before:
            raise RuntimeError("recovery retry or unsupported encryption created files")
        print("Idempotent recovery and unsupported encryption verified", flush=True)

        start("write", "write-failure")
        wait_for("write", r"^failed Write null$")
        if files() != before | {"file-instead-of-directory"}:
            raise RuntimeError("write: unexpected replay files")
        print("Write failure reported before file reservation", flush=True)

        before = files()
        start("publish", "publish-failure")
        name = wait_for("publish", rf"^failed Publish .*/({REPLAY_NAME})\.pending$")[1]
        if files() != before | {name, name + ".pending"}:
            raise RuntimeError("publish: expected both the blocker and the pending recording")
        start("collide", "recover-collision")
        wait_for("collide", rf"^recovery Published\(file=.*?/{re.escape(name)}, completion=Finished\(reason=Stopped\)\)$")
        if files() != before | {name}:
            raise RuntimeError("publish recovery: expected the completed recording")
        pull(name, "publish-retry")
    finally:
        shell("am", "force-stop", PACKAGE)


if __name__ == "__main__":
    main()
