import json
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path

from vrtime_server import VRTimeHTTPServer, VRTimeStore


class VRTimeServerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmpdir.name) / "test.db"
        self.token = "unit-test-secret-token"
        self.store = VRTimeStore(self.db_path, tz_offset_minutes=480)
        self.server = VRTimeHTTPServer(("127.0.0.1", 0), store=self.store, sync_token=self.token)
        self.port = self.server.server_address[1]
        self.base_url = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.tmpdir.cleanup()

    def _req(self, path: str, method: str = "GET", body: dict | None = None, auth: bool = True):
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = f"Bearer {self.token}"
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = urllib.request.Request(f"{self.base_url}{path}", data=data, headers=headers, method=method)
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))

    def _req_raw(self, path: str) -> tuple[int, bytes]:
        req = urllib.request.Request(
            f"{self.base_url}{path}",
            headers={"Authorization": f"Bearer {self.token}"},
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            return resp.status, resp.read()

    def test_health_and_auth(self) -> None:
        status, data = self._req("/api/v1/health", auth=False)
        self.assertEqual(status, 200)
        self.assertEqual(data["status"], "ok")
        self.assertEqual(data["app"], "VR Time")

        with self.assertRaises(urllib.error.HTTPError) as ctx:
            self._req("/api/v1/devices", auth=False)
        self.assertEqual(ctx.exception.code, 401)
        ctx.exception.close()

    def test_multi_device_sessions_baselines_and_export(self) -> None:
        status, push_res = self._req(
            "/api/v1/sync/push",
            method="POST",
            body={
                "device": {"deviceId": "q3-1", "deviceName": "Quest 3", "platform": "quest"},
                "sessions": [
                    {
                        "sessionId": "q3-1:beatsaber:1764840000000",
                        "packageName": "com.beatgames.beatsaber",
                        "appName": "Beat Saber",
                        "category": "standalone",
                        "startTimeMs": 1764840000000,
                        "endTimeMs": 1764841800000,
                        "durationMs": 1800000,
                        "localDate": "2026-12-04",
                    },
                    {
                        "sessionId": "q3-1:vd:1764843600000",
                        "packageName": "com.VirtualDesktop.Android",
                        "appName": "Virtual Desktop",
                        "category": "streaming",
                        "startTimeMs": 1764843600000,
                        "endTimeMs": 1764847200000,
                        "durationMs": 3600000,
                        "localDate": "2026-12-04",
                        "streamingClient": "Virtual Desktop",
                    },
                ],
                "baselines": [
                    {
                        "baselineId": "steam:546560",
                        "platform": "pcvr",
                        "packageName": "steam:546560",
                        "appName": "Half-Life: Alyx",
                        "category": "streaming",
                        "durationMs": 36_000_000,
                        "source": "steam_import",
                        "note": "SteamVR 存量",
                    },
                    {
                        "baselineId": "headset:pico:com.beatgames.beatsaber",
                        "platform": "pico",
                        "packageName": "com.beatgames.beatsaber",
                        "appName": "Beat Saber",
                        "category": "standalone",
                        "durationMs": 72_000_000,
                        "source": "headset_usage_stats",
                        "note": "PICO 历史存量",
                    },
                ],
            },
        )
        self.assertEqual(status, 200)
        self.assertEqual(push_res["accepted"], 2)
        self.assertEqual(push_res["acceptedBaselines"], 2)

        # Pull should return both sessions & baselines
        status, pulled = self._req("/api/v1/sync/pull?since=0&exclude_device=pico-1")
        self.assertEqual(status, 200)
        self.assertEqual(len(pulled["sessions"]), 2)
        self.assertEqual(len(pulled["baselines"]), 2)

        # Overview combines exact + legacy totals without polluting day sessions
        status, overview = self._req("/api/v1/stats/overview?days=30")
        self.assertEqual(status, 200)
        self.assertEqual(overview["summary"]["legacyMs"], 108_000_000)
        self.assertEqual(overview["summary"]["totalMs"], 108_000_000 + 5_400_000)

        # Apps endpoint merges exact + legacy for Beat Saber AND includes baseline-only Half-Life: Alyx
        status, apps_data = self._req("/api/v1/stats/apps")
        self.assertEqual(status, 200)
        by_pkg = {a["packageName"]: a for a in apps_data["apps"]}
        self.assertEqual(by_pkg["com.beatgames.beatsaber"]["exactMs"], 1_800_000)
        self.assertEqual(by_pkg["com.beatgames.beatsaber"]["legacyMs"], 72_000_000)
        self.assertEqual(by_pkg["com.beatgames.beatsaber"]["totalMs"], 73_800_000)
        self.assertEqual(by_pkg["steam:546560"]["totalMs"], 36_000_000)

        # Export v2 JSON & CSV include both sessions and baselines
        status, json_raw = self._req_raw("/api/v1/export?format=json")
        self.assertEqual(status, 200)
        exported = json.loads(json_raw.decode("utf-8"))
        self.assertEqual(exported["schemaVersion"], 2)
        self.assertEqual(exported["sessionCount"], 2)
        self.assertEqual(exported["baselineCount"], 2)

        status, csv_raw = self._req_raw("/api/v1/export?format=csv")
        self.assertEqual(status, 200)
        csv_text = csv_raw.decode("utf-8-sig")
        self.assertIn("Half-Life: Alyx", csv_text)
        self.assertIn("历史存量", csv_text)

    def test_demo_seed_and_clear(self) -> None:
        status, seeded = self._req("/api/v1/demo/seed", method="POST", body={"days": 30})
        self.assertEqual(status, 200)
        self.assertGreater(seeded["seeded"], 10)
        self.assertGreaterEqual(seeded["seededBaselines"], 2)

        status, cleared = self._req("/api/v1/demo/clear", method="DELETE")
        self.assertEqual(status, 200)
        self.assertEqual(cleared["removed"], seeded["seeded"])
        self.assertEqual(cleared["removedBaselines"], seeded["seededBaselines"])


if __name__ == "__main__":
    unittest.main()
