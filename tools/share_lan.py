"""Local USB sync with a separate, read-only guest listener on a trusted LAN."""
from __future__ import annotations

import argparse
import ipaddress
import os
import shutil
import socket
import subprocess
import sys
import threading
from contextlib import ExitStack
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "server"))
from vrtime_server import VRTimeHTTPServer, VRTimeRequestHandler, VRTimeStore, parse_tz_offset_minutes

LAN = [ipaddress.ip_network(prefix) for prefix in ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")]
ASSETS = {
    "/assets/profile.js", "/assets/profile.css", "/assets/icon.svg", "/favicon.ico", "/apple-touch-icon.png",
    "/leaderboard/", "/leaderboard", "/assets/leaderboard.js", "/assets/leaderboard.css", "/api/v1/leaderboard",
}
STOP = ROOT / "server/data/share-lan.stop"


class GuestHandler(VRTimeRequestHandler):
    """Restrict the second listener even if clients supply valid login credentials."""

    def do_GET(self):
        path = urlparse(self.path).path
        if path in ASSETS or path.startswith(("/p/", "/api/v1/public/")):
            return super().do_GET()
        self.deny()

    def deny(self):
        self._send_json(404, {"error": "这里只提供已开启的访客主页"})

    do_POST = do_DELETE = do_OPTIONS = deny


def addresses():
    return sorted({addr for addr in socket.gethostbyname_ex(socket.gethostname())[2]
                   if any(ipaddress.ip_address(addr) in net for net in LAN)})


def usb_setup(cleanup: ExitStack):
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
               or Path.home() / "AppData/Local/Android/Sdk")
    adb = sdk / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
    if not adb.exists():
        adb = shutil.which("adb")
    if not adb:
        print("没有找到 ADB。可在电脑浏览器登录看板生成卡片。")
        return

    def run(*args):
        return subprocess.run([adb, *args], capture_output=True, text=True, timeout=12, errors="replace")

    for line in run("devices").stdout.splitlines():
        parts = line.split()
        if len(parts) != 2 or parts[1] != "device" or ":" in parts[0] or parts[0].startswith("emulator-"):
            continue
        target = ("-s", parts[0])
        for package, port in (("com.vrtime.app", "tcp:8787"), ("com.vrtime.mobile", "tcp:18965")):
            if not run(*target, "shell", "pm", "path", package).stdout.startswith("package:"):
                continue
            if run(*target, "reverse", "--no-rebind", port, "tcp:8787").returncode == 0:
                print(f"已为 {package} 建立 USB 连接。")
                cleanup.callback(run, *target, "reverse", "--remove", port)
            elif any(row.split()[-2:] == [port, "tcp:8787"]
                     for row in run(*target, "reverse", "--list").stdout.splitlines()):
                print(f"{package} 已连接。")
            else:
                print(f"{package} 的 {port} 转发失败，未覆盖现有设置。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--address", help="本机局域网 IPv4 地址")
    parser.add_argument("--no-usb", action="store_true", help="不配置 ADB")
    parser.add_argument("--stop", action="store_true", help="停止运行中的同网分享服务")
    args = parser.parse_args()
    if args.stop:
        STOP.parent.mkdir(exist_ok=True)
        STOP.touch()
        return
    choices = addresses()
    if not choices:
        parser.error("未检测到局域网地址，请先连接家庭 Wi-Fi 或有线网络。")
    address = args.address
    if not address:
        address = choices[0] if len(choices) == 1 else input("请填写手机可访问的地址（" + "、".join(choices) + "）：").strip()
    if address not in choices:
        parser.error("请填写本机局域网地址。")
    db = os.getenv("VRTIME_DB_PATH") or ROOT / "server/data/vrtime.db"
    store = VRTimeStore(db, parse_tz_offset_minutes(os.getenv("VRTIME_TZ_OFFSET_MINUTES", "480")))
    with ExitStack() as cleanup:
        owner = cleanup.enter_context(VRTimeHTTPServer(("127.0.0.1", 8787), store, ""))
        guest = cleanup.enter_context(VRTimeHTTPServer((address, 8788), store, ""))
        guest.RequestHandlerClass = GuestHandler
        owner.public_url = "http://" + address + ":8788"
        STOP.unlink(missing_ok=True)
        if not args.no_usb:
            usb_setup(cleanup)
        threading.Thread(target=guest.serve_forever, daemon=True).start()
        cleanup.callback(guest.shutdown)
        print("本机看板 http://127.0.0.1:8787  ·  同一 Wi-Fi 访客地址 " + owner.public_url)
        print("只在可信网络中使用。访客端仅开放已启用的分享，登录与同步通过本机和 USB 进行。")
        print("请保持窗口打开，按 Ctrl+C 停止。", flush=True)
        owner.timeout = 0.5
        while not STOP.exists():
            owner.handle_request()
        STOP.unlink(missing_ok=True)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        print("已停止。")
    except OSError as error:
        sys.exit(f"启动失败，请确认地址可用且端口 8787、8788 未被占用。{error}")
