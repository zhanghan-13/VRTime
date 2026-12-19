import datetime as dt
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from steam_cloud_sync import sync_once, watch
from vrtime_recover import to_ms


def game(start, end, app=1540210):
    return (f"[{start}] AppID {app} start in VR mode with 'Pico' 'PICO 4S' 1\n"
            f"[{end}] Remove {app} from running list\n")


class SteamCloudSyncTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.folder = self.root / "state"
        self.folder.mkdir()
        logs = self.root / "logs"
        logs.mkdir()
        self.games = logs / "gameprocess_log.txt"
        self.monitor = logs / "vrmonitor.txt"
        self.config = dict(server="https://example.invalid", userId="one", token="private-token",
                           sinceMs=to_ms(dt.datetime(2026, 12, 19, 22)))
        mock = patch("steam_cloud_sync.push_bundle")
        self.push = mock.start()
        self.addCleanup(mock.stop)

    def scan(self, **overrides):
        return sync_once({**self.config, **overrides}, self.folder, [self.root])

    def test_vrchat_desktop_with_steamvr_running_then_headset(self):
        desktop = (
            '[2026-12-19 22:10:00] AppID 438100 adding PID 42 as a tracked process "VRChat.exe" --no-vr\n'
            + game("2026-12-19 22:10:04", "2026-12-19 22:16:00", 438100)
        )
        self.games.write_text(desktop)
        self.assertEqual(self.scan(), 0)
        self.push.assert_not_called()
        self.games.write_text(desktop + game("2026-12-19 22:17:00", "2026-12-19 22:20:00", 438100))
        self.push.return_value = {"accepted": 1}
        self.assertEqual(self.scan(), 1)
        rows = self.push.call_args.args[2]["sessions"]
        self.assertEqual([(r["packageName"], r["durationMs"]) for r in rows], [("steam:438100", 180_000)])

    def test_cross_midnight_excludes_old_games_relaunch_gap_and_standby(self):
        self.games.write_text(
            game("2026-12-19 21:35:00", "2026-12-19 22:15:00")
            + game("2026-12-19 22:16:00", "2026-12-19 22:30:00")
            + game("2026-12-19 22:31:00", "2026-12-20 01:05:00")
            + "[2026-12-20 01:20:00] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S' 1\n")
        self.monitor.write_text(
            "Sat Dec 19 2026 22:15:55.000 [Info] - to 'SteamVRSystemState_Standby'\n"
            "Sat Dec 19 2026 22:18:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n"
            "Sun Dec 20 2026 01:00:00.000 [Info] - to 'SteamVRSystemState_Standby'\n")
        self.push.return_value = {"accepted": 2}
        self.assertEqual(self.scan(), 2)
        bundle = self.push.call_args.args[2]
        self.assertEqual(list(bundle), ["sessions"])
        self.assertEqual([(r["localDate"], r["durationMs"]) for r in bundle["sessions"]],
                         [("2026-12-19", 101 * 60_000), ("2026-12-20", 60 * 60_000)])
        # Vanishing standby history changes both the ID and duration on a fresh scan.
        self.monitor.unlink()
        self.assertEqual(self.scan(), 0)
        self.push.assert_called_once()

    def test_retry_preserves_cross_day_rows_and_isolates_accounts(self):
        self.games.write_text(game("2026-12-19 23:30:00", "2026-12-20 00:10:00"))
        self.push.side_effect = [OSError("offline"), {"accepted": 1}, {"accepted": 2}]
        with self.assertRaises(OSError):
            self.scan()
        self.games.unlink()
        self.assertEqual(self.scan(userId="other"), 0)
        self.assertEqual(self.scan(server="https://another.invalid"), 0)
        with self.assertRaises(ValueError):
            self.scan()
        self.assertEqual(self.scan(token="renewed"), 2)
        self.assertEqual(self.push.call_args_list[0].args[2], self.push.call_args.args[2])
        self.assertEqual(self.scan(), 0)
        for path in self.folder.iterdir():
            self.assertNotIn("private-token", path.read_text())

    def test_watcher_retries_without_a_file_change_and_stops_with_launcher(self):
        self.games.write_text(game("2026-12-19 23:10:00", "2026-12-19 23:30:00"))
        self.push.side_effect = [OSError("offline"), {"accepted": 1}]
        states = []

        def stopped(milliseconds):
            if not milliseconds:
                return False
            self.assertEqual(milliseconds, 30_000)
            states.append(json.loads((self.folder / "status.json").read_bytes())["state"])
            return len(states) >= 3

        with patch("steam_cloud_sync.discover_steam_roots", return_value=[self.root]):
            watch(self.config, self.folder, stopped)
        self.assertEqual(states, ["retrying", "watching", "watching"])
        self.assertEqual(self.push.call_count, 2)

    def test_relaunch_and_overlapping_games_have_independent_exit_times(self):
        launch = game("2026-12-19 22:30:00", "2026-12-19 22:47:00")
        self.games.write_text(launch)
        self.push.return_value = {"accepted": 1}
        self.assertEqual(self.scan(), 1)
        first = self.push.call_args.args[2]["sessions"][0]
        self.games.write_text(launch + game("2026-12-19 22:49:00", "2026-12-19 23:00:00"))
        self.assertEqual(self.scan(), 1)
        updated = self.push.call_args.args[2]["sessions"][0]
        self.assertEqual(first["sessionId"], updated["sessionId"])
        self.assertEqual(updated["durationMs"], 28 * 60_000)
        self.games.write_text(game("2026-12-19 22:40:00", "2026-12-19 22:58:00", 2081470))
        self.push.return_value = {"conflicts": 1}
        self.assertEqual(self.scan(), 0)
        self.assertEqual(self.scan(), 0)
        self.assertEqual(self.push.call_count, 3)
