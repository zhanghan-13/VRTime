import http.client
import json
import tempfile
import threading
import unittest
from pathlib import Path

from vrtime_server import VRTimeHTTPServer, VRTimeStore


class HeadsetTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.store = VRTimeStore(Path(directory.name) / "headset.db", tz_offset_minutes=330)
        self.server = VRTimeHTTPServer(("127.0.0.1", 0), self.store, "")
        thread = threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True)
        thread.start()
        self.addCleanup(thread.join, 3)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def get(self, path, token=None, status=200, mime="application/json"):
        conn = http.client.HTTPConnection(*self.server.server_address, timeout=5)
        try:
            conn.request("GET", path, headers={"Authorization": f"Bearer {token}"} if token else {})
            response = conn.getresponse()
            data = response.read()
            self.assertEqual(status, response.status, path)
            self.assertEqual(mime, response.headers.get_content_type())
            return json.loads(data) if mime == "application/json" else data
        finally:
            conn.close()

    def test_headset_uses_dashboard_shell(self):
        home = self.get("/", mime="text/html")
        for path in ("/headset", "/headset/"):
            self.assertEqual(home, self.get(path, mime="text/html"))
        self.assertTrue(self.get("/assets/headset.css", mime="text/css"))
        self.assertTrue(self.get("/assets/headset.js", mime="text/javascript"))

    def test_recent_sessions_are_private_filtered_and_limited_after_merging(self):
        path = "/api/v1/stats/apps"
        recent = path + "?recent=1"
        self.get(recent, status=401)
        account = self.store.register_user("player", "password")
        token, uid = account["token"], account["user"]["userId"]
        starts = [1_760_000_000_000 + i * 3_600_000 for i in range(10)]
        sessions = [
            {"sessionId": str(i), "startTimeMs": start, "endTimeMs": start + 90_000,
             "durationMs": 60_000, "deviceName": "My headset", "platform": "pcvr" if i % 2 else "quest",
             "packageName": "steam:620980" if i % 2 else "com.beatgames.beatsaber",
             "category": "streaming" if i % 2 else "standalone"}
            for i, start in enumerate(starts)
        ]
        self.store.push_sync({
            "deviceId": "private", "sessions": sessions[::-1],
            "baselines": [{"baselineId": "old", "packageName": "old", "durationMs": 6000}],
        }, user_id=uid)
        data = self.get(recent, token)
        self.assertEqual(330, data["tzOffsetMinutes"])
        game, baseline = data["apps"]
        self.assertEqual([], baseline["recentSessions"])
        self.assertEqual(10, game["sessionCount"])
        rows = game["recentSessions"]
        self.assertEqual(starts[::-1][:8], [s["startTimeMs"] for s in rows])
        self.assertEqual({"localDate", "startTimeMs", "endTimeMs", "durationMs", "deviceName", "platform"}, set(rows[0]))
        self.assertEqual(60_000, rows[0]["durationMs"])
        for query, platform in (("&platform=quest", "quest"), ("&category=streaming", "pcvr")):
            [app] = self.get(recent + query, token)["apps"]
            self.assertEqual([platform] * 5, [s["platform"] for s in app["recentSessions"]])
        for app in data["apps"]:
            del app["recentSessions"]
        self.assertEqual({"apps": data["apps"]}, self.get(path, token))
        other = self.store.register_user("other", "password")["token"]
        self.assertEqual([], self.get(recent, other)["apps"])
        share = self.store.set_share(uid, {"displayName": "Player"})
        public = self.get("/api/v1/public/" + share["token"] + "?recent=1")
        self.assertNotIn("recentSessions", json.dumps(public))
