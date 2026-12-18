import datetime as dt
import http.client
import io
import json
import os
import struct
import tempfile
import threading
import unittest
from contextlib import redirect_stderr
from pathlib import Path
from unittest.mock import patch

from share_qr import normalize_origin, qr_png
from vrtime_server import VRTimeHTTPServer, VRTimeStore, ms_to_local_date


NOW = 1_760_123_456_000
SHARE = "/api/v1/share"
PROFILE = "/api/v1/me/profile"
PUBLIC = "/api/v1/public/"


class ProfileTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        clock = patch("vrtime_server.now_ms", return_value=NOW)
        clock.start()
        self.addCleanup(clock.stop)
        self.store = VRTimeStore(Path(directory.name) / "profiles.db", tz_offset_minutes=330)
        self.today = ms_to_local_date(NOW, 330)
        owner = self.store.register_user("private-user", "password", "private@example.org", "private-name")
        self.uid = owner["user"]["userId"]
        self.login = owner["token"]
        self.start_server()

    def start_server(self, public_url=""):
        with patch.dict(os.environ, VRTIME_PUBLIC_URL=public_url):
            self.server = VRTimeHTTPServer(("127.0.0.1", 0), self.store, "legacy-key")
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        self.addCleanup(thread.join, 3)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def request(self, path, method="GET", body=None, *, token=None, status=200):
        conn = http.client.HTTPConnection(*self.server.server_address, timeout=5)
        headers = {"Authorization": f"Bearer {token}"} if token else {}
        if body is not None:
            headers["Content-Type"] = "application/json"
            body = json.dumps(body).encode()
        try:
            conn.request(method, path, body, headers)
            response = conn.getresponse()
            data = response.read()
            self.assertEqual(response.status, status, data[:200])
            self.headers = response.headers
            if self.headers.get_content_type() == "application/json":
                return json.loads(data)
            return data
        finally:
            conn.close()

    def enable(self, **kwargs):
        return self.request(SHARE, "POST", {"displayName": "小明", **kwargs}, token=self.login)["token"]

    def test_only_personal_accounts_can_manage_links(self):
        for path, method in [(SHARE, "GET"), (SHARE, "POST"), (SHARE, "DELETE"),
                             (SHARE + "/qr", "POST"), (PROFILE, "GET"), (PROFILE + "/day", "GET")]:
            self.request(path, method, status=401)
            self.request(path, method, token="legacy-key", status=403)
        self.assertEqual({"enabled": False}, self.request(SHARE, token=self.login))
        self.assertEqual([], self.request(PROFILE, token=self.login)["apps"])
        for settings in [{}, {"displayName": " "}, {"displayName": "A\nB"}, {"displayName": "人" * 33},
                         {"displayName": "A", "showTimes": "false"}, {"displayName": "A", "rotate": 1}]:
            self.request(SHARE, "POST", settings, token=self.login, status=400)
        self.assertEqual({"enabled": False}, self.request(SHARE, token=self.login))
        token = self.enable()
        self.assertRegex(token, r"^[a-zA-Z0-9_-]{32}$")
        for path in [SHARE, PROFILE, "/api/v1/export", "/api/v1/sync/pull"]:
            self.request(path, token=token, status=401)
        self.request(PUBLIC + self.login, status=404)
        self.request(PUBLIC + token, "POST", status=401)
        self.request(PUBLIC + token, "DELETE", token=self.login, status=404)

    def test_persistent_settings_rotation_and_revocation_are_account_scoped(self):
        other = self.store.register_user("other", "password")["token"]
        first = self.enable()
        self.assertEqual({"enabled": False}, self.request(SHARE, token=other))
        self.request(SHARE, "DELETE", token=other)
        self.assertEqual(first, self.enable(displayName="  公开昵称 ", showTimes=True))
        expected = {"enabled": True, "token": first, "displayName": "公开昵称", "showTimes": True}
        self.assertEqual(expected, self.request(SHARE, token=self.login))
        self.assertEqual(expected, VRTimeStore(self.store.db_path).get_share(self.uid))
        self.assertEqual("公开昵称", self.request(PUBLIC + first, token=other)["displayName"])
        second = self.enable(rotate=True)
        self.assertNotEqual(first, second)
        self.request(PUBLIC + first, status=404)
        self.request(PUBLIC + first + "/day?date=" + self.today, status=404)
        self.assertFalse(self.request(PUBLIC + second)["showTimes"])
        for _ in range(2):
            self.assertEqual({"enabled": False}, self.request(SHARE, "DELETE", token=self.login))
        self.request(PUBLIC + second, status=404)
        self.assertNotIn(self.enable(), [first, second])

    def test_live_merged_stats_without_account_or_device_metadata(self):
        token = self.enable()
        self.assertEqual(0, self.request(PUBLIC + token)["summary"]["totalMs"])
        other = self.store.register_user("other", "password")["user"]["userId"]
        self.store.push_sync({"deviceId": "other", "baselines": [
            {"baselineId": "other", "packageName": "other", "appName": "Other game", "durationMs": 8000}
        ]}, user_id=other)
        session = {"packageName": "com.beatgames.beatsaber", "startTimeMs": NOW - 60_000,
                   "durationMs": 60_000, "sessionId": "private-session", "streamingClient": "private-client"}
        self.store.push_sync({
            "device": {"deviceId": "private-id", "deviceName": "private-device", "platform": "quest"},
            "sessions": [session,
                         dict(session, sessionId="daily-agg:private", durationMs=10_000),
                         dict(session, sessionId="srum:private", platform="pcvr",
                              packageName="steam:620980", durationMs=20_000),
                         dict(session, sessionId="private-unknown", packageName="private.package", durationMs=20_000)],
            "baselines": [{"baselineId": "private-baseline", "platform": "pcvr", "packageName": "steam:620980",
                           "durationMs": 100_000, "source": "private-source", "note": "private-note"}],
        }, user_id=self.uid)
        data = self.request(PUBLIC + token + "?userId=" + other)
        self.assertEqual("no-store", self.headers["Cache-Control"])
        self.assertEqual("小明", data["displayName"])
        self.assertEqual(330, data["tzOffsetMinutes"])
        self.assertEqual(210_000, data["summary"]["totalMs"])
        self.assertEqual(110_000, data["heatmap"][0]["totalMs"])
        self.assertEqual(["Beat Saber", "未命名应用"], [a["appName"] for a in data["apps"]])
        self.assertEqual(190_000, data["apps"][0]["totalMs"])
        self.assertEqual(self.store.get_overview(user_id=self.uid)["summary"], data["summary"])
        suffix = "/day?date=" + self.today
        hidden = self.request(PUBLIC + token + suffix + "&showTimes=true", token=self.login)
        self.assertEqual(110_000, hidden["totalMs"])
        self.assertTrue(all(a["sessions"] == [] for a in hidden["apps"]))
        own = self.request(PROFILE + suffix, token=self.login)
        self.assertEqual(90_000, own["apps"][0]["totalMs"])
        self.assertEqual([{"platform": "quest", "durationMs": 60_000,
                           "startTimeMs": NOW - 60_000, "endTimeMs": NOW}], own["apps"][0]["sessions"])
        self.assertEqual(token, self.enable(showTimes=True))
        public_day = self.request(PUBLIC + token + suffix)
        self.assertEqual(own, public_day)
        for forbidden in ("private", "com.beatgames", "steam:", "Other game", self.uid, token, self.login,
                          "packageName", "canonicalId", "deviceId", "userId", "sessionId", "revision"):
            self.assertNotIn(forbidden, json.dumps([public_day, hidden, data]))
        self.enable(showTimes=False)
        self.assertEqual(hidden, self.request(PUBLIC + token + suffix))
        self.assertEqual(own, self.request(PROFILE + suffix, token=self.login))

    def test_day_window_and_strict_dates(self):
        path = PUBLIC + self.enable(showTimes=True)
        start = dt.date.fromisoformat(self.today) - dt.timedelta(days=181)
        self.assertEqual(str(start), self.request(path)["startDate"])
        self.assertEqual([], self.request(path + "/day?date=" + str(start))["apps"])
        for invalid in ("", "2025-02-30", self.today.replace("-", ""), str(start - dt.timedelta(days=1)),
                        str(start + dt.timedelta(days=182))):
            self.request(path + "/day?date=" + invalid, status=400)

    def test_qr_uses_owners_current_link_only(self):
        path = SHARE + "/qr"
        body = {"origin": "https://vr.example.com"}
        self.request(path, "POST", body, token=self.login, status=409)
        token = self.enable()
        self.request(path, "POST", {"origin": "https://example.org/path"}, token=self.login, status=400)
        image = self.request(path, "POST", dict(body, token=token), token=self.login)
        self.assertEqual("image/png", self.headers.get_content_type())
        self.assertEqual("no-store", self.headers["Cache-Control"])
        self.assertTrue(image.startswith(b"\x89PNG\r\n\x1a\n"))
        self.enable(rotate=True)
        self.request(path, "POST", dict(body, token=token), token=self.login, status=409)
        self.assertNotEqual(image, self.request(path, "POST", body, token=self.login))

    def test_public_url_only_overrides_link_and_qr_origin(self):
        origin = "https://public.example.org:8080"
        self.start_server(" " + origin + "/ ")
        disabled = {"enabled": False, "publicUrl": origin}
        self.assertEqual(disabled, self.request(SHARE, token=self.login))
        settings = self.request(SHARE, "POST", {"displayName": "Cloud"}, token=self.login)
        self.assertEqual(origin, settings["publicUrl"])
        self.assertEqual(settings, self.request(SHARE, token=self.login))
        self.assertNotIn("publicUrl", self.request(PUBLIC + settings["token"]))
        expected = qr_png(origin, settings["token"])
        for body in [{}, {"origin": "http://127.0.0.1:8787", "token": settings["token"]}]:
            self.assertEqual(expected, self.request(SHARE + "/qr", "POST", body, token=self.login))
        self.assertEqual(self.uid, self.request("/api/v1/auth/me", token=self.login)["user"]["userId"])
        self.assertEqual(disabled, self.request(SHARE, "DELETE", token=self.login))

    def test_public_url_rejects_non_origins_before_listening(self):
        for origin in ["http://localhost:8787", "http://192.168.1.20", "http://[::1]:8080", "https://vr.example.com"]:
            self.assertEqual(origin, normalize_origin(origin + "/"))
        for invalid in ["vr.example", "ftp://vr.example", "https://a:b@vr.example", "https://vr.example/p/",
                        "https://vr.example?token=x", "http://vr.example#frag", "https://vr.example:99999",
                        "http://vr.example:0", "http://not..a.host", "http://[::1]badhost"]:
            with self.subTest(invalid=invalid), self.assertRaisesRegex(ValueError, "VRTIME_PUBLIC_URL"):
                self.start_server(invalid)

    def test_page_icons_and_home_screen_sizes(self):
        link = "/p/" + self.enable()
        with patch.object(self.server.emulator, "enabled", True):
            for path in ["/", "/index.html", "/mobile", "/mobile/", link, "/emulator", "/emulator.html"]:
                page = self.request(path)
                self.assertIn(b'rel="icon" href="/favicon.ico"', page, path)
                self.assertIn(b'rel="icon" href="/assets/icon.svg"', page, path)
                self.assertIn(b'rel="apple-touch-icon" href="/apple-touch-icon.png"', page, path)

        ico = self.request("/favicon.ico")
        self.assertEqual("image/x-icon", self.headers["Content-Type"])
        self.assertEqual((0, 1, 3), struct.unpack_from("<HHH", ico))
        self.assertEqual([(16, 16), (32, 32), (48, 48)],
                         [struct.unpack_from("BB", ico, 6 + i * 16) for i in range(3)])
        manifest = json.loads(self.request("/assets/manifest.webmanifest"))
        pngs = {i["sizes"]: i["src"] for i in manifest["icons"] if i["type"] == "image/png"}
        for size in (180, 192, 512):
            path = "/apple-touch-icon.png" if size == 180 else pngs[f"{size}x{size}"]
            png = self.request(path)
            self.assertEqual("image/png", self.headers["Content-Type"])
            self.assertTrue(png.startswith(b"\x89PNG\r\n\x1a\n"))
            self.assertEqual((size, size), struct.unpack_from(">II", png, 16))

    def test_public_pages_and_asset_allowlist(self):
        token = self.enable()
        logs = io.StringIO()
        with patch.dict(os.environ, VRTIME_QUIET_LOGS="0"), redirect_stderr(logs):
            self.assertIn(b"/assets/profile.js", self.request("/p/" + token))
            self.assertEqual("no-referrer", self.headers["Referrer-Policy"])
            self.assertIn("noindex", self.headers["X-Robots-Tag"])
            self.request(PUBLIC + token)
            self.request(SHARE, "DELETE", token=self.login)
            self.request("/p/" + token, status=404)
            for path in ["/mobile", "/mobile/"]:
                self.assertIn(b"/assets/mobile.js", self.request(path))
            for name in ["profile.js", "mobile.js", "share.js"]:
                self.assertTrue(self.request("/assets/" + name))
                self.assertEqual("text/javascript", self.headers.get_content_type())
            for name in ["profile.css", "mobile.css", "manifest.webmanifest", "icon.svg"]:
                self.assertTrue(self.request("/assets/" + name))
            self.request("/assets/sw.js")
            self.assertEqual("/mobile/", self.headers["Service-Worker-Allowed"])
            for path in ["/assets/qr.js", "/assets/../vrtime_server.py", "/assets/profile.html"]:
                self.request(path, status=404)
        self.assertIn("[hidden]", logs.getvalue())
        self.assertNotIn(token, logs.getvalue())
