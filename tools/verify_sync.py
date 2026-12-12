"""Exercise the Android sync repository, PC importer and Web APIs on a private USB loopback."""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import urllib.request
from contextlib import ExitStack

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "server"))
from vrtime_server import VRTimeHTTPServer, VRTimeRequestHandler, VRTimeStore
from vrtime_recover import login_and_get_token, push_bundle

PACKAGE = "com.vrtime.app.synctest"
ENTRY = "com.vrtime.app.SyncInstrumentation"
PORT = "tcp:18965"


class DropAcks(VRTimeRequestHandler):
    """Disconnect after SQLite commits, before the client receives its receipt."""
    def _send_json(self, status, body):
        if self.path == "/api/v1/sync/push" and status == 200:
            batch = body.get("accepted") == 300
            edits = body.get("acceptedAliases") == 2 and body.get("acceptedBaselines") == 1
            tag = "batch" if batch else "edits" if edits else None
            if tag and tag not in self.server.dropped:
                self.server.dropped.add(tag)
                self.close_connection = True
                self.connection.shutdown(socket.SHUT_RDWR)
                return
        super()._send_json(status, body)


def check(ok: bool, detail: str) -> None:
    if not ok:
        raise RuntimeError(detail)


def seed(base: str, password: str) -> str:
    data = json.dumps({"username": "sync_a", "password": password}).encode()
    req = urllib.request.Request(base + "/api/v1/auth/register", data=data,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=10) as response:
        check(response.status == 200, "Registration failed")
    token = login_and_get_token(base, "sync_a", password)
    game = {"packageName": "steam.123", "platform": "pcvr", "appName": "PC game", "category": "streaming"}
    start = 1735689600000
    snapshot = dict(game, baselineId="steam:123", source="steam_import", durationMs=7200000,
                    cumulativeMs=7200000, coveredFromMs=0, coveredUntilMs=start + 7200000)
    session = dict(game, sessionId="steamvr:123:1", deviceId="pc-steamvr", localDate="2025-01-01",
                   startTimeMs=start, endTimeMs=start + 3600000, durationMs=3600000)
    check(push_bundle(base, token, {"baselines": [snapshot]})["acceptedBaselines"] == 1, "PC baseline failed")
    check(push_bundle(base, token, {"sessions": [session]})["accepted"] == 1, "PC session failed")
    return token


def check_web(base: str, token: str) -> None:
    def get(path):
        req = urllib.request.Request(base + "/api/v1/" + path, headers={"Authorization": "Bearer " + token})
        with urllib.request.urlopen(req, timeout=10) as response:
            return json.load(response)

    # 300 one-minute sessions, one extended by 30 seconds, plus two PC hours including the balance.
    expected = 300 * 60000 + 30000 + 7200000
    apps = get("stats/apps")["apps"]
    check(len(apps) == 2 and sum(row["totalMs"] for row in apps) == expected, "Web totals mismatch")
    check(get("stats/day?date=2025-01-01")["totalMs"] == expected - 3600000, "Web day mismatch")
    exported = get("export?format=json")
    check(len(exported["sessions"]) == 301 and len(exported["baselines"]) == 1, "Export mismatch")
    print(f"Web apps, daily totals, JSON export PASS (totalMs={expected})")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", type=Path, default=ROOT / "android/app/build/outputs/apk/debug/app-debug.apk")
    parser.add_argument("--serial", help="ADB serial from 'adb devices' when multiple headsets are connected")
    parser.add_argument("--card", type=Path, help="Save the synthetic, revoked PNG and companion .txt URL for scan checks")
    args = parser.parse_args()
    apk = args.apk.resolve(strict=True)
    sdk = Path(os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or
               Path(os.getenv("LOCALAPPDATA", "")) / "Android/Sdk")
    ext = ".exe" if os.name == "nt" else ""
    adb = sdk / "platform-tools" / ("adb" + ext)
    if not adb.exists():
        adb = shutil.which("adb")
    aapt = sorted((sdk / "build-tools").glob("*/aapt2" + ext))
    check(bool(adb and aapt), "Set ANDROID_HOME to your Android SDK")
    info = subprocess.check_output([aapt[-1], "dump", "badging", apk]).decode("utf-8")
    manifest = subprocess.check_output([aapt[-1], "dump", "xmltree", apk, "--file", "AndroidManifest.xml"]).decode()
    check(info.startswith(f"package: name='{PACKAGE}' ") and "PACKAGE_USAGE_STATS" not in info and
          "QUERY_ALL_PACKAGES" not in info and "android.permission.INTERNET" in info and
          re.findall(r'android:targetPackage[^=]*="([^"]+)"', manifest) == [PACKAGE] and
          f'="{ENTRY}"' in manifest, "Build with -PvrtimeSyncTest=true first")

    target = ["-s", args.serial] if args.serial else ["-d"]
    serial = subprocess.check_output([adb, *target, "get-serialno"], text=True).strip()
    check(not args.serial or serial == args.serial, "ADB selected a different device")
    check(bool(serial and serial != "unknown"), "Connect exactly one authorized USB device")

    def run(*args):
        result = subprocess.run([adb, "-s", serial, *args], capture_output=True, timeout=90)
        check(result.returncode == 0, f"ADB {args[0]} failed")
        return result.stdout.decode("utf-8", "replace").strip()

    def installed():
        packages = run("shell", "pm", "list", "packages", "-u", "com.vrtime.app").splitlines()
        check(all(line.startswith("package:") for line in packages), "Unable to inspect installed packages")
        return "package:" + PACKAGE in packages

    check(not installed(), "A sync test package already exists. Refusing to replace it.")
    user = run("shell", "am", "get-current-user")
    check(user.isdigit(), "Unknown Android user")
    os.environ["NO_PROXY"] = "127.0.0.1,localhost"
    os.environ["VRTIME_QUIET_LOGS"] = "1"
    # Synthetic share links must always point back to the private USB loopback.
    os.environ.pop("VRTIME_PUBLIC_URL", None)
    password = secrets.token_hex(16)
    with ExitStack() as cleanup:
        directory = cleanup.enter_context(tempfile.TemporaryDirectory())
        store = VRTimeStore(Path(directory) / "test.db", tz_offset_minutes=480)
        server = cleanup.enter_context(VRTimeHTTPServer(("127.0.0.1", 0), store, ""))
        server.RequestHandlerClass = DropAcks
        server.dropped = set()
        threading.Thread(target=server.serve_forever, daemon=True).start()
        cleanup.callback(server.shutdown)
        port = server.server_port
        base = f"http://127.0.0.1:{port}"
        token = seed(base, password)
        run("reverse", "--no-rebind", PORT, f"tcp:{port}")
        cleanup.callback(run, "reverse", "--remove", PORT)
        check("Success" in run("install", "--user", user, str(apk)).splitlines(), "APK install failed")

        def uninstall():
            check(run("shell", "pm", "uninstall", "--user", user, PACKAGE) == "Success" and not installed(),
                  "Test package cleanup failed")
            print("Removed isolated test APK")

        cleanup.callback(uninstall)
        for phase in ("upload", "retry"):
            if phase == "retry":
                run("shell", "am", "force-stop", "--user", user, PACKAGE)
            output = run("shell", "am", "instrument", "--user", user, "-w", "-e", "phase", phase,
                         "-e", "password", password, PACKAGE + "/" + ENTRY)
            report = dict(re.findall(r"^INSTRUMENTATION_RESULT: (\w+)=(\w+)\s*$", output, re.M))
            print(phase, report)
            check(report.get("sync") == "PASS" and "INSTRUMENTATION_CODE: -1" in output,
                  "Android integration failed")
        check(server.dropped == {"batch", "edits"}, "Fault injection did not cover both uploads")
        check_web(base, token)
        if args.card:
            for dest, name in [(args.card, "share-card.png"), (args.card.with_suffix(".txt"), "share-url.txt")]:
                contents = subprocess.check_output(
                    [adb, "-s", serial, "exec-out", "run-as", PACKAGE, "cat", "files/" + name], timeout=20
                )
                check(contents.startswith(b"\x89PNG" if name.endswith(".png") else b"http://127.0.0.1:18965/p/"),
                      "Unexpected test output: " + name)
                with dest.open("xb") as output_file:
                    output_file.write(contents)
    print("USB reverse removed and temporary server stopped")


if __name__ == "__main__":
    main()
