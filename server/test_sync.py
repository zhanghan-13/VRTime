"""Offline regression tests for the sync store. No device, watcher, or network required."""
import io
import json
import sqlite3
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

from vrtime_server import LEGACY_USER_ID, VRTimeRequestHandler, VRTimeStore


MINUTE = 60_000
START = 1_792_000_000_000
GAME = "steam:438100"
ALIAS = {"packageName": GAME, "canonicalId": "custom:test", "displayName": "Test Game"}
PC = {"deviceId": "steam", "platform": "pcvr"}


def session(sid="one", minutes=60, start=START):
    return {
        "sessionId": sid, "packageName": GAME, "platform": "pcvr",
        "startTimeMs": start, "endTimeMs": start + minutes * MINUTE, "durationMs": minutes * MINUTE,
    }


def snapshot(total=120, cutoff=START + 120 * MINUTE):
    return {
        "baselineId": "steam_import:pcvr:" + GAME, "packageName": GAME, "platform": "pcvr",
        "category": "streaming", "source": "steam_import", "durationMs": total * MINUTE,
        "cumulativeMs": total * MINUTE, "coveredFromMs": 0, "coveredUntilMs": cutoff,
    }


class SyncTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "sync.db"
        self.db = VRTimeStore(self.path)

    def push(self, **kw):
        return self.db.push_sync(dict(device=PC, syncVersion=2, **kw))

    def pull(self, revision=0):
        return self.db.pull_sync(since_revision=revision, exclude_device=PC["deviceId"])

    def minutes(self):
        return self.db.get_overview()["summary"]["totalMs"] // MINUTE

    def test_same_millisecond_includes_local_changes_and_legacy_cursor(self):
        with patch("vrtime_server.now_ms", return_value=START):
            legacy = self.db.pull_sync()["serverTimeMs"]
            before = self.pull()["revision"]
            self.push(sessions=[session()])
            first = self.pull(before)
            self.assertEqual(len(first["sessions"]), 1)
            self.assertEqual(first["sessions"][0]["revision"], first["revision"])
            self.assertEqual(len(self.db.pull_sync(legacy)["sessions"]), 1)
            self.assertEqual(self.db.pull_sync(legacy, "steam")["sessions"], [])
            self.push(baselines=[snapshot()], aliases=[ALIAS])
            second = self.pull(first["revision"])
            self.assertEqual([], second["sessions"])
            self.assertEqual(len(second["baselines"]), 1)
            self.assertEqual(len(second["aliases"]), 1)
            self.assertGreater(second["revision"], first["revision"])
            for kind in ("sessions", "baselines", "aliases"):
                self.assertEqual([], self.pull(second["revision"])[kind])
            self.assertEqual(self.db.pull_sync(user_id="other", since_revision=0)["revision"], 0)

    def test_stale_edit_and_retry_never_overwrite_newer_baseline(self):
        item = {"baselineId": "manual", "packageName": GAME, "durationMs": 60 * MINUTE}
        self.push(baselines=[item])
        first = self.pull()["baselines"][0]
        newer = dict(first, durationMs=120 * MINUTE)
        self.assertEqual(1, self.push(baselines=[newer])["acceptedBaselines"])
        self.assertEqual(1, self.push(baselines=[newer])["conflicts"])
        self.assertEqual(1, self.push(baselines=[first])["conflicts"])
        self.assertEqual(1, self.db.push_sync(dict(deviceId="old", baselines=[first]))["conflicts"])
        self.assertEqual(self.minutes(), 120)

    def test_partial_rejection_and_sql_rollback(self):
        invalid = [None, {}, dict(session("bad"), durationMs="bad"), dict(session("bad"), startTimeMs=10**45)]
        result = self.push(sessions=[session(), *invalid])
        self.assertEqual(1, result["accepted"])
        self.assertEqual(len(invalid), result["rejected"])
        before = self.pull()["revision"]
        with self.assertRaises(ValueError):
            self.push(sessions=[session("new")], aliases="not a list")
        self.assertEqual(before, self.pull()["revision"])
        self.assertEqual(self.minutes(), 60)

    def test_invalid_durations_do_not_turn_into_elapsed_time_or_damage_valid_rows(self):
        invalid = [dict(session(str(i)), durationMs=value)
                   for i, value in enumerate((0, True, 0.5, "", [], "1_000", None))]
        valid = session("elapsed")
        del valid["durationMs"]  # Legacy clients may only have start & end.
        result = self.push(sessions=[*invalid, valid], baselines=[dict(snapshot(), durationMs=121 * MINUTE)])
        self.assertEqual(1, result["accepted"])
        self.assertEqual(len(invalid) + 1, result["rejected"])
        self.assertEqual(60, self.minutes())

    def test_large_valid_epochs_roundtrip_on_windows(self):
        row = session("large", start=35_000_000_000_000)
        self.assertEqual(1, self.push(sessions=[row])["accepted"])
        self.assertIn(self.pull()["sessions"][0]["localDate"].encode(), self.db.export_sessions("csv")[0])

    def test_steam_snapshot_cannot_overwrite_manual_baseline(self):
        item = dict(snapshot(), source="manual", cumulativeMs=0, coveredUntilMs=0)
        self.push(baselines=[item])
        result = self.db.push_sync(dict(device=PC, baselines=[snapshot(total=180)]))
        self.assertEqual(1, result["conflicts"])
        self.assertEqual(120, self.minutes())

    def test_fragment_tombstones_and_duration_correction(self):
        self.push(sessions=[session("a", 10), session("b", 20, START + 12 * MINUTE)])
        before = self.pull()["revision"]
        combined = dict(session("a", 30), endTimeMs=START + 32 * MINUTE, revision=before)
        deleted = {"sessionId": "b", "revision": before, "deleted": True}
        self.assertEqual(self.push(sessions=[combined, deleted])["accepted"], 2)
        self.assertEqual(self.minutes(), 30)
        rows = self.pull(before)["sessions"]
        self.assertEqual([False, True], [row["deleted"] for row in rows])
        self.assertEqual(self.db.push_sync(dict(device=PC, sessions=[session("b", 20)]))["conflicts"], 1)
        self.assertEqual(self.minutes(), 30)
        self.db.push_sync(dict(device=PC, sessions=[session("a", 15)]))
        self.assertEqual(self.minutes(), 15)

    def test_legacy_headset_cache_cannot_reset_daily_remainder_or_delete_records(self):
        device = {"platform": "pico", "deviceId": "pico"}
        detail = dict(session("pico:exact", 45), platform="pico")
        balance = dict(session("daily-agg:pico:game:2026-10-15", 15), platform="pico")
        self.db.push_sync(dict(device=device, syncVersion=2, sessions=[detail, balance]))
        revision = self.pull()["revision"]
        cache = dict(balance, durationMs=60 * MINUTE)
        result = self.db.push_sync(dict(device=device, sessions=[cache, dict(detail, deleted=True)]))
        self.assertEqual(0, result["accepted"])
        self.assertEqual(60, self.minutes())
        self.assertEqual([], self.pull(revision)["sessions"])

    def test_streaming_transport_only_fills_gaps_when_game_arrives_later(self):
        game = session("steamvr:steam:438100:1", 40)
        link = dict(session("srum:com.pico.connect:1", 60), packageName="com.pico.connect")
        steam = dict(session("srum:steam:250820:1", 60), packageName="steam:250820")
        for order in ([game, link, steam], [steam, link, game]):
            uid = order[0]["sessionId"]
            for item in order:
                self.db.push_sync(dict(device=PC, sessions=[item]), user_id=uid)
            self.assertEqual(60 * MINUTE, self.db.get_overview(user_id=uid)["summary"]["totalMs"])
            prior = self.db.pull_sync(user_id=uid, since_revision=0)["revision"]
            self.db.push_sync(dict(device=PC, sessions=[session(game["sessionId"], 70)]), user_id=uid)
            delta = self.db.pull_sync(user_id=uid, since_revision=prior)["sessions"]
            self.assertEqual(1, sum(1 for row in delta if row["deleted"]))
            self.assertEqual(70 * MINUTE, self.db.get_overview(user_id=uid)["summary"]["totalMs"])
            self.db.push_sync(dict(device=PC, sessions=[session(game["sessionId"], 20)]), user_id=uid)
            self.assertEqual(60 * MINUTE, self.db.get_overview(user_id=uid)["summary"]["totalMs"])

    def test_consumed_headset_balance_is_distinct_from_a_user_deletion(self):
        row = dict(snapshot(), source="headset_usage_stats", platform="pico")
        self.push(baselines=[dict(row, baselineId=key) for key in ("retire", "dismiss")])
        before = self.pull()
        self.push(baselines=[
            dict(item, deleted=True, durationMs=0 if item["baselineId"] == "retire" else item["durationMs"])
            for item in before["baselines"]
        ])
        rows = self.pull(before["revision"])["baselines"]
        self.assertTrue(all(item["deleted"] for item in rows))
        self.assertEqual({"retire": 0, "dismiss": row["durationMs"]},
                         {item["baselineId"]: item["durationMs"] for item in rows})

    def test_deleted_aliases_do_not_return_via_old_push_or_backup(self):
        self.db.upsert_aliases(LEGACY_USER_ID, [ALIAS])
        before = self.pull()["revision"]
        self.assertEqual(1, self.db.delete_alias(LEGACY_USER_ID, GAME))
        self.assertEqual(0, self.db.delete_alias(LEGACY_USER_ID, GAME))
        tombstone = self.pull(before)["aliases"][0]
        self.assertTrue(tombstone["deleted"])
        self.assertEqual(self.db.push_sync(dict(device=PC, aliases=[ALIAS]))["conflicts"], 1)
        self.assertEqual([], self.db.list_aliases(LEGACY_USER_ID))
        self.assertEqual([], self.db.pull_sync()["aliases"])
        self.assertEqual([], json.loads(self.db.export_sessions()[0])["aliases"])
        self.assertEqual(self.push(aliases=[dict(ALIAS, revision=tombstone["revision"])])["acceptedAliases"], 1)
        self.assertEqual(len(self.db.list_aliases(LEGACY_USER_ID)), 1)

    def test_log_rotation_late_details_and_recalculation_on_correction(self):
        self.db.push_sync(dict(device=PC, sessions=[session()], baselines=[snapshot()]))
        self.assertEqual(self.minutes(), 120)
        # Earlier detail has disappeared from the recovery tool's current log window.
        self.db.push_sync(dict(device=PC, baselines=[snapshot()]))
        self.assertEqual(self.minutes(), 120)
        before = self.pull()["revision"]
        self.db.push_sync(dict(device=PC, sessions=[session("two", 60, START + 60 * MINUTE)]))
        self.assertEqual(self.minutes(), 120)
        self.assertEqual(self.db.list_baselines(), [])
        zero = self.pull(before)["baselines"][0]
        self.assertTrue(zero["deleted"])
        self.assertEqual(zero["cumulativeMs"], 120 * MINUTE)
        self.db.push_sync(dict(device=PC, sessions=[session("one", 15)]))
        self.assertEqual(self.minutes(), 120)
        self.assertEqual(self.db.list_baselines()[0]["durationMs"], 45 * MINUTE)

    def test_late_pcvr_sources_deduplicate_in_either_direction(self):
        steam = session("steamvr:steam:438100:1", 60)
        vrchat = session("pc-vrchat:steam:438100:2", 45)
        srum = session("srum:steam:438100:3", 15)
        for order in ([steam, vrchat, srum], [srum, vrchat, steam]):
            uid = order[0]["sessionId"]
            for row in order:
                self.db.push_sync(dict(device=PC, sessions=[row]), user_id=uid)
            data = self.db.pull_sync(user_id=uid, since_revision=0)
            self.assertEqual([steam["sessionId"]], [s["sessionId"] for s in data["sessions"] if not s["deleted"]])
            self.assertEqual(self.db.get_overview(user_id=uid)["summary"]["totalMs"], 60 * MINUTE)
            # Shortening Steam's coverage should restore only the uncovered 25m from VRChat.
            shorter = session(steam["sessionId"], 20)
            self.db.push_sync(dict(device=PC, sessions=[shorter]), user_id=uid)
            updates = self.db.pull_sync(user_id=uid, since_revision=data["revision"])["sessions"]
            self.assertEqual(2, len(updates))
            self.assertEqual(self.db.get_overview(user_id=uid)["summary"]["totalMs"], 45 * MINUTE)

    def test_explicit_pcvr_tombstone_is_not_revived_by_overlap_changes(self):
        fallback = session("pc-vrchat:steam:438100:1", 60)
        self.push(sessions=[fallback])
        self.push(sessions=[dict(fallback, deleted=True, revision=self.pull()["revision"])])
        exact = session("steamvr:steam:438100:1", 30)
        self.push(sessions=[exact])
        self.assertEqual(self.minutes(), 30)
        self.push(sessions=[dict(exact, deleted=True, revision=self.pull()["revision"])])
        self.assertEqual(self.minutes(), 0)

    def test_fallback_after_cutoff_does_not_consume_earlier_snapshot(self):
        self.push(
            sessions=[session("pc-vrchat:steam:438100:1", 120), session("steamvr:steam:438100:1", 60)],
            baselines=[snapshot(120, START + 60 * MINUTE)],
        )
        # Only the first hour is in the snapshot. The second is additional play.
        self.assertEqual(self.minutes(), 180)
        self.assertEqual(self.db.list_baselines()[0]["durationMs"], 60 * MINUTE)

    def test_cutoff_clips_details_and_stale_snapshots_are_ignored(self):
        snap = dict(snapshot(), coveredFromMs=START + 10 * MINUTE)
        self.db.push_sync(dict(device=PC, sessions=[session("long", 150)], baselines=[snap]))
        self.assertEqual(self.minutes(), 160)
        older = snapshot(total=200, cutoff=START + 60 * MINUTE)
        self.assertEqual(self.db.push_sync(dict(device=PC, baselines=[older]))["conflicts"], 1)
        self.assertEqual(self.minutes(), 160)
        # Another account must never consume this account's credit.
        self.db.push_sync(dict(device=PC, baselines=[snapshot()]), user_id="another")
        self.assertEqual(self.db.list_baselines(user_id="another")[0]["durationMs"], 120 * MINUTE)

    def test_explicit_deletion_is_different_from_zero_remainder(self):
        self.push(baselines=[snapshot()])
        original = self.pull()["baselines"][0]
        self.push(baselines=[dict(original, deleted=True)])
        self.db.push_sync(dict(device=PC, sessions=[session()], baselines=[snapshot(total=180)]))
        self.assertEqual(self.minutes(), 60)
        self.assertEqual([], json.loads(self.db.export_sessions()[0])["baselines"])
        tombstone = self.pull()["baselines"][0]
        self.assertEqual(tombstone["cumulativeMs"], 0)
        self.assertTrue(tombstone["deleted"])

    def test_zero_snapshot_roundtrips_in_backup_and_non_steam_totals_pass_through(self):
        self.push(sessions=[session(minutes=120)], baselines=[dict(snapshot(), durationMs=0)])
        self.assertEqual(self.minutes(), 120)
        backup = json.loads(self.db.export_sessions()[0])
        self.assertEqual(len(backup["baselines"]), 1)
        self.assertFalse(backup["baselines"][0]["deleted"])
        restored = VRTimeStore(self.path.with_name("restored.db"))
        restored.push_sync(dict(backup, device=PC))
        self.assertEqual(restored.get_overview()["summary"]["totalMs"], 120 * MINUTE)
        restored.push_sync(dict(device=PC, sessions=[session(minutes=60)]))
        self.assertEqual(restored.list_baselines()[0]["durationMs"], 60 * MINUTE)
        headset = dict(snapshot(), baselineId="pico", durationMs=20 * MINUTE,
                       platform="pico", category="standalone", source="headset_usage_stats")
        self.push(baselines=[headset])
        self.assertEqual(self.minutes(), 140)
        self.assertEqual(self.db.list_baselines()[0]["cumulativeMs"], 120 * MINUTE)

    def test_two_writers_on_same_base_revision_only_one_wins(self):
        self.push(sessions=[session()])
        prior = self.pull()["revision"]
        other = VRTimeStore(self.path)

        def update(store, duration):
            item = dict(session(minutes=duration), revision=prior)
            return store.push_sync(dict(device=PC, syncVersion=2, sessions=[item]))

        with ThreadPoolExecutor(max_workers=2) as pool:
            results = list(pool.map(update, [self.db, other], [30, 90]))
        self.assertEqual(1, sum(r["accepted"] for r in results))
        self.assertEqual(1, sum(r["conflicts"] for r in results))
        self.assertIn(self.minutes(), (30, 90))

    def test_old_pcvr_estimates_are_reconciled_on_upgrade_without_another_scan(self):
        path = self.path.with_name("v136.db")
        with sqlite3.connect(path) as conn:
            conn.execute("""CREATE TABLE play_sessions (
                user_id TEXT, session_id TEXT, device_id TEXT, device_name TEXT, platform TEXT,
                package_name TEXT, app_name TEXT, category TEXT, start_time_ms INTEGER,
                end_time_ms INTEGER, duration_ms INTEGER, local_date TEXT, streaming_client TEXT,
                updated_at_ms INTEGER, deleted INTEGER, PRIMARY KEY(user_id, session_id)
            )""")
            for sid, pkg in [("steamvr:1", GAME), ("pc-vrchat:1", GAME), ("srum:1", "com.pico.connect")]:
                conn.execute("""INSERT INTO play_sessions VALUES (
                    'alice', ?, 'pc', 'PC', 'pcvr', ?, 'Game', 'streaming', ?, ?, ?, '2026-10-15', '', 5000, 0
                )""", (sid, pkg, START, START + 60 * MINUTE, 60 * MINUTE))
        conn.close()
        upgraded = VRTimeStore(path)
        self.assertEqual(60 * MINUTE, upgraded.get_overview(user_id="alice")["summary"]["totalMs"])
        updates = upgraded.pull_sync(user_id="alice", since_revision=1)
        self.assertEqual(2, sum(row["deleted"] for row in updates["sessions"]))
        reopened = VRTimeStore(path)
        self.assertEqual([], reopened.pull_sync(user_id="alice", since_revision=updates["revision"])["sessions"])
        reopened.push_sync(dict(device=PC, sessions=[session("steamvr:1", 15)]), user_id="alice")
        self.assertEqual(60 * MINUTE, reopened.get_overview(user_id="alice")["summary"]["totalMs"])

    def test_existing_alias_and_data_survive_upgrade_and_reopen(self):
        old_path = self.path.with_name("old.db")
        with sqlite3.connect(old_path) as conn:
            conn.executescript("""
                CREATE TABLE game_aliases (
                    user_id TEXT NOT NULL, package_name TEXT NOT NULL, canonical_id TEXT NOT NULL,
                    display_name TEXT NOT NULL, updated_at_ms INTEGER NOT NULL, PRIMARY KEY(user_id, package_name)
                );
                INSERT INTO game_aliases VALUES ('alice', 'game', 'game:1', 'Game', 5000);
            """)
        conn.close()
        old = VRTimeStore(old_path)
        before = old.pull_sync(user_id="alice", since_revision=0)
        self.assertEqual(1, before["aliases"][0]["revision"])
        old.delete_alias("alice", "game")
        reopened = VRTimeStore(old_path)
        after = reopened.pull_sync(user_id="alice", since_revision=before["revision"])
        self.assertTrue(after["aliases"][0]["deleted"])
        self.assertGreater(after["revision"], before["revision"])

    def test_wire_format_without_network(self):
        def request(path, payload=None):
            data = json.dumps(payload).encode() if payload else b""
            method = "POST" if data else "GET"
            raw = (f"{method} {path} HTTP/1.0\r\nHost: localhost\r\nAuthorization: Bearer local-test\r\n"
                   f"Content-Length: {len(data)}\r\n\r\n").encode() + data
            response = bytearray()
            stream = SimpleNamespace(makefile=lambda *_: io.BytesIO(raw), sendall=response.extend)
            server = SimpleNamespace(store=self.db, sync_token="local-test", pcvr_watcher=None)
            VRTimeRequestHandler(stream, ("127.0.0.1", 1), server)
            status, body = response.split(b"\r\n\r\n", 1)
            self.assertIn(b"200 OK", status)
            return json.loads(body)

        self.assertEqual(2, request("/api/v1/health")["syncVersion"])
        ack = request("/api/v1/sync/push", dict(device=PC, syncVersion=2, sessions=[session()]))
        self.assertEqual((2, 1, 0, 0), (ack["syncVersion"], ack["accepted"], ack["conflicts"], ack["rejected"]))
        data = request("/api/v1/sync/pull?sinceRevision=0&exclude_device=steam")
        self.assertEqual(2, data["syncVersion"])
        self.assertEqual(data["revision"], data["sessions"][0]["revision"])


if __name__ == "__main__":
    unittest.main()
