import json
import os
import sqlite3
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest.mock import Mock, patch

from vrtime_server import (
    DISCOVERY_MAGIC,
    LanDiscoveryResponder,
    PCVRAutoWatcher,
    VRTimeHTTPServer,
    VRTimeStore,
    main,
)


class ServerOptionsTest(unittest.TestCase):
    def test_discovery_defaults_on_but_can_be_disabled_on_a_public_server(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            env = {
                "VRTIME_DB_PATH": str(Path(tmpdir) / "test.db"),
                "VRTIME_HOST": "127.0.0.1",
                "VRTIME_PORT": "0",
                "VRTIME_AUTO_PCVR_WATCH": "0",
            }
            with patch.dict(os.environ, env), patch.object(VRTimeHTTPServer, "serve_forever"), \
                    patch("vrtime_server.LanDiscoveryResponder") as discovery:
                os.environ["VRTIME_ENABLE_DISCOVERY"] = "0"
                main()
                discovery.assert_not_called()
                del os.environ["VRTIME_ENABLE_DISCOVERY"]
                main()
                discovery.return_value.start.assert_called_once_with()
                discovery.return_value.stop.assert_called_once_with()


class VRTimeServerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmpdir = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmpdir.name) / "test.db"
        self.store = VRTimeStore(self.db_path, tz_offset_minutes=480)
        self.token = "test-secret-token"
        self.server = VRTimeHTTPServer(("127.0.0.1", 0), self.store, self.token)
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)
        self.tmpdir.cleanup()

    def _req(
        self,
        path: str,
        method: str = "GET",
        body: dict | None = None,
        token: str | None = "DEFAULT",
        extra_headers: dict[str, str] | None = None,
    ) -> tuple[int, dict | bytes]:
        url = f"http://127.0.0.1:{self.port}{path}"
        headers = dict(extra_headers or {})
        effective = self.token if token == "DEFAULT" else token
        if effective:
            headers["Authorization"] = f"Bearer {effective}"
        data = None
        if body is not None:
            data = json.dumps(body).encode("utf-8")
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(url, data=data, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=5) as resp:
                raw = resp.read()
                ctype = resp.headers.get("Content-Type", "")
                if "application/json" in ctype:
                    return resp.status, json.loads(raw.decode("utf-8"))
                return resp.status, raw
        except urllib.error.HTTPError as err:
            with err:
                raw = err.read()
            try:
                return err.code, json.loads(raw.decode("utf-8"))
            except Exception:
                return err.code, raw

    def test_health_and_auth(self) -> None:
        status, data = self._req("/api/v1/health", token=None)
        self.assertEqual(status, 200)
        self.assertEqual(data["status"], "ok")
        self.assertEqual(data["app"], "VRTime")
        self.assertEqual(data["authModes"], ["account"])

        status, _ = self._req("/api/v1/devices", token="wrong-token")
        self.assertEqual(status, 401)

    @patch.dict(os.environ, VRTIME_ALLOW_REGISTRATION="0")
    def test_private_server_accepts_existing_users_but_disables_registration(self) -> None:
        owner = self.store.register_user("owner", "password")["user"]
        status, error = self._req("/api/v1/auth/register", "POST", {"username": "new", "password": "secret"}, None)
        self.assertEqual(403, status)
        self.assertIn("关闭注册", error["error"])
        status, login = self._req("/api/v1/auth/login", "POST", {"account": "owner", "password": "password"}, None)
        self.assertEqual(200, status)
        self.assertEqual(owner, login["user"])
        self.assertEqual(200, self._req("/api/v1/sync/pull", token=login["token"])[0])

    def test_unconfigured_legacy_token_does_not_grant_access(self) -> None:
        self.server.sync_token = ""
        legacy = {"deviceId": "legacy", "baselines": [
            {"baselineId": "old", "packageName": "game", "durationMs": 60_000}
        ]}
        self.store.push_sync(legacy)
        self.assertEqual(401, self._req("/api/v1/sync/pull", token=None)[0])
        self.assertEqual(401, self._req("/api/v1/import", "POST", legacy, None)[0])
        self.assertEqual(401, self._req("/api/v1/export", token="expired-token")[0])
        self.assertEqual(401, self._req("/api/v1/devices", token=None, extra_headers={"Authorization": "Basic hi"})[0])
        token = self.store.register_user("player", "password")["token"]
        self.assertEqual([], self._req("/api/v1/sync/pull?sinceRevision=0", token=token)[1]["baselines"])
        with sqlite3.connect(self.db_path) as conn:
            conn.execute("UPDATE auth_tokens SET expires_at_ms = ?", (int(time.time() * 1000),))
        conn.close()
        self.assertEqual(401, self._req("/api/v1/auth/me", token=token)[0])

    def test_import_cannot_delete_or_rewind_synced_sessions(self) -> None:
        row = {"sessionId": "headset", "deviceId": "pico", "platform": "pico", "packageName": "game",
               "startTimeMs": 1_760_000_000_000, "durationMs": 60_000}
        self.store.push_sync({"deviceId": "pico", "syncVersion": 2, "sessions": [row]})
        backup = self._req("/api/v1/export")[1]
        prior = self.store.pull_sync(since_revision=0)["revision"]
        self.store.push_sync({"deviceId": "pico", "syncVersion": 2,
                              "sessions": [dict(row, durationMs=120_000, revision=prior)]})
        revision = self.store.pull_sync(since_revision=0)["revision"]
        for payload in (backup, {"sessions": [dict(row, deleted=True)]}):
            status, ack = self._req("/api/v1/import", "POST", payload)
            self.assertEqual(200, status)
            self.assertEqual(0, ack["accepted"])
        self.assertEqual(120_000, self.store.get_overview()["summary"]["totalMs"])
        self.assertEqual(revision, self.store.pull_sync(since_revision=revision)["revision"])

    def test_import_only_live_pc_source_can_correct_downward(self) -> None:
        row = {"sessionId": "steamvr:steam:1:1", "deviceId": "pc-steamvr", "platform": "pcvr",
               "packageName": "steam:1", "startTimeMs": 1_760_000_000_000, "durationMs": 120_000}
        device = {"deviceId": "pc-steamvr", "platform": "pcvr"}
        self.store.push_sync({"device": device, "sessions": [row]})
        backup = {"sessions": [dict(row, durationMs=60_000)]}
        self.assertEqual(1, self._req("/api/v1/import", "POST", backup)[1]["conflicts"])
        self.assertEqual(1, self._req("/api/v1/import", "POST", dict(backup, device=device))[1]["accepted"])
        self.assertEqual(60_000, self.store.get_overview()["summary"]["totalMs"])

    def test_multi_user_accounts_and_strict_isolation(self) -> None:
        # Register User A & User B
        st_a, reg_a = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "alice", "email": "alice@example.com", "password": "password123", "displayName": "Alice"},
        )
        self.assertEqual(st_a, 200)
        token_a = reg_a["token"]
        self.assertTrue(token_a.startswith("vrt_"))
        self.assertEqual(reg_a["user"]["username"], "alice")

        st_b, reg_b = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "bob", "password": "password456"},
        )
        self.assertEqual(st_b, 200)
        token_b = reg_b["token"]

        # Duplicate registration fails
        st_dup, _ = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "ALICE", "password": "password999"},
        )
        self.assertEqual(st_dup, 400)

        # Login with email works
        st_login, login_a = self._req(
            "/api/v1/auth/login",
            method="POST",
            token=None,
            body={"account": "alice@example.com", "password": "password123"},
        )
        self.assertEqual(st_login, 200)
        self.assertEqual(login_a["user"]["username"], "alice")

        # Alice pushes a session
        st_push, _ = self._req(
            "/api/v1/sync/push",
            method="POST",
            token=token_a,
            body={
                "device": {"deviceId": "q3-alice", "deviceName": "Alice Quest 3", "platform": "quest"},
                "sessions": [{
                    "sessionId": "s-1",
                    "packageName": "com.beatgames.beatsaber",
                    "appName": "Beat Saber",
                    "category": "standalone",
                    "startTimeMs": 1733313600000,
                    "endTimeMs": 1733315400000,
                    "durationMs": 1800000,
                    "localDate": "2024-12-04",
                }],
            },
        )
        self.assertEqual(st_push, 200)

        # Bob MUST NOT see Alice's data
        st_bob_apps, bob_apps = self._req("/api/v1/stats/apps", token=token_b)
        self.assertEqual(st_bob_apps, 200)
        self.assertEqual(len(bob_apps["apps"]), 0)

        st_alice_apps, alice_apps = self._req("/api/v1/stats/apps", token=token_a)
        self.assertEqual(st_alice_apps, 200)
        self.assertEqual(len(alice_apps["apps"]), 1)

        # Logout revokes token
        st_out, _ = self._req("/api/v1/auth/logout", method="POST", token=token_a)
        self.assertEqual(st_out, 200)
        st_after, _ = self._req("/api/v1/auth/me", token=token_a)
        self.assertEqual(st_after, 401)

    def test_direct_headset_account_login_and_sync_flow(self) -> None:
        # 1. User registers on Web
        _, reg = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "vrplayer", "password": "secret123", "displayName": "VR 玩家"},
        )
        web_token = reg["token"]

        # 2. Headset logs in directly with username + password (Scheme A: no pairing code!)
        st_login, login = self._req(
            "/api/v1/auth/login",
            method="POST",
            token=None,
            body={
                "account": "vrplayer",
                "password": "secret123",
                "clientType": "headset",
                "deviceId": "pico4u-01",
                "deviceName": "PICO 4 Ultra",
            },
        )
        self.assertEqual(st_login, 200)
        headset_token = login["token"]
        self.assertTrue(headset_token.startswith("vrt_"))
        self.assertEqual(login["user"]["username"], "vrplayer")

        # 3. Verify legacy pairing endpoint is removed (404 even when authenticated)
        st_pair, _ = self._req(
            "/api/v1/auth/pair/start",
            method="POST",
            token=web_token,
            body={"deviceId": "pico4u-01", "deviceName": "PICO 4 Ultra", "platform": "pico"},
        )
        self.assertEqual(st_pair, 404)

        # 4. Headset pushes data using issued token -> visible on Web dashboard!
        st_push, _ = self._req(
            "/api/v1/sync/push",
            method="POST",
            token=headset_token,
            body={
                "device": {"deviceId": "pico4u-01", "deviceName": "PICO 4 Ultra", "platform": "pico"},
                "baselines": [{
                    "baselineId": "headset:pico4u-01:com.vrchat.pico",
                    "platform": "pico",
                    "packageName": "com.vrchat.pico",
                    "appName": "VRChat",
                    "category": "standalone",
                    "durationMs": 3600000,
                    "source": "headset_usage_stats",
                }],
            },
        )
        self.assertEqual(st_push, 200)

        st_web_apps, web_apps = self._req("/api/v1/stats/apps", token=web_token)
        self.assertEqual(st_web_apps, 200)
        self.assertEqual(len(web_apps["apps"]), 1)
        self.assertEqual(web_apps["apps"][0]["appName"], "VRChat")
        self.assertEqual(web_apps["apps"][0]["picoMs"], 3600000)

    def test_cross_platform_game_unification_and_custom_alias(self) -> None:
        _, reg = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "crossplay", "password": "secret123"},
        )
        tok = reg["token"]

        # Push VRChat across 3 different platforms with 3 different package IDs!
        self._req(
            "/api/v1/sync/push",
            method="POST",
            token=tok,
            body={
                "device": {"deviceId": "q3-1", "deviceName": "Meta Quest 3", "platform": "quest"},
                "sessions": [{
                    "sessionId": "q3:vrchat:1",
                    "packageName": "com.vrchat.oculus.quest",
                    "appName": "VRChat",
                    "category": "standalone",
                    "startTimeMs": 1733313600000,
                    "endTimeMs": 1733317200000,
                    "durationMs": 3600000,  # 1h Quest
                    "localDate": "2024-12-04",
                }],
                "baselines": [
                    {
                        "baselineId": "pico:vrchat",
                        "platform": "pico",
                        "packageName": "com.vrchat.pico",
                        "appName": "VRChat",
                        "category": "standalone",
                        "durationMs": 7200000,  # 2h PICO
                        "source": "headset_usage_stats",
                    },
                    {
                        "baselineId": "steam:438100",
                        "platform": "pcvr",
                        "packageName": "steam:438100",
                        "appName": "VRChat",
                        "category": "streaming",
                        "durationMs": 10800000,  # 3h PCVR Steam
                        "source": "steam_import",
                    },
                    # Two custom indie packages with different names/packages
                    {
                        "baselineId": "q3:indie",
                        "platform": "quest",
                        "packageName": "com.studio.questgame",
                        "appName": "Indie Quest Ed",
                        "category": "standalone",
                        "durationMs": 1800000,
                        "source": "headset_usage_stats",
                    },
                    {
                        "baselineId": "pico:indie",
                        "platform": "pico",
                        "packageName": "com.studio.picogame",
                        "appName": "Indie Pico Ed",
                        "category": "standalone",
                        "durationMs": 1200000,
                        "source": "headset_usage_stats",
                    },
                ],
            },
        )

        status, apps_res = self._req("/api/v1/stats/apps", token=tok)
        self.assertEqual(status, 200)
        apps = apps_res["apps"]
        # VRChat merged into ONE unified game across 3 platforms!
        vrchat = next(a for a in apps if a["canonicalId"] == "game:vrchat")
        self.assertEqual(vrchat["appName"], "VRChat")
        self.assertEqual(vrchat["totalMs"], 21600000)  # 6h total
        self.assertEqual(vrchat["questMs"], 3600000)
        self.assertEqual(vrchat["picoMs"], 7200000)
        self.assertEqual(vrchat["pcvrMs"], 10800000)
        self.assertEqual(vrchat["platformCount"], 3)
        self.assertEqual(len(vrchat["packages"]), 3)

        # Now user manually merges the two indie packages into one game!
        st_alias, _ = self._req(
            "/api/v1/games/aliases",
            method="POST",
            token=tok,
            body={
                "aliases": [
                    {"packageName": "com.studio.questgame", "canonicalId": "custom:indie", "displayName": "My Indie VR"},
                    {"packageName": "com.studio.picogame", "canonicalId": "custom:indie", "displayName": "My Indie VR"},
                ]
            },
        )
        self.assertEqual(st_alias, 200)

        _, apps_res2 = self._req("/api/v1/stats/apps", token=tok)
        indie = next(a for a in apps_res2["apps"] if a["canonicalId"] == "custom:indie")
        self.assertEqual(indie["appName"], "My Indie VR")
        self.assertEqual(indie["totalMs"], 3000000)
        self.assertEqual(indie["questMs"], 1800000)
        self.assertEqual(indie["picoMs"], 1200000)
        self.assertEqual(indie["platformCount"], 2)

        # Undo one alias
        st_del, _ = self._req("/api/v1/games/aliases?package=com.studio.picogame", method="DELETE", token=tok)
        self.assertEqual(st_del, 200)
        _, apps_res3 = self._req("/api/v1/stats/apps", token=tok)
        self.assertEqual(len(apps_res3["apps"]), 3)  # VRChat + My Indie VR + Indie Pico Ed

    def test_legacy_sync_and_v11_migration(self) -> None:
        # Verify demo endpoints are permanently removed (404)
        st_seed, _ = self._req("/api/v1/demo/seed", method="POST", body={"days": 30})
        self.assertEqual(st_seed, 404)
        st_clr, _ = self._req("/api/v1/demo/clear", method="DELETE")
        self.assertEqual(st_clr, 404)

        # Verify explicit VRTIME_SYNC_TOKEN still works for headless CLI sync & export
        status, pushed = self._req(
            "/api/v1/sync/push",
            method="POST",
            body={
                "device": {"deviceId": "cli-pc", "deviceName": "PCVR (SteamVR)", "platform": "pcvr"},
                "baselines": [{
                    "baselineId": "cli:steam:438100",
                    "platform": "pcvr",
                    "packageName": "steam:438100",
                    "appName": "VRChat",
                    "category": "streaming",
                    "durationMs": 7_200_000,
                    "source": "steam_import",
                }],
            },
        )
        self.assertEqual(status, 200)
        self.assertEqual(pushed["acceptedBaselines"], 1)

        st_apps, apps_res = self._req("/api/v1/stats/apps")
        self.assertEqual(st_apps, 200)
        vrchat = next(a for a in apps_res["apps"] if a["canonicalId"] == "game:vrchat")
        self.assertEqual(vrchat["pcvrMs"], 7_200_000)

        st_exp, exp = self._req("/api/v1/export?format=json")
        self.assertEqual(st_exp, 200)
        self.assertEqual(exp["app"], "VRTime")
        self.assertEqual(exp["schemaVersion"], 2)

        # Verify automatic migration from a v1.1 SQLite schema (without user_id)
        legacy_db = Path(self.tmpdir.name) / "v11.db"
        conn = sqlite3.connect(str(legacy_db))
        conn.executescript(
            """
            CREATE TABLE devices (
                device_id TEXT PRIMARY KEY, device_name TEXT NOT NULL, platform TEXT NOT NULL,
                app_version TEXT NOT NULL DEFAULT '', last_sync_at_ms INTEGER NOT NULL, created_at_ms INTEGER NOT NULL
            );
            CREATE TABLE play_sessions (
                session_id TEXT PRIMARY KEY, device_id TEXT NOT NULL, device_name TEXT NOT NULL DEFAULT '',
                platform TEXT NOT NULL, package_name TEXT NOT NULL, app_name TEXT NOT NULL, category TEXT NOT NULL,
                start_time_ms INTEGER NOT NULL, end_time_ms INTEGER NOT NULL, duration_ms INTEGER NOT NULL,
                local_date TEXT NOT NULL, streaming_client TEXT NOT NULL DEFAULT '', updated_at_ms INTEGER NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE legacy_baselines (
                baseline_id TEXT PRIMARY KEY, platform TEXT NOT NULL, package_name TEXT NOT NULL,
                app_name TEXT NOT NULL, category TEXT NOT NULL, duration_ms INTEGER NOT NULL,
                source TEXT NOT NULL DEFAULT 'manual', note TEXT NOT NULL DEFAULT '', updated_at_ms INTEGER NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0
            );
            INSERT INTO devices VALUES ('pico-old', 'PICO 4 Ultra', 'pico', '1.1.0', 1000, 1000);
            INSERT INTO legacy_baselines VALUES ('b1', 'pico', 'com.vrchat.pico', 'VRChat', 'standalone', 3600000, 'headset_usage_stats', '', 1000, 0);
            """
        )
        conn.commit()
        conn.close()

        migrated = VRTimeStore(legacy_db)
        apps_migrated = migrated.get_apps()
        self.assertEqual(len(apps_migrated), 1)
        self.assertEqual(apps_migrated[0]["appName"], "VRChat")
        self.assertEqual(apps_migrated[0]["totalMs"], 3600000)

    def test_streaming_transport_vs_pcvr_game_no_double_counting(self) -> None:
        _, reg = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "pcvrdedup", "password": "secret123"},
        )
        tok = reg["token"]

        base = 1796545800000  # 2026-12-06 16:30 UTC+8
        # Push overlapping PICO 互联 (2h), non-overlapping lobby PICO 互联 (11m), native PICO 视频 (10m) + baselines
        self._req(
            "/api/v1/sync/push",
            method="POST",
            token=tok,
            body={
                "device": {"deviceId": "pico4u", "deviceName": "PICO 4 Ultra", "platform": "pico"},
                "sessions": [
                    {
                        "sessionId": "pico:stream:1",
                        "packageName": "com.picovr.picostreamassistant",
                        "appName": "PICO 互联",
                        "category": "streaming",
                        "startTimeMs": base,
                        "endTimeMs": base + 7_200_000,
                        "durationMs": 7_200_000,
                        "localDate": "2026-12-06",
                        "streamingClient": "PICO 互联",
                    },
                    {
                        "sessionId": "pico:stream:2",
                        "packageName": "com.picovr.picostreamassistant",
                        "appName": "PICO 互联",
                        "category": "streaming",
                        "startTimeMs": base + 18_000_000,
                        "endTimeMs": base + 18_660_000,
                        "durationMs": 660_000,
                        "localDate": "2026-12-06",
                        "streamingClient": "PICO 互联",
                    },
                    {
                        "sessionId": "pico:video:1",
                        "packageName": "com.ss.android.ttvr",
                        "appName": "PICO 视频",
                        "category": "standalone",
                        "startTimeMs": base + 19_000_000,
                        "endTimeMs": base + 19_600_000,
                        "durationMs": 600_000,
                        "localDate": "2026-12-06",
                    },
                ],
                "baselines": [
                    {
                        "baselineId": "headset:pico4u:stream",
                        "platform": "pico",
                        "packageName": "com.picovr.picostreamassistant",
                        "appName": "PICO 互联",
                        "category": "streaming",
                        "durationMs": 22 * 3_600_000,
                        "source": "headset_usage_stats",
                    },
                    {
                        "baselineId": "headset:pico4u:fn2",
                        "platform": "pico",
                        "packageName": "com.halfbrick.fruitninjavr2",
                        "appName": "水果忍者2",
                        "category": "standalone",
                        "durationMs": 3_600_000,
                        "source": "headset_usage_stats",
                    },
                ],
            },
        )
        self._req(
            "/api/v1/sync/push",
            method="POST",
            token=tok,
            body={
                "device": {"deviceId": "pc-steamvr", "deviceName": "PCVR · PICO 4 Ultra", "platform": "pcvr"},
                "sessions": [{
                    "sessionId": "steamvr:steam:1540210:1",
                    "packageName": "steam:1540210",
                    "appName": "Arizona Sunshine 2",
                    "category": "streaming",
                    "startTimeMs": base,
                    "endTimeMs": base + 7_200_000,
                    "durationMs": 7_200_000,
                    "localDate": "2026-12-06",
                    "streamingClient": "PICO 互联 / SteamVR",
                }],
                "baselines": [{
                    "baselineId": "steam_import:pcvr:steam:546560",
                    "platform": "pcvr",
                    "packageName": "steam:546560",
                    "appName": "Half-Life: Alyx",
                    "category": "streaming",
                    "durationMs": 12 * 3_600_000,
                    "source": "steam_import",
                }],
            },
        )

        st_ov, ov = self._req("/api/v1/stats/overview?days=30", token=tok)
        self.assertEqual(st_ov, 200)
        # Lifetime = 2h AS2 + 10m PICO 视频 + 12h Alyx + 1h Fruit Ninja 2 (ALL PICO 互联 dropped!)
        self.assertEqual(ov["summary"]["totalMs"], 15 * 3_600_000 + 600_000)
        st_day, day = self._req("/api/v1/stats/day?date=2026-12-06", token=tok)
        self.assertEqual(st_day, 200)
        self.assertEqual(day["totalMs"], 7_800_000)
        self.assertEqual([a["appName"] for a in day["apps"]], ["Arizona Sunshine 2", "PICO 视频"])

        # Top apps list excludes PICO 互联 completely
        st_apps, apps_res = self._req("/api/v1/stats/apps", token=tok)
        self.assertEqual(st_apps, 200)
        self.assertEqual(
            [a["appName"] for a in apps_res["apps"]],
            ["Half-Life: Alyx", "Arizona Sunshine 2", "Fruit Ninja VR 2", "PICO 视频"],
        )

        # Switching to the `PICO` filter tab must ALSO exclude PICO 互联 (both 22h baseline & sessions!)
        st_pico_ov, pico_ov = self._req("/api/v1/stats/overview?days=30&platform=pico", token=tok)
        self.assertEqual(st_pico_ov, 200)
        self.assertEqual(pico_ov["summary"]["totalMs"], 3_600_000 + 600_000)
        st_pico_day, pico_day = self._req("/api/v1/stats/day?date=2026-12-06&platform=pico", token=tok)
        self.assertEqual(st_pico_day, 200)
        self.assertEqual(pico_day["totalMs"], 600_000)
        self.assertEqual([a["appName"] for a in pico_day["apps"]], ["PICO 视频"])
        st_pico_apps, pico_apps = self._req("/api/v1/stats/apps?platform=pico", token=tok)
        self.assertEqual(st_pico_apps, 200)
        self.assertEqual([a["appName"] for a in pico_apps["apps"]], ["Fruit Ninja VR 2", "PICO 视频"])

    def test_day_stats_grouped_and_ranked_by_app(self) -> None:
        _, reg = self._req(
            "/api/v1/auth/register",
            method="POST",
            token=None,
            body={"username": "daygroup_user", "password": "secret123"},
        )
        tok = reg["token"]
        base = 1796544000000  # 2026-12-06
        self._req(
            "/api/v1/sync/push",
            method="POST",
            token=tok,
            body={
                "device": {"deviceId": "pc-1", "deviceName": "PCVR (SteamVR)", "platform": "pcvr"},
                "sessions": [
                    {
                        "sessionId": "pc:rm2:1",
                        "packageName": "steam:2081470",
                        "appName": "Red Matter 2",
                        "category": "streaming",
                        "startTimeMs": base + 10 * 60_000,
                        "endTimeMs": base + 20 * 60_000,
                        "durationMs": 600_000,
                        "localDate": "2026-12-06",
                    },
                    {
                        "sessionId": "pc:as2:2",
                        "packageName": "steam:1540210",
                        "appName": "Arizona Sunshine® VR 2",
                        "category": "streaming",
                        "startTimeMs": base + 240 * 60_000,
                        "endTimeMs": base + 295 * 60_000,
                        "durationMs": 3_300_000,
                        "localDate": "2026-12-06",
                    },
                    {
                        "sessionId": "pc:as2:1",
                        "packageName": "steam:1540210",
                        "appName": "Arizona Sunshine® VR 2",
                        "category": "streaming",
                        "startTimeMs": base + 30 * 60_000,
                        "endTimeMs": base + 150 * 60_000,
                        "durationMs": 7_200_000,
                        "localDate": "2026-12-06",
                    },
                ],
            },
        )
        st, day = self._req("/api/v1/stats/day?date=2026-12-06", token=tok)
        self.assertEqual(st, 200)
        self.assertEqual(len(day["apps"]), 2)
        # Ranked descending: Arizona Sunshine 2 (175m, 2 sessions) before Red Matter 2 (10m, 1 session)
        self.assertEqual([a["appName"] for a in day["apps"]], ["Arizona Sunshine 2", "Red Matter 2"])
        self.assertEqual(day["apps"][0]["canonicalId"], "game:arizona_sunshine_2")
        self.assertEqual(day["apps"][0]["totalMs"], 10_500_000)
        self.assertEqual(day["apps"][0]["sessionCount"], 2)
        # Inner sessions sorted chronologically
        s0, s1 = day["apps"][0]["sessions"]
        self.assertLess(s0["startTimeMs"], s1["startTimeMs"])
        self.assertEqual(s0["durationMs"], 7_200_000)
        self.assertEqual(s1["durationMs"], 3_300_000)

    def test_lan_discovery_udp_beacon(self) -> None:
        import socket

        # 1. Verify UDP LAN beacon responds with HTTP port on an ephemeral UDP port
        probe_port = 18788
        responder = LanDiscoveryResponder(http_port=8787, discovery_port=probe_port)
        self.assertTrue(responder.start())
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.settimeout(2.0)
            try:
                sock.sendto(DISCOVERY_MAGIC, ("127.0.0.1", probe_port))
                data, _ = sock.recvfrom(512)
                info = json.loads(data.decode("utf-8"))
                self.assertEqual(info["app"], "VRTime")
                self.assertEqual(info["port"], 8787)
            finally:
                sock.close()
        finally:
            responder.stop()

    def test_pcvr_binding_requires_direct_local_owner(self) -> None:
        watcher = PCVRAutoWatcher(store=self.store, interval_sec=60, enabled=True)
        self.server.pcvr_watcher = watcher
        recover = Mock()
        recover.discover_steam_roots.return_value = []
        recover.pcvr_source_signature.return_value = ()
        recover.recover_all_local_pcvr.return_value = ([], [], {"liveGames": ["test game"]})
        watcher._load_recover_module = Mock(return_value=recover)
        path = "/api/v1/pcvr/watcher"
        scan = "/api/v1/pcvr/scan-local"
        _, reg = self._req("/api/v1/auth/register", "POST", {"username": "owner", "password": "secret123"}, None)
        owner = reg["token"]
        self.assertFalse(self._req(path, token=owner)[1]["bound"])
        self.assertEqual(403, self._req(scan, "POST", {}, owner)[0])
        self.assertEqual(403, self._req(path, "POST", {"enabled": True})[0])  # legacy token
        for body in ({}, {"enabled": "false"}):
            self.assertEqual(400, self._req(path, "POST", body, owner)[0])
        for headers in ({"X-Forwarded-For": "127.0.0.1"}, {"Forwarded": "for=localhost"},
                        {"Host": "example.com"}, {"Origin": "https://example.com"}):
            self.assertFalse(self._req(path, token=owner, extra_headers=headers)[1]["available"])
            self.assertEqual(403, self._req(path, "POST", {"enabled": True}, owner, headers)[0])

        status, ws = self._req(path, "POST", {"enabled": True}, owner)
        self.assertEqual(200, status)
        self.assertTrue(ws["boundToMe"])
        self.assertEqual("owner", ws["boundUser"]["username"])
        self.assertEqual(403, self._req(scan, "POST", {}, owner, {"X-Real-IP": "127.0.0.1"})[0])
        recover.recover_all_local_pcvr.assert_not_called()
        self.assertEqual(200, self._req(scan, "POST", {}, owner)[0])

        self._req("/api/v1/auth/register", "POST", {"username": "other", "password": "secret123"}, None)
        _, login = self._req("/api/v1/auth/login", "POST", {"account": "other", "password": "secret123"}, None)
        other = login["token"]
        _, foreign = self._req(path, token=other)
        self.assertTrue(foreign["bound"])
        self.assertFalse(foreign["boundToMe"])
        self.assertIsNone(foreign["boundUser"])
        self.assertEqual([], foreign["liveGames"])
        self.assertEqual(403, self._req(scan, "POST", {}, other)[0])
        for enabled in (True, False):
            self.assertEqual(403, self._req(path, "POST", {"enabled": enabled}, other)[0])
        recover.recover_all_local_pcvr.assert_called_once_with(include_live=True)
        _, ws = self._req(path, "POST", {"enabled": False}, owner)
        self.assertFalse(ws["bound"])
        self.assertEqual(403, self._req(scan, "POST", {}, owner)[0])
        _, rebound = self._req(path, "POST", {"enabled": True}, other)
        self.assertTrue(rebound["enabled"])
        self.assertEqual([], rebound["liveGames"])


if __name__ == "__main__":
    unittest.main()
