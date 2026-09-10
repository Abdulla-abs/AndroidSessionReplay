#!/usr/bin/env python3
"""API 19 legacy smoke device verification via am start --es smoke_cmd."""
from __future__ import annotations

import subprocess
import sys
import time

PKG = "fun.abbas.replay.legacy.smoke"
ACTIVITY = f"{PKG}/.MainActivity"
DATA = f"/data/data/{PKG}"
REPLAY_DIR = f"{DATA}/files/replays"
STATUS_FILE = f"{DATA}/files/smoke_status.txt"


def adb(*args: str, check: bool = True) -> str:
    r = subprocess.run(
        ["adb", *args],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    out = (r.stdout or "") + (r.stderr or "")
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {args} -> {r.returncode}: {out}")
    return out


def su_args(*parts: str) -> str:
    return adb("shell", "su", "0", *parts, check=False)


def su_sh(script: str) -> str:
    return adb("shell", "su", "0", "sh", "-c", script, check=False)


def cmd(smoke_cmd: str) -> None:
    adb(
        "shell",
        "am",
        "start",
        "-n",
        ACTIVITY,
        "--es",
        "smoke_cmd",
        smoke_cmd,
        check=False,
    )
    time.sleep(1.0)


def force_stop() -> None:
    adb("shell", "am", "force-stop", PKG, check=False)


def launch() -> None:
    adb("shell", "am", "start", "-n", ACTIVITY, check=False)
    time.sleep(2.5)


def status(timeout: float = 6.0) -> str:
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        last = su_args("cat", STATUS_FILE).strip()
        if last and "No such" not in last and "can't open" not in last.lower():
            return last
        time.sleep(0.4)
    return last


def wait_status(substr: str, timeout: float = 8.0) -> str:
    deadline = time.time() + timeout
    last = ""
    while time.time() < deadline:
        last = status(timeout=1.0)
        if substr.lower() in last.lower():
            return last
        time.sleep(0.4)
    return last


def list_replays() -> list[str]:
    out = su_args("ls", REPLAY_DIR)
    names: list[str] = []
    for line in out.splitlines():
        line = line.strip()
        if not line or line.startswith("ls:") or "No such" in line:
            continue
        if line in {"acct", "cache", "data", "system", "proc", "dev"}:
            continue
        names.append(line.split()[-1] if " " in line else line)
    print("--- replays ---", names)
    return names


def clear_replays() -> None:
    # toolbox rm on this API 19 image rejects combined -rf; delete entries explicitly.
    listing = su_args("ls", REPLAY_DIR)
    for line in listing.splitlines():
        name = line.strip().split()[-1] if line.strip() else ""
        if not name or name in {".", ".."}:
            continue
        path = f"{REPLAY_DIR}/{name}"
        su_args("rm", "-f", path)
        su_args("rm", "-r", path)
    su_args("mkdir", "-p", REPLAY_DIR)


def copy_as_root(src_name: str, dst_name: str) -> None:
    src = f"{REPLAY_DIR}/{src_name}"
    dst = f"{REPLAY_DIR}/{dst_name}"
    print(su_args("cp", src, dst))
    print(su_args("rm", "-f", src))
    print("--- after copy ---", list_replays())


def step(title: str) -> None:
    print(f"\n=== {title} ===")


def main() -> int:
    results: list[tuple[str, bool, str]] = []

    step("Cold start")
    force_stop()
    clear_replays()
    launch()
    s0 = status()
    print("STATUS:", s0)
    results.append(("cold_start", "Idle" in s0, s0))

    step("Start / Stop")
    cmd("start")
    time.sleep(1.0)  # allow delayed onResume smoke_cmd
    s1 = wait_status("Recording", 12)
    if "Recording" not in s1:
        s1 = wait_status("Start failed", 3)
    print("STATUS:", s1)
    time.sleep(1.5)
    cmd("stop")
    time.sleep(1.0)
    s2 = wait_status("Stopped", 12)
    if "Stopped" not in s2:
        s2 = wait_status("Stop failed", 3)
    print("STATUS:", s2)
    names = list_replays()
    finals = [n for n in names if n.endswith(".replay") and ".tmp" not in n and ".bak" not in n]
    ok = "Recording" in s1 and ("Stopped" in s2 or bool(finals))
    results.append(("start_stop", ok, f"{s1} => {s2}; {names}"))

    step("VALID tmp force-stop recovery")
    clear_replays()
    launch()
    cmd("stage_valid")
    s3 = wait_status("Staged VALID", 4)
    print("STATUS:", s3)
    names = list_replays()
    force_stop()
    time.sleep(1)
    launch()
    time.sleep(1.5)
    cmd("recover")
    s4 = wait_status("Recovered", 8)
    if "Recovered" not in s4:
        s4 = wait_status("Recover", 4)
    print("STATUS:", s4)
    names = list_replays()
    ok = ("Recovered" in s4) or ("smoke-valid.replay" in names and "smoke-valid.replay.tmp" not in names)
    results.append(("valid_tmp_recovery", ok, f"{s3} => {s4}; {names}"))

    step("CORRUPT tmp force-stop recovery")
    clear_replays()
    launch()
    cmd("stage_corrupt")
    wait_status("Staged CORRUPT", 4)
    force_stop()
    time.sleep(1)
    launch()
    time.sleep(1.5)
    cmd("recover")
    s5 = wait_status("Ignored", 8)
    if "Ignored" not in s5:
        s5 = wait_status("Recover", 4)
    print("STATUS:", s5)
    names = list_replays()
    ok = "smoke-corrupt.replay.tmp" in names and "smoke-corrupt.replay" not in names
    results.append(("corrupt_tmp_recovery", ok, f"{s5}; {names}"))

    step("bak orphan recovery")
    clear_replays()
    launch()
    cmd("stage_bak")
    s = wait_status("Staged bak", 4)
    print("STATUS:", s)
    names = list_replays()
    force_stop()
    launch()
    time.sleep(1.5)
    cmd("recover")
    s6 = wait_status("Recovered", 8)
    if "Recovered" not in s6:
        s6 = wait_status("Recover", 4)
    print("STATUS:", s6)
    names = list_replays()
    ok = "orphan.replay" in names and "orphan.replay.bak" not in names
    results.append(("bak_orphan_recovery", ok, f"{s6}; {names}"))

    step("Idempotent recovery")
    before = list_replays()
    cmd("recover")
    time.sleep(2)
    s7 = status()
    after = list_replays()
    ok = before == after and "orphan.replay" in after
    results.append(("idempotent_recovery", ok, f"{s7}; {after}"))

    step("bak.previous recovery")
    clear_replays()
    launch()
    cmd("stage_bak_previous")
    wait_status("Staged bak", 4)
    force_stop()
    launch()
    time.sleep(1.5)
    cmd("recover")
    s8 = wait_status("Recovered", 8)
    if "Recovered" not in s8:
        s8 = wait_status("Recover", 4)
    print("STATUS:", s8)
    names = list_replays()
    ok = "prev.replay" in names and "prev.replay.bak.previous" not in names
    results.append(("bak_previous_recovery", ok, f"{s8}; {names}"))

    step("Encrypted Unsupported")
    clear_replays()
    launch()
    cmd("encrypt")
    s9 = wait_status("Unsupported", 4)
    print("STATUS:", s9)
    names = list_replays()
    ok = "Unsupported" in s9 and not any(n.endswith(".enc") or ".enc." in n for n in names)
    results.append(("encrypted_unsupported", ok, f"{s9}; {names}"))

    print("\n========== RESULTS ==========")
    all_ok = True
    for name, passed, detail in results:
        mark = "PASS" if passed else "FAIL"
        all_ok = all_ok and passed
        print(f"{mark}  {name}: {detail[:400]}")
    print("OVERALL:", "PASS" if all_ok else "FAIL")
    return 0 if all_ok else 1


if __name__ == "__main__":
    sys.exit(main())
