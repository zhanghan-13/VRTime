import base64
import datetime as dt
import http.client
import io
import json
import os
import struct
import tempfile
import threading
import unittest
import zlib
from contextlib import redirect_stderr
from pathlib import Path
from unittest.mock import patch

from share_qr import normalize_origin, qr_png
from vrtime_server import VRTimeHTTPServer, VRTimeStore, ms_to_local_date


NOW = 1_760_123_456_000
SHARE = "/api/v1/share"
VISIBILITY = SHARE + "/visibility"
PRIVATE_IMPORT = SHARE + "/private-import"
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
                             (VISIBILITY, "GET"), (VISIBILITY, "POST"), (PRIVATE_IMPORT, "POST"),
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
        for path in [SHARE, VISIBILITY, PROFILE, "/api/v1/export", "/api/v1/sync/pull"]:
            self.request(path, token=token, status=401)
        self.request(PUBLIC + self.login, status=404)
        self.request(PUBLIC + token, "POST", status=401)
        self.request(PUBLIC + token, "DELETE", token=self.login, status=404)

    def test_avatar_is_a_separate_png_only_on_active_profile_links(self):
        self.store.push_sync({"deviceId": "quest", "baselines": [
            {"baselineId": "one", "packageName": "test.game", "appName": "Example", "durationMs": 60000},
        ]}, user_id=self.uid)
        pixels = b"\x10\x23\x45\x80" * (160 * 160)
        settings = self.request(SHARE, "POST", {
            "displayName": "小明", "listed": True, "avatarPixels": base64.b64encode(pixels).decode(),
        }, token=self.login)
        link = settings["token"]
        self.assertTrue(settings["hasAvatar"])
        self.assertEqual(settings, self.request(SHARE, token=self.login))
        self.assertNotIn("avatarPixels", settings)
        route = "/api/v1/leaderboard"
        board = self.request(route)
        [player] = board["players"]
        listed = player["profileId"]
        self.assertEqual({"displayName": "小明", "totalMs": 60000, "profileId": listed, "hasAvatar": True}, player)
        self.assertEqual([player], self.request(route + "?game=" + board["games"][0]["id"])["players"])
        self.assertNotIn(link, json.dumps(board))
        for key in (link, listed):
            path = PUBLIC + key
            self.assertTrue(self.request(path)["hasAvatar"])
            self.assertNotIn("hasAvatar", self.request(path + "/day?date=" + self.today))
            png = self.request(path + "/avatar")
            self.assertEqual("image/png", self.headers.get_content_type())
            self.assertEqual("no-store", self.headers["Cache-Control"])
            self.assertEqual("nosniff", self.headers["X-Content-Type-Options"])
            self.assertEqual(b"\x89PNG\r\n\x1a\n", png[:8])
            self.assertEqual((160, 160, 8, 6), struct.unpack_from(">IIBB", png, 16))
            self.assertEqual(b"IDAT", png[37:41])
            self.assertEqual((b"\x00" + pixels[:640]) * 160, zlib.decompress(png[41:-16]))

        # Unlisting invalidates the independent avatar URL, not the original link.
        self.assertEqual(link, self.enable(listed=False))
        self.request(PUBLIC + listed + "/avatar", status=404)
        self.assertEqual(png, self.request(PUBLIC + link + "/avatar"))
        new_link = self.enable(rotate=True, listed=True)
        new_listed = self.request(route)["players"][0]["profileId"]
        self.request(PUBLIC + link + "/avatar", status=404)
        self.assertEqual(png, self.request(PUBLIC + new_listed + "/avatar"))
        self.request(SHARE, "DELETE", token=self.login)
        for key in (new_link, new_listed):
            self.request(PUBLIC + key + "/avatar", status=404)
        self.request(PUBLIC + self.enable() + "/avatar", status=404)

    def test_avatar_edits_are_account_scoped_and_omission_preserves_the_image(self):
        link = self.enable()
        path = PUBLIC + link + "/avatar"
        self.request(path, status=404)
        first = base64.b64encode(bytes(160 * 160 * 4)).decode()
        self.assertEqual(link, self.enable(avatarPixels=first))
        png = self.request(path)
        self.assertEqual(link, self.enable(displayName="Updated"))
        self.assertEqual(png, self.request(path))
        other = self.store.register_user("other", "password")
        second = base64.b64encode(b"\xff" * (160 * 160 * 4)).decode()
        other_link = self.request(SHARE, "POST", {"displayName": "Updated", "avatarPixels": second,
                                                "userId": self.uid, "token": link}, token=other["token"])["token"]
        replacement = self.request(PUBLIC + other_link + "/avatar")
        self.assertNotEqual(png, replacement)
        self.assertEqual(png, self.request(path))
        self.assertEqual(link, self.enable(avatarPixels=second))
        self.assertEqual(replacement, self.request(path))
        self.assertEqual(link, self.enable(avatarPixels=None))
        self.assertNotIn("hasAvatar", self.request(SHARE, token=self.login))
        self.assertNotIn("hasAvatar", self.request(PUBLIC + link))
        self.request(path, status=404)
        self.assertEqual(replacement, self.request(PUBLIC + other_link + "/avatar"))

    def test_invalid_avatar_leaves_share_and_image_unchanged(self):
        valid = base64.b64encode(bytes(160 * 160 * 4)).decode()
        token = self.enable(avatarPixels=valid)
        path = PUBLIC + token + "/avatar"
        settings = self.request(SHARE, token=self.login)
        png = self.request(path)
        for bad in (False, [], {}, "", "data:image/png;base64,AAAA", valid[:-4], valid + "AAAA",
                    "!" + valid[1:], valid[:-2] + "AA", valid[:-3] + "B=="):
            self.request(SHARE, "POST", {"displayName": "Changed", "listed": True, "rotate": True,
                                        "avatarPixels": bad}, token=self.login, status=400)
        for auth, status in ((None, 401), (token, 401), ("legacy-key", 403)):
            self.request(SHARE, "POST", {"displayName": "Changed", "avatarPixels": None}, token=auth, status=status)
        self.request(path, "POST", token=self.login, status=404)
        self.request(path, "DELETE", token=self.login, status=404)
        self.assertEqual(settings, self.request(SHARE, token=self.login))
        self.assertEqual(png, self.request(path))

    def test_private_import_hides_before_insert_and_uses_live_pcvr_updates(self):
        token = self.enable(listed=True, showTimes=True)
        game = {"sessionId": "steamvr:openvr:example.exe:1", "appName": "Example",
                "packageName": "openvr:example.exe", "platform": "pcvr", "category": "streaming",
                "startTimeMs": NOW - 90_000, "durationMs": 80_000}
        payload = {"sessions": [game]}
        self.request(PRIVATE_IMPORT, "POST", payload, token=token, status=401)
        self.request(PRIVATE_IMPORT, token=self.login, status=404)
        with self.store._connect() as conn:
            conn.execute("""
                CREATE TRIGGER require_hidden BEFORE INSERT ON play_sessions
                WHEN NOT EXISTS (SELECT 1 FROM hidden_game_packages
                                 WHERE user_id = NEW.user_id AND package_name = NEW.package_name)
                BEGIN SELECT RAISE(ABORT, 'package not hidden before insert'); END
            """)
        for duration in [80_000, 80_000, 40_000]:
            game["durationMs"] = duration
            result = self.request(PRIVATE_IMPORT, "POST", payload, token=self.login)
            self.assertIs(result["hidden"], True)
            self.assertEqual(1, result["accepted"])
            for key in ("acceptedAliases", "acceptedBaselines", "conflicts", "rejected"):
                self.assertEqual(0, result[key])
            [row] = self.store.pull_sync(user_id=self.uid)["sessions"]
            self.assertEqual("pc-steamvr", row["deviceId"])
            self.assertEqual(duration, row["durationMs"])
        self.assertTrue(self.request(VISIBILITY, token=self.login)["games"][0]["hidden"])
        self.assertEqual([], self.request(PUBLIC + token)["apps"])
        self.assertEqual([], self.request(PUBLIC + token + "/day?date=" + self.today)["apps"])
        self.assertEqual([], self.request("/api/v1/leaderboard")["players"])
        self.assertEqual(0, self.request(PROFILE, token=self.login)["summary"]["totalMs"])
        self.assertEqual(40_000, self.request(PROFILE + "?calendar=annual", token=self.login)["summary"]["totalMs"])
        self.store.push_sync({"deviceId": "pc-steamvr", "sessions": [
            {"sessionId": game["sessionId"], "deleted": True}
        ]}, user_id=self.uid)
        conflict = self.request(PRIVATE_IMPORT, "POST", payload, token=self.login)
        self.assertEqual(1, conflict["conflicts"])
        self.assertEqual(0, conflict["accepted"])
        self.assertTrue(self.store.pull_sync(user_id=self.uid)["sessions"][0]["deleted"])

    def test_private_import_rejects_other_payloads_and_rolls_back_entire_batch(self):
        game = {"sessionId": "test", "deviceId": "pc-steamvr", "packageName": "openvr:demo.exe",
                "platform": "pcvr", "category": "streaming", "startTimeMs": NOW - 90_000, "durationMs": 60_000}
        for bad in (None, "", "steam:12", "openvr:.exe", "openvr:Game.exe", "openvr:test.txt",
                    "openvr:../a.exe", "openvr:d:\\a.exe", "openvr:a\n.exe", "openvr:demo\u200b.exe",
                    "openvr:" + "x" * 245 + ".exe"):
            self.request(PRIVATE_IMPORT, "POST", {"sessions": [dict(game, packageName=bad)]},
                         token=self.login, status=400)
        for bad in ({}, {"sessions": []}, {"sessions": [None]}, {"sessions": game},
                    {"sessions": [game], "device": {}}, {"sessions": [game], "aliases": []},
                    {"sessions": [game], "baselines": []}, {"sessions": [game], "syncVersion": 2}):
            self.request(PRIVATE_IMPORT, "POST", bad, token=self.login, status=400)
        for fields in ({"platform": "quest"}, {"category": "standalone"}, {"deviceId": "other"},
                       {"deleted": True}, {"deleted": 0}, {"sessionId": ""}, {"aliases": []},
                       {"durationMs": 0}, {"startTimeMs": -1}):
            second = {**game, "sessionId": "second", "packageName": "openvr:other.exe", **fields}
            self.request(PRIVATE_IMPORT, "POST", {"sessions": [game, second]}, token=self.login, status=400)
        with self.store._connect() as conn:
            self.assertFalse(self.store._hidden_packages(conn, self.uid))
        self.assertEqual([], self.store.pull_sync(user_id=self.uid)["sessions"])
        self.assertEqual([], self.store.list_devices(self.uid))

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

    def test_hidden_games_excluded_from_all_shared_totals_and_only_those(self):
        token = self.enable(listed=True, showTimes=True)
        public = PUBLIC + token
        board = "/api/v1/leaderboard"
        day = "/day?date=" + self.today
        game = {"sessionId": "play", "packageName": "steam:620980", "platform": "pcvr",
                "category": "streaming", "startTimeMs": NOW - 90_000, "durationMs": 80_000}
        self.store.push_sync({
            "deviceId": "q", "sessions": [
                game,
                dict(game, sessionId="earlier", localDate="2020-08-23"),
                dict(game, sessionId="transport", packageName="com.pico.connect", platform="pico"),
                dict(game, sessionId="other", packageName="other", appName="Visible Game",
                     category="standalone", platform="quest", durationMs=20_000),
            ],
            "baselines": [
                {"baselineId": "balance", "packageName": "com.beatgames.beatsaber", "durationMs": 30_000},
                {"baselineId": "old", "packageName": "old.app", "appName": "Old", "durationMs": 10_000},
                {"baselineId": "stream", "packageName": "com.pico.connect", "category": "streaming",
                 "platform": "pico", "durationMs": 250_000},
            ],
        }, user_id=self.uid)
        entries = self.request(VISIBILITY, token=self.login)["games"]
        self.assertEqual(["Beat Saber", "Visible Game", "Old"], [g["appName"] for g in entries])
        self.assertTrue(all(set(g) == {"gameId", "appName", "hidden"} and not g["hidden"] for g in entries))
        self.assertEqual(self.request(public)["calendarGames"][0]["id"], entries[0]["gameId"])
        detail = board + "?game=" + self.request(board)["games"][0]["id"]
        self.assertEqual(190_000, self.request(detail)["game"]["totalMs"])
        private = self.request(PROFILE + "?calendar=annual", token=self.login)
        sync = self.request("/api/v1/sync/pull", token=self.login)
        for i in (0, 2):
            entries[i]["hidden"] = True
            response = self.request(VISIBILITY, "POST", {"gameId": entries[i]["gameId"], "hidden": True},
                                    token=self.login)
            self.assertEqual({"games": entries}, response)
        self.assertEqual(token, self.enable(showTimes=True))
        self.assertTrue(self.request(SHARE, token=self.login)["listed"])
        for data in [self.request(public), self.request(PROFILE, token=self.login)]:
            self.assertEqual(20_000, data["summary"]["totalMs"])
            self.assertEqual(1, data["summary"]["todaySessions"])
            self.assertEqual(0, data["summary"]["streamingMs"])
            self.assertEqual(["Visible Game"], [row["appName"] for row in data["apps"]])
            self.assertEqual(["Visible Game"], [row["appName"] for row in data["calendarGames"]])
            self.assertEqual([{"date": self.today, "totalMs": 20_000, "sessionCount": 1}], data["heatmap"])
        self.assertEqual(0, self.request(PROFILE, token=self.login)["summary"]["legacyMs"])
        self.assertEqual([2025], self.request(public)["years"])
        self.assertEqual([], self.request(public + "?year=2020")["heatmap"])
        self.assertEqual([], self.request(public + "/day?date=2020-08-23")["apps"])
        public_day = self.request(public + day)
        self.assertEqual(20_000, public_day["totalMs"])
        self.assertEqual(["Visible Game"], [a["appName"] for a in public_day["apps"]])
        self.assertEqual(1, len(public_day["apps"][0]["sessions"]))
        ranking = self.request(board)
        profile_id = ranking["players"][0]["profileId"]
        self.assertEqual([{"displayName": "小明", "profileId": profile_id, "totalMs": 20_000}], ranking["players"])
        self.assertEqual(self.request(public), self.request(PUBLIC + profile_id))
        self.assertEqual(public_day, self.request(PUBLIC + profile_id + day))
        self.assertEqual(["Visible Game"], [g["name"] for g in ranking["games"]])
        self.request(detail, status=404)
        self.assertEqual(220_000, private["summary"]["totalMs"])
        self.assertEqual(private, self.request(PROFILE + "?calendar=annual", token=self.login))
        self.assertEqual(100_000, self.request(PROFILE + day, token=self.login)["totalMs"])
        self.assertEqual(220_000, self.request("/api/v1/stats/overview", token=self.login)["summary"]["totalMs"])
        self.assertEqual(sync, self.request("/api/v1/sync/pull", token=self.login))
        self.request(VISIBILITY, "POST", {"gameId": entries[0]["gameId"], "hidden": False}, token=self.login)
        self.assertEqual(210_000, self.request(public)["summary"]["totalMs"])
        self.assertEqual(190_000, self.request(detail)["game"]["totalMs"])

    def test_visibility_survives_alias_changes_and_reopening_share_without_affecting_another_account(self):
        other = self.store.register_user("other", "password")
        item = {"packageName": "demo.a", "appName": "Space Game", "durationMs": 1000,
                "sessionId": "a", "startTimeMs": NOW - 60_000}
        for uid in (self.uid, other["user"]["userId"]):
            self.store.push_sync({"deviceId": "quest", "sessions": [
                item, dict(item, sessionId="b", packageName="demo.b", appName="Space-Game"),
            ]}, user_id=uid)
        [game] = self.request(VISIBILITY, token=self.login)["games"]
        change = {"gameId": game["gameId"], "hidden": True}
        self.request(VISIBILITY, "POST", change, token=other["token"], status=400)
        for invalid in ({}, {"hidden": False}, dict(change, hidden="true"), dict(change, hidden=1),
                        dict(change, gameId=None), dict(change, gameId="a" * 24)):
            self.request(VISIBILITY, "POST", invalid, token=self.login, status=400)
        self.request(VISIBILITY, "POST", change, token=self.login)
        self.assertEqual({"enabled": False}, self.request(SHARE, token=self.login))
        self.assertFalse(self.request(VISIBILITY, token=other["token"])["games"][0]["hidden"])
        self.request(SHARE, "POST", {"displayName": "B", "listed": True}, token=other["token"])
        first = self.enable(listed=True)
        self.assertEqual([], self.request(PUBLIC + first)["apps"])
        [rank] = self.request("/api/v1/leaderboard")["games"]
        self.assertEqual(1, rank["players"])
        [player] = self.request("/api/v1/leaderboard?game=" + rank["id"])["players"]
        self.assertEqual(("B", 2000), (player["displayName"], player["totalMs"]))
        self.assertEqual("B", self.request(PUBLIC + player["profileId"])["displayName"])
        self.store.upsert_aliases(self.uid, [{"packageName": "demo.b", "canonicalId": "custom:alias",
                                             "displayName": "Renamed"}])
        second = self.enable(rotate=True)
        self.request(PUBLIC + first, status=404)
        self.assertEqual([], self.request(PUBLIC + second)["apps"])
        self.request(SHARE, "DELETE", token=self.login)
        saved = VRTimeStore(self.store.db_path, 330).share_visibility(self.uid)["games"]
        self.assertEqual(2, len(saved))
        self.assertTrue(all(g["hidden"] for g in saved))
        self.store.delete_alias(self.uid, "demo.b")
        third = self.enable(listed=True)
        self.assertEqual([], self.request(PUBLIC + third)["apps"])
        self.assertEqual([], self.request(PUBLIC + third + "/day?date=" + self.today)["apps"])

    def test_pre_hide_before_import_and_new_merged_games(self):
        token = self.enable(listed=True)
        change = {"packageName": "PC:Demo", "hidden": True}
        for bad in (None, "", "  ", "name\n", "x" * 256):
            self.request(VISIBILITY, "POST", dict(change, packageName=bad), token=self.login, status=400)
        for invalid in (dict(change, hidden=False), dict(change, hidden=1), dict(change, gameId="abc")):
            self.request(VISIBILITY, "POST", invalid, token=self.login, status=400)
        self.assertEqual({"games": [], "hidden": True},
                         self.request(VISIBILITY, "POST", change, token=self.login))
        self.assertEqual({"games": []}, self.request(VISIBILITY, token=self.login))
        item = {"packageName": "pc:demo", "appName": "Private Game", "durationMs": 120_000,
                "platform": "pcvr", "sessionId": "play", "startTimeMs": NOW - 120_000}
        self.request("/api/v1/import", "POST", {"sessions": [item]}, token=self.login)
        self.assertEqual([], self.request(PUBLIC + token)["apps"])
        self.store.push_sync({"deviceId": "quest", "sessions": [
            dict(item, sessionId="port", packageName="quest.demo", appName="Private-Game", platform="quest")
        ]}, user_id=self.uid)
        [game] = self.request(VISIBILITY, token=self.login)["games"]
        self.assertTrue(game["hidden"])
        self.assertEqual([], self.request(PUBLIC + token + "/day?date=" + self.today)["apps"])
        self.assertEqual([], self.request(PROFILE, token=self.login)["apps"])
        self.assertEqual({"games": [], "players": []}, self.request("/api/v1/leaderboard"))
        self.request(VISIBILITY, "POST", {"gameId": game["gameId"], "hidden": False}, token=self.login)
        self.assertEqual(240_000, self.request(PUBLIC + token)["summary"]["totalMs"])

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
        self.assertEqual([2025], data["years"])
        self.assertEqual([("Beat Saber", {self.today: 90_000}), ("未命名应用", {self.today: 20_000})],
                         [(g["appName"], g["dailyMs"]) for g in data["calendarGames"]])
        self.assertEqual(["Beat Saber", "未命名应用"], [a["appName"] for a in data["apps"]])
        self.assertEqual(190_000, data["apps"][0]["totalMs"])
        private = self.request(PROFILE, token=self.login)
        self.assertEqual(self.store.get_overview(user_id=self.uid)["summary"], private["summary"])
        self.assertEqual(100_000, private["summary"]["legacyMs"])
        self.assertEqual(100_000, private["apps"][0]["legacyMs"])
        self.assertNotIn("legacy", json.dumps(data))
        suffix = "/day?date=" + self.today
        hidden = self.request(PUBLIC + token + suffix + "&showTimes=true", token=self.login)
        self.assertEqual(110_000, hidden["totalMs"])
        self.assertEqual([g["id"] for g in data["calendarGames"]], [g["gameId"] for g in hidden["apps"]])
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

    def test_private_poster_keeps_182_days_and_public_years_accept_only_valid_dates(self):
        path = PUBLIC + self.enable(showTimes=True)
        start = dt.date.fromisoformat(self.today) - dt.timedelta(days=181)
        private = self.request(PROFILE, token=self.login)
        self.assertEqual(str(start), private["startDate"])
        self.assertNotIn("year", private)
        self.assertNotIn("years", private)
        self.assertNotIn("lifetimeActiveDays", private["summary"])
        self.assertEqual(private, self.request(PROFILE + "?year=2024", token=self.login))
        self.assertEqual([], self.request(PROFILE + "/day?date=" + str(start), token=self.login)["apps"])
        earlier = str(start - dt.timedelta(days=1))
        self.request(PROFILE + "/day?date=" + earlier, token=self.login, status=400)
        self.assertEqual([], self.request(path + "/day?date=" + earlier)["apps"])
        self.assertEqual([], self.request(path)["years"])
        self.assertEqual(2025, self.request(path)["year"])
        self.assertEqual("2024-01-01", self.request(path + "?year=2024")["startDate"])
        for invalid in ("", "0", "0001", "1969", "2026", "9999", "02024", "2024.0", "+2024", "2024%20",
                        "2024&year=2024", "2024&year=", "%EF%BC%92%EF%BC%90%EF%BC%92%EF%BC%94"):
            self.request(path + "?year=" + invalid, status=400)
        self.request(path + "/day", status=400)
        for invalid in ("", "2025-02-30", "1969-12-31", self.today.replace("-", ""), self.today + "&date=",
                        str(start + dt.timedelta(days=182))):
            self.request(path + "/day?date=" + invalid, status=400)

    def test_calendar_uses_server_new_year_and_one_account_across_all_years(self):
        # The server is already in 2026, UTC is still in 2025.
        midnight = dt.datetime.fromisoformat("2026-01-01T00:10:00+05:30")
        with patch("vrtime_server.now_ms", return_value=int(midnight.timestamp() * 1000)):
            dates = ["2022-08-15", "2024-02-28", "2024-02-29", "2024-03-01",
                     "2025-12-29", "2025-12-30", "2025-12-31", "2026-01-01", "2026-01-01"]
            sessions = []
            for i, date in enumerate(dates):
                start = dt.datetime.fromisoformat(date + "T00:01:00+05:30")
                sessions.append({"sessionId": str(i), "packageName": "game", "appName": "Game",
                                 "deviceId": str(i), "startTimeMs": int(start.timestamp() * 1000),
                                 "durationMs": 1000, "platform": "pcvr" if i == 0 else "quest"})
            extra = [
                dict(sessions[1], sessionId="transport", category="streaming", localDate="2025-12-28"),
                dict(sessions[1], sessionId="deleted", localDate="2025-12-27"),
                dict(sessions[1], sessionId="future", localDate="2026-01-02"),
                dict(sessions[1], sessionId="ancient", localDate="0001-01-01"),
            ]
            self.store.push_sync({"deviceId": "a", "sessions": sessions + extra, "baselines": [
                {"baselineId": "old", "packageName": "old-title", "appName": "Old title", "durationMs": 10_000}
            ]}, user_id=self.uid)
            self.store.push_sync({"deviceId": "a", "sessions": [{"sessionId": "deleted", "deleted": True}]},
                                 user_id=self.uid)
            other = self.store.register_user("other", "password")["user"]["userId"]
            self.store.push_sync({"deviceId": "b", "sessions": [dict(sessions[1], localDate="2001-01-01")]},
                                 user_id=other)
            path = PUBLIC + self.enable()
            current = self.request(path)
            self.assertEqual(2026, current["year"])
            self.assertEqual([2026, 2025, 2024, 2022], current["years"])
            [game] = current["calendarGames"]
            self.assertEqual(current["years"], game["years"])
            self.assertEqual({"2026-01-01": 2000}, game["dailyMs"])
            self.assertEqual("2026-01-01", current["today"])
            self.assertEqual([{"date": "2026-01-01", "totalMs": 2000, "sessionCount": 2}], current["heatmap"])
            self.assertEqual(1, current["summary"]["activeDays"])
            self.assertEqual(2000, current["summary"]["windowMs"])
            self.assertEqual(8, current["summary"]["lifetimeActiveDays"])
            self.assertEqual(4, current["summary"]["lifetimeLongestStreak"])
            self.assertEqual(5000, current["summary"]["last7DaysMs"])
            self.assertEqual(19_000, current["summary"]["totalMs"])
            self.assertEqual([10_000, 9000], [a["totalMs"] for a in current["apps"]])
            self.assertEqual("", current["apps"][0]["lastDate"])
            self.assertEqual("2026-01-01", current["apps"][1]["lastDate"])
            for forbidden in ("legacy", "历史存量"):
                self.assertNotIn(forbidden, json.dumps(current, ensure_ascii=False))
            for year in (2022, 2023, 2024, 2025, 2026):
                data = self.request(path + "?year=" + str(year))
                self.assertEqual(year, data["year"])
                self.assertEqual(f"{year}-01-01", data["startDate"])
                self.assertEqual(current["today"], data["today"])
                self.assertEqual(current["apps"], data["apps"])
                expected = [d for d in dates if d.startswith(str(year))]
                self.assertEqual({d: expected.count(d) * 1000 for d in expected},
                                 data["calendarGames"][0]["dailyMs"])
                self.assertEqual(game["id"], data["calendarGames"][0]["id"])
                self.assertEqual(sorted(set(expected)), [d["date"] for d in data["heatmap"]])
                self.assertEqual(len(set(expected)), data["summary"]["activeDays"])
                self.assertEqual(len(expected) * 1000, data["summary"]["windowMs"])
                for key in ("lifetimeActiveDays", "lifetimeLongestStreak", "todayMs", "last7DaysMs", "totalMs"):
                    self.assertEqual(current["summary"][key], data["summary"][key])

            hidden = self.request(path + "/day?date=2024-02-29&showTimes=true")
            self.assertEqual(1000, hidden["totalMs"])
            self.assertEqual([], hidden["apps"][0]["sessions"])
            self.assertEqual(0, self.request(path + "/day?date=2025-12-28")["totalMs"])
            self.assertEqual(path, PUBLIC + self.enable(showTimes=True))
            shown = self.request(path + "/day?date=2024-02-29")
            self.assertEqual(sessions[2]["startTimeMs"], shown["apps"][0]["sessions"][0]["startTimeMs"])
            self.request(SHARE, "DELETE", token=self.login)
            self.request(path + "?year=2024", status=404)
            self.request(path + "/day?date=2024-02-29", status=404)

    def test_calendar_defaults_to_last_play_and_groups_by_game_across_years(self):
        path = PUBLIC + self.enable()
        def played(day, package, name):
            start = dt.datetime.fromisoformat(day + "T12:00:00+05:30")
            return {"sessionId": day, "packageName": package, "appName": name, "durationMs": 60_000,
                    "startTimeMs": int(start.timestamp() * 1000)}

        self.store.push_sync({"deviceId": "a", "sessions": [
            played("2022-12-05", "private.original", "Sample Game"),
            played("2022-12-06", "private.sequel", "Sample Game 2"),
        ]}, user_id=self.uid)
        single = self.request(path)
        self.assertEqual(2022, single["year"])
        self.assertEqual([2022], single["years"])
        self.store.push_sync({"deviceId": "b", "sessions": [
            played("2024-02-29", "private.port", "Sample-Game"),
        ]}, user_id=self.uid)
        data = self.request(path)
        self.assertEqual([2024, 2022], data["years"])
        first, sequel = data["calendarGames"]
        self.assertEqual([2024, 2022], first["years"])
        self.assertEqual({"2024-02-29": 60_000}, first["dailyMs"])
        self.assertEqual([2022], sequel["years"])
        self.assertEqual({}, sequel["dailyMs"])
        self.assertNotEqual(first["id"], sequel["id"])
        [app] = self.request(path + "/day?date=2024-02-29")["apps"]
        self.assertEqual(first["id"], app["gameId"])
        self.assertEqual("Sample Game", app["appName"])
        self.assertNotIn("private.", json.dumps([data, app]))
        self.assertEqual([], self.request(PROFILE, token=self.login)["calendarGames"])

    def test_private_calendars_share_one_annual_window_without_changing_posters(self):
        def session(date, game, platform):
            start = dt.datetime.fromisoformat(date + "T09:00:00+05:30")
            return {"sessionId": date + game, "packageName": "sample." + game, "appName": game,
                    "startTimeMs": int(start.timestamp() * 1000), "durationMs": 60_000, "platform": platform}

        self.store.push_sync({"deviceId": "a", "sessions": [
            session("2020-02-29", "Flight", "pico"), session("2020-02-29", "Trail", "quest"),
            session("2020-12-31", "Flight", "pico"), session("2023-03-15", "Trail", "quest"),
            session("2024-09-04", "Flight", "pico"), session("2026-01-01", "Future", "pico")
        ], "baselines": [{"baselineId": "old", "packageName": "classic", "durationMs": 2_000}]},
                             user_id=self.uid)
        self.assertFalse(self.store.get_share(self.uid)["enabled"])
        for path in (PROFILE, "/api/v1/stats/overview"):
            annual = path + "?calendar=annual"
            self.request(annual, status=401)
            default = self.request(annual, token=self.login)
            self.assertEqual([2024, 2023, 2020], default["years"])
            self.assertEqual(2024, default["year"])
            self.assertEqual(["2024-09-04"], [d["date"] for d in default["heatmap"]])
            selected = self.request(annual + "&year=2020", token=self.login)
            self.assertEqual("2020-01-01", selected["startDate"])
            self.assertEqual(["2020-02-29", "2020-12-31"], [d["date"] for d in selected["heatmap"]])
            games = {g["appName"]: g for g in selected["calendarGames"]}
            self.assertEqual({"Flight", "Trail"}, set(games))
            self.assertEqual([2024, 2020], games["Flight"]["years"])
            self.assertEqual([2023, 2020], games["Trail"]["years"])
            self.assertEqual({"2020-02-29": 60_000}, games["Trail"]["dailyMs"])
            self.assertEqual(2, selected["summary"]["activeDays"])
            self.assertEqual(180_000, selected["summary"]["windowMs"])
            for data in (default, selected):
                self.assertEqual(4, data["summary"]["lifetimeActiveDays"])
                self.assertEqual(302_000, data["summary"]["totalMs"])
                self.assertEqual(2_000, data["summary"]["legacyMs"])
            self.assertNotIn("year", self.request(path, token=self.login))
            self.assertEqual([], self.request(path, token=self.login)["heatmap"])
        quest = self.request("/api/v1/stats/overview?calendar=annual&platform=quest", token=self.login)
        self.assertEqual([2023, 2020], quest["years"])
        self.assertEqual(2023, quest["year"])
        for path in (PROFILE + "/day", "/api/v1/stats/day"):
            day = self.request(path + "?calendar=annual&date=2020-02-29", token=self.login)
            self.assertEqual(120_000, day["totalMs"])
            self.assertEqual(2, len(day["apps"]))
            self.assertTrue(all(app["sessions"] for app in day["apps"]))
        self.assertFalse(self.store.get_share(self.uid)["enabled"])

    def test_private_calendar_empty_and_invalid_input(self):
        for path in (PROFILE, "/api/v1/stats/overview"):
            calendar = self.request(path + "?calendar=annual", token=self.login)
            self.assertEqual(2025, calendar["year"])
            self.assertEqual([], calendar["years"])
            for invalid in ("", "1969", "2026", "24", "2024&year=2024", "2024&year=", "2024.0"):
                self.request(path + "?calendar=annual&year=" + invalid, token=self.login, status=400)
        for path in (PROFILE + "/day", "/api/v1/stats/day"):
            for invalid in ("", "2024-02-30", "1969-12-31", "2026-01-01", "2024-01-01&date="):
                self.request(path + "?calendar=annual&date=" + invalid, token=self.login, status=400)

    def test_baselines_and_invalid_old_imports_do_not_create_active_days(self):
        path = PUBLIC + self.enable()
        self.store.push_sync({
            "deviceId": "old",
            "sessions": [{"sessionId": sid, "packageName": "invalid", "startTimeMs": NOW - 60_000,
                          "durationMs": 1000} for sid in ("bad-date", "zero")],
            "baselines": [{"baselineId": "total", "packageName": "game", "durationMs": 90_000}],
        }, user_id=self.uid)
        # Exercise rows from old databases that current sync validation would reject.
        with self.store._connect() as conn:
            conn.execute("UPDATE play_sessions SET duration_ms = 0 WHERE session_id = 'zero'")
            conn.execute("UPDATE play_sessions SET local_date = '2025-02-30' WHERE session_id = 'bad-date'")
        data = self.request(path)
        self.assertEqual([], data["heatmap"])
        self.assertEqual([], data["years"])
        self.assertEqual([], data["calendarGames"])
        self.assertEqual(90_000, data["summary"]["totalMs"])
        self.assertEqual(0, data["summary"]["lifetimeActiveDays"])
        self.assertEqual(0, data["summary"]["lifetimeLongestStreak"])
        self.assertEqual(0, data["summary"]["windowMs"])
        self.assertEqual([""], [app["lastDate"] for app in data["apps"]])
        self.assertEqual([], self.request(path + "/day?date=" + self.today)["apps"])
        private = self.request(PROFILE, token=self.login)
        self.assertEqual("历史存量", private["apps"][0]["lastDate"])
        self.assertEqual(90_000, private["apps"][0]["legacyMs"])

    def test_leaderboard_requires_opt_in_and_preserves_the_link(self):
        route = "/api/v1/leaderboard"
        self.store.push_sync({"deviceId": "quest", "baselines": [
            {"baselineId": "one", "packageName": "test.game", "appName": "Example", "durationMs": 60000},
        ]}, user_id=self.uid)
        link = self.enable()
        self.assertEqual([], self.request(route)["players"])
        self.request(SHARE, "POST", {"displayName": "Player", "listed": "false"}, token=self.login, status=400)
        self.assertEqual(link, self.enable(listed=True))
        self.assertTrue(self.request(SHARE, token=self.login)["listed"])
        self.assertEqual(link, self.enable(displayName="Player", showTimes=True))
        board = self.request(route)
        self.assertEqual("no-store", self.headers["Cache-Control"])
        profile_id = board["players"][0]["profileId"]
        self.assertNotEqual(link, profile_id)
        self.assertEqual([{"displayName": "Player", "profileId": profile_id, "totalMs": 60000}], board["players"])
        self.request("/p/" + profile_id)
        self.assertEqual(self.request(PUBLIC + link), self.request(PUBLIC + profile_id))
        self.request(SHARE, token=profile_id, status=401)
        detail = route + "?game=" + board["games"][0]["id"]
        self.assertEqual(board["players"], self.request(detail)["players"])
        for path in (route+"?game=", detail+"&game=other", route+"?game=../private"):
            self.request(path, status=400)
        self.assertEqual(link, self.enable(listed=False))
        self.assertEqual([], self.request(route)["players"])
        self.request("/p/" + profile_id, status=404)
        self.request(PUBLIC + profile_id, status=404)
        self.request(PUBLIC + profile_id + "/day?date=" + self.today, status=404)
        self.request(detail, status=404)
        self.assertEqual(60000, self.request(PUBLIC+link)["summary"]["totalMs"])
        self.enable(listed=True)
        rejoined = self.request(route)["players"][0]["profileId"]
        self.assertNotEqual(profile_id, rejoined)
        self.enable(rotate=True)
        self.request(PUBLIC + rejoined, status=404)
        rotated = self.request(route)["players"][0]["profileId"]
        self.request(PUBLIC + rotated)
        self.request(SHARE, "DELETE", token=self.login)
        self.request(PUBLIC + rotated, status=404)
        self.assertEqual([], self.request(route)["players"])
        self.enable()
        self.assertEqual([], self.request(route)["players"])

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
