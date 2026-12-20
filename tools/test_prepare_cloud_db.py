import sqlite3
import tempfile
import unittest
from contextlib import closing
from pathlib import Path

from prepare_cloud_db import LOCAL, prepare
from server.vrtime_server import VRTimeStore


class CloudDatabaseTest(unittest.TestCase):
    def test_accounts_and_wal_history_survive_but_grants_do_not(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / "source.db", Path(tmp) / "copy.db"
            store = VRTimeStore(src)
            auth = store.register_user("player", "test-password")
            uid = auth["user"]["userId"]
            share = store.set_share(uid, {"displayName": "Guest"})["token"]
            store.hide_package(uid, "game")
            store.set_setting("pcvr_bound_user_id", uid)
            with closing(sqlite3.connect(src)) as live:
                live.execute("SELECT count(*) FROM users").fetchone()
                store.push_sync({"deviceId": "headset", "baselines": [
                    {"baselineId": "sample", "packageName": "game", "durationMs": 60000}
                ]}, user_id=uid)
                self.assertEqual(1, prepare(src, out)["legacy_baselines"])
            self.assertNotIn(share.encode(), out.read_bytes())
            with closing(sqlite3.connect(out)) as db:
                for table in LOCAL:
                    self.assertEqual(0, db.execute(f"SELECT count(*) FROM {table}").fetchone()[0])
            cloud = VRTimeStore(out)
            self.assertIsNone(cloud.authenticate_token(auth["token"]))
            self.assertEqual(uid, cloud.login_user("player", "test-password")["user"]["userId"])
            before = store.pull_sync(user_id=uid, since_revision=0)
            after = cloud.pull_sync(user_id=uid, since_revision=0)
            for data in before, after:
                del data["serverTimeMs"]
            self.assertEqual(before, after)
            self.assertFalse(cloud.get_share(uid)["enabled"])
            self.assertTrue(cloud.share_visibility(uid)["games"][0]["hidden"])
            fresh = cloud.set_share(uid, {"displayName": "New"})["token"]
            self.assertEqual(0, cloud.get_public_profile(fresh)["summary"]["totalMs"])
            self.assertEqual(uid, store.authenticate_token(auth["token"])["userId"])
            self.assertEqual(share, store.get_share(uid)["token"])
            with self.assertRaises(FileExistsError):
                prepare(src, src)
            with self.assertRaises(FileExistsError):
                prepare(src, out)

    def test_database_from_before_visibility_support_can_still_migrate(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / "source.db", Path(tmp) / "copy.db"
            VRTimeStore(src)
            with closing(sqlite3.connect(src)) as db:
                db.execute("DROP TABLE hidden_game_packages")
            self.assertNotIn("hidden_game_packages", prepare(src, out))
            with VRTimeStore(out)._connect() as db:
                self.assertEqual(0, db.execute("SELECT count(*) FROM hidden_game_packages").fetchone()[0])

    def test_unrecognized_tables_do_not_leave_a_partial_copy(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / "source.db", Path(tmp) / "copy.db"
            VRTimeStore(src)
            with closing(sqlite3.connect(src)) as db:
                db.execute("CREATE TABLE unknown_grants (value TEXT)")
            with self.assertRaises(ValueError):
                prepare(src, out)
            self.assertFalse(out.exists())
