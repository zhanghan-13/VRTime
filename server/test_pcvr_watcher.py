import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from vrtime_server import PCVRAutoWatcher, VRTimeStore


class PCVRWatcherTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.store = VRTimeStore(Path(directory.name) / "watcher.db")
        self.uid = self.store.register_user("owner", "secret123")["user"]["userId"]
        self.watcher = PCVRAutoWatcher(self.store)
        self.recover = Mock()
        self.recover.discover_steam_roots.return_value = []
        self.recover.pcvr_source_signature.return_value = ()
        self.watcher._load_recover_module = Mock(return_value=self.recover)
        self.session = {
            "sessionId": "steamvr:100",
            "packageName": "steam:100",
            "startTimeMs": 1_760_000_000_000,
            "durationMs": 60_000,
            "category": "streaming",
        }
        self.baseline = {
            "baselineId": "steam:200",
            "packageName": "steam:200",
            "source": "steam_import",
            "durationMs": 120_000,
            "cumulativeMs": 120_000,
            "coveredFromMs": 0,
            "coveredUntilMs": 1_760_000_000_000,
            "category": "streaming",
        }
        self.recover.recover_all_local_pcvr.return_value = ([self.session], [self.baseline], {})

    def test_legacy_auto_binding_and_single_account_do_not_grant_access(self):
        self.store.set_setting("pcvr_auto_enabled", "1")
        self.store.set_setting("pcvr_auto_user_id", self.uid)
        self.assertIsNone(self.store.resolve_auto_pcvr_user())
        self.assertEqual("no_bound_user", self.watcher.run_tick(force=True)["skipped"])
        self.watcher._load_recover_module.assert_not_called()
        self.watcher.set_enabled(True, self.uid)
        self.assertTrue(PCVRAutoWatcher(self.store).status(self.uid)["boundToMe"])
        disabled = PCVRAutoWatcher(self.store, enabled=False)
        disabled._load_recover_module = Mock()
        self.assertFalse(disabled.status(self.uid)["available"])
        self.assertEqual("disabled", disabled.run_tick()["skipped"])
        disabled._load_recover_module.assert_not_called()
        with self.assertRaises(PermissionError):
            disabled.set_enabled(True, self.uid)

    def test_database_failure_retries_both_rows_without_source_change(self):
        self.watcher.set_enabled(True, self.uid)
        with patch.object(self.store, "push_sync", side_effect=OSError("busy")):
            self.assertEqual("busy", self.watcher.run_tick()["error"])
        self.assertEqual("busy", self.watcher.status(self.uid)["lastError"])
        result = self.watcher.run_tick()
        self.assertEqual((1, 1), (result["acceptedSessions"], result["acceptedBaselines"]))
        self.assertEqual(180_000, self.store.get_overview(user_id=self.uid)["summary"]["totalMs"])
        self.assertEqual("", self.watcher.status(self.uid)["lastError"])
        self.assertEqual("unchanged", self.watcher.run_tick()["skipped"])

    def test_rejected_rows_retry_but_explicit_deletion_is_respected(self):
        self.watcher.set_enabled(True, self.uid)
        self.session["durationMs"] = 0
        self.assertIn("error", self.watcher.run_tick())
        self.session["durationMs"] = 60_000
        self.assertEqual(1, self.watcher.run_tick()["acceptedSessions"])
        self.store.push_sync({
            "deviceId": "test",
            "sessions": [{"sessionId": self.session["sessionId"], "deleted": True}],
        }, user_id=self.uid)
        self.session["durationMs"] += 10_000
        self.assertEqual(1, self.watcher.run_tick(force=True)["conflicts"])
        self.assertEqual("unchanged", self.watcher.run_tick()["skipped"])
        self.assertEqual(120_000, self.store.get_overview(user_id=self.uid)["summary"]["totalMs"])

    def test_pending_live_and_final_seconds_are_saved_between_file_changes(self):
        self.watcher.set_enabled(True, self.uid)
        self.recover.recover_all_local_pcvr.side_effect = [
            ([], [], {"hasPendingLive": True}),
            ([self.session], [], {"liveGames": ["demo"]}),
            ([dict(self.session, durationMs=61_000)], [], {}),
        ]
        self.assertEqual(0, self.watcher.run_tick()["acceptedSessions"])
        self.assertEqual(1, self.watcher.run_tick()["acceptedSessions"])
        self.assertEqual(1, self.watcher.run_tick()["acceptedSessions"])
        self.assertEqual(61_000, self.store.get_overview(user_id=self.uid)["summary"]["totalMs"])
        self.assertEqual("unchanged", self.watcher.run_tick()["skipped"])

    def test_snapshot_coverage_changes_even_if_remainder_is_unchanged(self):
        self.watcher.set_enabled(True, self.uid)
        self.assertEqual(1, self.watcher.run_tick()["acceptedBaselines"])
        self.recover.pcvr_source_signature.return_value = (("localconfig.vdf", 1, 1),)
        self.baseline["coveredUntilMs"] += 1000
        self.assertEqual(1, self.watcher.run_tick()["acceptedBaselines"])
        self.recover.pcvr_source_signature.return_value = (("localconfig.vdf", 2, 1),)
        self.baseline["updatedAtMs"] = 123
        self.assertEqual(0, self.watcher.run_tick()["acceptedBaselines"])
        [row] = self.store.list_baselines(user_id=self.uid)
        self.assertEqual(self.baseline["coveredUntilMs"], row["coveredUntilMs"])


if __name__ == "__main__":
    unittest.main()
