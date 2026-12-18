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
            self.assertEqual(uid, store.authenticate_token(auth["token"])["userId"])
            self.assertEqual(share, store.get_share(uid)["token"])
            with self.assertRaises(FileExistsError):
                prepare(src, src)
            with self.assertRaises(FileExistsError):
                prepare(src, out)

    def test_unrecognized_tables_do_not_leave_a_partial_copy(self):
        with tempfile.TemporaryDirectory() as tmp:
            src, out = Path(tmp) / "source.db", Path(tmp) / "copy.db"
            VRTimeStore(src)
            with closing(sqlite3.connect(src)) as db:
                db.execute("CREATE TABLE unknown_grants (value TEXT)")
            with self.assertRaises(ValueError):
                prepare(src, out)
            self.assertFalse(out.exists())
