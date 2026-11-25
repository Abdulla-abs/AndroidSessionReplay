"""Real native encrypted force-stop, UI recovery, DocumentsUI export and desktop check.

Uses an existing device only. During export, write the observed /sdcard/Download/ path
to OUTPUT/export-device-path.txt. The random fixture key is transient and never archived.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import time
import uuid

PACKAGE = "fun.abbas.replay.glidetest"
RUNNER = PACKAGE + ".test/androidx.test.runner.AndroidJUnitRunner"
TEST = "fun.abbas.replay.NativeEncryptedForceStopTest"
ROOT = Path(__file__).resolve().parent.parent


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("output", type=Path)
    parser.add_argument("--desktop-retry-seconds", type=int, default=90,
                        help="On desktop failure, keep the disposable key in temporary storage for a bounded retry")
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    if (output / "run.json").exists():
        parser.error("Use a new output directory for each run")
    run = "native-" + uuid.uuid4().hex[:16]
    remote = "files/native-encrypted-force-stop/" + run
    key_remote = "no_backup/native-force-stop-" + run + ".key"
    adb = ["adb", "-s", args.serial]

    def call(*parts, **kwargs):
        return subprocess.run(adb + list(parts), capture_output=True, check=True, timeout=30, **kwargs).stdout

    def private_read(name):
        data = call("exec-out", "run-as", PACKAGE, "cat", name)
        if data.startswith(b"cat:"):
            raise FileNotFoundError(name)
        return data

    def private_write(name, data):
        # Only fixed, generated sandbox-relative paths enter the shell command.
        assert re.fullmatch(r"[a-zA-Z0-9_./-]+", name)
        call("shell", "run-as", PACKAGE, "sh", "-c", "'cat > " + name + "'", input=data)

    def marker(name, process, timeout=45):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if process.poll() is not None:
                raise RuntimeError("Instrumentation ended before " + name + "; inspect phase log")
            try:
                return json.loads(private_read(remote + "/" + name))
            except (subprocess.CalledProcessError, FileNotFoundError, json.JSONDecodeError):
                time.sleep(.25)
        raise TimeoutError("Waiting for " + name)

    def instrument(method, log):
        return subprocess.Popen(adb + ["shell", "am", "instrument", "-w", "-r", "-e", "nativeForceStopRun", run,
            "-e", "class", TEST + "#" + method, RUNNER], stdout=log, stderr=subprocess.STDOUT)

    def sha(data):
        return hashlib.sha256(data).hexdigest()

    processes = []
    key = bytearray()
    try:
        with (output / "writer.log").open("wb") as log:
            writer = instrument("holdEncryptedMainForExternalForceStop", log)
            processes.append(writer)
            ready = marker("writer-ready.json", writer)
            key = bytearray(private_read(key_remote))
            if len(key) != 32:
                raise RuntimeError("Unexpected fixture key size")
            call("shell", "run-as", PACKAGE, "rm", key_remote)
            if str(ready["pid"]).encode() not in call("shell", "pidof", PACKAGE).split():
                raise RuntimeError("Writer was not alive immediately before force-stop")
            call("shell", "am", "force-stop", PACKAGE)
            writer.wait(timeout=15)
        alive = subprocess.run(adb + ["shell", "pidof", PACKAGE], capture_output=True, timeout=10)
        if alive.stdout.strip():
            raise RuntimeError("Target survived am force-stop")
        pending = private_read(remote + "/" + ready["pendingName"])
        if not pending.startswith(b"VSC3ENC"):
            raise RuntimeError("Expected encrypted native recording")
        (output / "force-stop-pending.vsc3.enc").write_bytes(pending)
        print("Actual force-stop verified; restarting for UI recovery", flush=True)
        # ASCII avoids Windows adb stdin treating a random 0x1a as end-of-file.
        private_write(key_remote, base64.urlsafe_b64encode(key).rstrip(b"="))
        with (output / "recovery.log").open("wb") as log:
            recovery = instrument("recoverActualPendingAndHoldSystemExport", log)
            processes.append(recovery)
            result = marker("export-ready.json", recovery)
            recovered = private_read(remote + "/" + result["recoveredName"])
            (output / "force-stop-recovered.vsc3.enc").write_bytes(recovered)
            print("READY_FOR_SYSTEM_EXPORT " + result["recoveredName"], flush=True)
            path_file = output / "export-device-path.txt"
            until = time.monotonic() + 150
            while not path_file.exists() and time.monotonic() < until:
                if recovery.poll() is not None:
                    raise RuntimeError("Recovery instrumentation ended before export")
                time.sleep(.25)
            if not path_file.exists():
                raise TimeoutError("Complete DocumentsUI export and provide export-device-path.txt")
            device_path = path_file.read_text(encoding="utf-8-sig").strip()
            if not re.fullmatch(r"/sdcard/Download/[a-zA-Z0-9_.-]+", device_path):
                raise ValueError("Expected the observed test export in /sdcard/Download/")
            # DocumentsUI creates the destination before returning its URI to the app.
            # Wait for the Activity result callback to finish copying the encrypted bytes.
            exported = b""
            until = time.monotonic() + 15
            while time.monotonic() < until:
                exported = call("exec-out", "cat", device_path)
                if exported == recovered:
                    break
                time.sleep(.25)
            if exported != recovered:
                raise AssertionError("System export did not finish with the recovered bytes")
            (output / "force-stop-exported.bin").write_bytes(exported)
            private_write(remote + "/export-verified", b"verified\n")
            recovery.wait(timeout=20)
        if "OK (1 test)" not in (output / "recovery.log").read_text():
            raise RuntimeError("Recovery phase did not pass")
        # Give the desktop reader a key file outside the archive, then remove it on every exit.
        with tempfile.TemporaryDirectory(prefix="vsc3-native-force-stop-key-") as temporary:
            key_path = Path(temporary) / "fixture.key"
            key_path.write_bytes(key)
            env = os.environ.copy()
            env["VSC3_NATIVE_ENCRYPTED_FORCE_STOP_DIR"] = str(output)
            env["VSC3_NATIVE_ENCRYPTED_FORCE_STOP_KEY_FILE"] = str(key_path)
            player = ROOT / "SessionReplayPlayer"
            gradle = player / ("gradlew.bat" if os.name == "nt" else "gradlew")
            with (output / "desktop.log").open("wb") as log:
                desktop_command = [str(gradle), "-p", str(player), ":desktopApp:test", "--tests",
                    "*NativeEncryptedForceStopPlaybackTest", "--rerun", "--console=plain"]
                completed = subprocess.run(desktop_command, env=env, stdout=log, stderr=subprocess.STDOUT)
                if completed.returncode:
                    print("DESKTOP_RETRY_NEEDED: inspect desktop.log; create desktop-retry to rerun within the bounded key lifetime", flush=True)
                    retry = output / "desktop-retry"
                    until = time.monotonic() + max(0, args.desktop_retry_seconds)
                    while not retry.exists() and time.monotonic() < until:
                        time.sleep(.25)
                    if not retry.exists():
                        raise RuntimeError("Desktop failed; disposable key removed after retry deadline")
                    retry.unlink()
                    log.write(b"\nRetrying desktop validation\n")
                    log.flush()
                    subprocess.run(desktop_command, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        metadata = {"run": run, "writerPid": ready["pid"], "actualForceStop": True,
            "deviceExportPath": device_path, **result,
            "pendingBytes": len(pending), "recoveredBytes": len(recovered), "exportedBytes": len(exported),
            "pendingSha256": sha(pending), "recoveredSha256": sha(recovered), "exportedSha256": sha(exported),
            "keyArchived": False}
        (output / "run.json").write_text(json.dumps(metadata, indent=2), encoding="utf-8")
        shutil.copy2(ROOT / "SessionReplayPlayer/desktopApp/build/test-results/test/TEST-fun.abbas.session_replay_player.ui.NativeEncryptedForceStopPlaybackTest.xml", output / "desktop-test.xml")
        print("PASS: actual encrypted force-stop, UI recovery, system export and desktop playback", flush=True)
    finally:
        key[:] = b"\x00" * len(key)
        # Instrumentation processes are ours; failure must not leave an app test waiting for the host.
        if any(p.poll() is None for p in processes):
            subprocess.run(adb + ["shell", "am", "force-stop", PACKAGE], capture_output=True, timeout=15)
        subprocess.run(adb + ["shell", "run-as", PACKAGE, "rm", "-f", key_remote], capture_output=True, timeout=15)


if __name__ == "__main__":
    main()
