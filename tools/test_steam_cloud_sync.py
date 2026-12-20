import datetime as dt
import io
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
        self.compositor = logs / "vrcompositor.txt"
        self.config = dict(server="https://example.invalid", userId="one", token="private-token",
                           sinceMs=to_ms(dt.datetime(2026, 12, 19, 22)))
        mock = patch("steam_cloud_sync.push_bundle")
        self.push = mock.start()
        self.addCleanup(mock.stop)

    def scan(self, **overrides):
        return sync_once({**self.config, **overrides}, self.folder, [self.root])

    def private_game(self):
        self.compositor.write_text(
            'Sat Dec 19 2026 22:01:00.000 [Info] - External connection from C:\\Apps\\Sample.exe 23\n'
            'Sat Dec 19 2026 22:02:00.000 [Info] - Process Sample (23) disconnected (Thread)\n'
        )
        return dict(executable="Sample.exe", appName="Sample", sinceMs=self.config["sinceMs"])

    def test_openvr_is_opt_in_and_writes_only_after_privacy_confirmation(self):
        game_config = self.private_game()
        with patch("steam_cloud_sync.urllib.request.build_opener") as build:
            send = build.return_value.open
            self.assertEqual(self.scan(), 0)
            self.assertEqual(self.scan(privateOpenVR={**game_config, "sinceMs": game_config["sinceMs"] + 120000}), 0)
            send.assert_not_called()
            send.side_effect = [
                io.BytesIO(b'{"hidden":false}'),
                io.BytesIO(b'{"hidden":true}'), io.BytesIO(b'{"accepted":1}'),
                io.BytesIO(b'{"hidden":true}'), io.BytesIO(b'{"hidden":true,"accepted":1}'),
            ]
            with self.assertRaises(ValueError):
                self.scan(privateOpenVR=game_config)
            self.assertEqual(send.call_count, 1)
            self.compositor.unlink()
            self.assertEqual(self.scan(), 0)
            self.assertEqual(self.scan(privateOpenVR=game_config, userId="other"), 0)
            with self.assertRaises(ValueError):
                self.scan(privateOpenVR=game_config)
            self.assertEqual(self.scan(privateOpenVR=game_config, token="renewed"), 1)
            self.assertEqual(self.scan(privateOpenVR=game_config), 0)
            calls = [call.args[0] for call in send.call_args_list]
            self.assertEqual([r.full_url.split("/")[-1] for r in calls],
                             ["visibility", "visibility", "private-import", "visibility", "private-import"])
            self.assertEqual(json.loads(calls[0].data), {"packageName": "openvr:sample.exe", "hidden": True})
            self.assertEqual(calls[2].data, calls[4].data)
            self.assertEqual(calls[4].get_header("Authorization"), "Bearer renewed")
            self.assertEqual(json.loads(calls[4].data)["sessions"][0]["durationMs"], 60000)
        self.push.assert_not_called()

    def test_private_queue_retries_even_if_steam_import_fails(self):
        selected = self.private_game()
        self.games.write_text(game("2026-12-19 22:03:00", "2026-12-19 22:05:00"))
        self.push.side_effect = [OSError("offline"), {"accepted": 1}]
        with patch("steam_cloud_sync.push_private", side_effect=[OSError("offline"), {"accepted": 1}]) as private:
            with self.assertRaises(OSError):
                self.scan(privateOpenVR=selected)
            self.compositor.unlink()
            self.games.unlink()
            self.assertEqual(self.scan(privateOpenVR=selected), 2)
            self.assertEqual(self.scan(privateOpenVR=selected), 0)
            for call in private.call_args_list:
                self.assertEqual(call.args[2]["sessions"][0]["packageName"], "openvr:sample.exe")
            for call in self.push.call_args_list:
                self.assertEqual([r["packageName"] for r in call.args[2]["sessions"]], ["steam:1540210"])

    def test_watch_detects_only_compositor_log_changing(self):
        selected = self.private_game()
        start, end = self.compositor.read_text().splitlines(keepends=True)
        self.compositor.write_text(start)
        states = []
        def stop(interval):
            if interval:
                states.append(json.loads((self.folder / "status.json").read_bytes()))
                if len(states) == 1:
                    self.compositor.write_text(start + end)
            return len(states) >= 3

        with patch("steam_cloud_sync.discover_steam_roots", return_value=[self.root]), \
                patch("steam_cloud_sync.push_private", return_value={"accepted": 1}) as upload:
            watch({**self.config, "privateOpenVR": selected}, self.folder, stop)
        self.assertEqual([s["accepted"] for s in states], [0, 1, 0])
        self.assertTrue(all(s["privateOpenVR"] and "Sample" not in str(s) for s in states))
        upload.assert_called_once()
        self.push.assert_not_called()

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

    def test_classify_standby_before_clipping_to_launch_and_midnight(self):
        self.games.write_text(
            game("2026-12-19 21:35:00", "2026-12-19 22:15:00")
            + game("2026-12-19 22:16:00", "2026-12-19 22:30:00")
            + game("2026-12-19 22:31:00", "2026-12-20 01:05:00")
            + "[2026-12-20 01:20:00] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S' 1\n")
        self.monitor.write_text(
            # Only 2m of this 17m break overlap the first eligible launch.
            "Sat Dec 19 2026 22:01:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
            "Sat Dec 19 2026 22:18:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n"
            # 15m01s across midnight: deduct the entire break on both dates.
            "Sat Dec 19 2026 23:55:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
            "Sun Dec 20 2026 00:10:01.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n"
            "Sun Dec 20 2026 01:00:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
            "Sun Dec 20 2026 01:05:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
        self.push.return_value = {"accepted": 2}
        self.assertEqual(self.scan(), 2)
        bundle = self.push.call_args.args[2]
        self.assertEqual(list(bundle), ["sessions"])
        # Day one: 104m minus the 1m restart gap, 2m and 5m. Day two: 65m minus 10m01s.
        self.assertEqual([(r["localDate"], r["durationMs"]) for r in bundle["sessions"]],
                         [("2026-12-19", 96 * 60_000), ("2026-12-20", 55 * 60_000 - 1_000)])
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

    def test_watcher_revisits_game_ended_in_standby_even_without_new_logs(self):
        self.games.write_text(game("2026-12-19 22:00:00", "2026-12-19 22:25:00"))
        self.monitor.write_text("Sat Dec 19 2026 22:20:00.000 [Info] - to 'SteamVRSystemState_Standby'\n")
        self.push.return_value = {"accepted": 1}
        boundary = to_ms(dt.datetime(2026, 12, 19, 22, 35)) // 1000
        uploads = []

        def stopped(milliseconds):
            if not milliseconds:
                return False
            uploads.append(self.push.call_count)
            clock.return_value += 30
            return len(uploads) == 3

        with patch("steam_cloud_sync.discover_steam_roots", return_value=[self.root]), \
                patch("time.time", return_value=boundary) as clock:
            watch(self.config, self.folder, stopped)
        self.assertEqual(uploads, [0, 1, 1])
        self.assertEqual(self.push.call_args.args[2]["sessions"][0]["durationMs"], 20 * 60_000)

    def test_wake_at_exactly_fifteen_minutes_keeps_the_part_before_exit(self):
        self.games.write_text(game("2026-12-19 22:00:00", "2026-12-19 22:25:00"))
        entry = "Sat Dec 19 2026 22:20:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
        self.monitor.write_text(entry)
        self.push.return_value = {"accepted": 1}
        with patch("time.time", return_value=to_ms(dt.datetime(2026, 12, 19, 22, 35)) // 1000):
            self.assertEqual(self.scan(), 0)
            self.monitor.write_text(entry + "Sat Dec 19 2026 22:35:00.000 [Info] - "
                                    "from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
            self.assertEqual(self.scan(), 1)
        self.push.assert_called_once()
        self.assertEqual(self.push.call_args.args[2]["sessions"][0]["durationMs"], 25 * 60_000)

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
