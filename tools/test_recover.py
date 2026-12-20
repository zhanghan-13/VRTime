import datetime as dt
import io
import json
import os
import sys
import tempfile
import unittest
import urllib.error
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest.mock import patch

from vrtime_recover import (
    main,
    parse_vdf_apps_playtime,
    parse_vrmonitor_standby_intervals,
    pcvr_source_signature,
    push_bundle,
    recover_all_local_pcvr,
    recover_apple_health_xml,
    recover_meta_archive,
    recover_openvr_game,
    recover_srum_csv,
    recover_steam_gameprocess_logs,
    recover_steam_local,
    recover_vrchat_logs,
    to_ms,
)


class VRTimeRecoveryTests(unittest.TestCase):
    def test_cli_excludes_mixed_vrchat_totals_from_local_and_web_api(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            vdf = root / "localconfig.vdf"
            vdf.write_text('"Steam" { "apps" { "438100" { "Playtime" "120" } "546560" { "Playtime" "60" } } }')
            (root / "output_log_1.txt").write_text(
                "2020.01.01 20:00:00 Debug - VR Enabled\n2020.01.01 21:00:00 Exit\n", encoding="utf-8"
            )
            output = root / "out.json"
            args = ["recover", "--steam-local", str(vdf), "--vrchat-logs", tmp, "-o", str(output)]
            games = [
                {"appid": 438100, "playtime_forever": 120},
                {"appid": 546560, "playtime_forever": 60},
                {"appid": 250820, "playtime_forever": 800},
            ]
            for extra in ([], ["--steam-id", "1", "--steam-api-key", "fake"]):
                response = io.BytesIO(json.dumps({"response": {"games": games}}).encode())
                with patch.object(sys, "argv", args + extra), redirect_stdout(io.StringIO()), \
                        patch("urllib.request.urlopen", return_value=response):
                    main()
                bundle = json.loads(output.read_text(encoding="utf-8"))
                self.assertEqual((bundle["sessionCount"], bundle["baselineCount"]), (1, 1))
                self.assertEqual(bundle["sessions"][0]["packageName"], "steam:438100")
                self.assertEqual(bundle["baselines"][0]["packageName"], "steam:546560")
                self.assertEqual(bundle["baselines"][0]["durationMs"], 60 * 60_000)
                self.assertEqual(bundle["baselines"][0]["cumulativeMs"], 60 * 60_000)

    def test_snapshot_covers_only_time_up_to_vdf_update_and_keeps_zero_remainder(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            vdf = root / "localconfig.vdf"
            vdf.write_text('"Steam" { "apps" { "546560" { "Playtime" "60" } } }', encoding="utf-8")
            cutoff = to_ms(dt.datetime(2020, 1, 1, 21))
            os.utime(vdf, (cutoff // 1000, cutoff // 1000))
            log = root / "logs" / "gameprocess_log.txt"
            log.parent.mkdir()

            def play(start: str, end: str) -> None:
                log.write_text(f"[2020-01-01 {start}] AppID 546560 start in VR mode with 'Pico' 'PICO 4S'\n"
                               f"[2020-01-01 {end}] Remove 546560 from running list\n")

            play("20:30:00", "21:30:00")

            def scan() -> dict:
                _, snapshots, _ = recover_all_local_pcvr(tmp, include_live=False, vrchat_dir=root)
                self.assertEqual(len(snapshots), 1)
                self.assertEqual(snapshots[0]["coveredUntilMs"], cutoff)
                self.assertEqual(snapshots[0]["coveredFromMs"], 0)
                self.assertEqual(snapshots[0]["cumulativeMs"], 60 * 60_000)
                return snapshots[0]

            self.assertEqual(scan()["durationMs"], 30 * 60_000)
            play("20:00:00", "21:00:00")
            self.assertEqual(scan()["durationMs"], 0)
            log.unlink()
            self.assertEqual(scan()["durationMs"], 60 * 60_000)

    def test_midnight_preserves_partial_days_and_deduplicates_overlapping_sources(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "logs").mkdir()
            (root / "logs" / "gameprocess_log.txt").write_text(
                "[2020-01-01 23:59:40] AppID 438100 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2020-01-02 00:00:40] Remove 438100 from running list\n",
                encoding="utf-8",
            )
            (root / "output_log_1.txt").write_text(
                "2020.01.01 23:59:40 Debug - VR Enabled\n2020.01.02 00:01:00 Exit\n", encoding="utf-8"
            )
            self.assertEqual([s["durationMs"] for s in recover_vrchat_logs(root)], [20_000, 60_000])
            srum = root / "srum.csv"
            srum.write_text(
                "Timestamp,ExeInfo,FaceTime\n"
                "2020-01-02 01:00:00,vrchat.exe,60\n"
                "2020-01-02 00:00:40,vrserver.exe,60\n", encoding="utf-8",
            )
            self.assertEqual([s["durationMs"] for s in recover_srum_csv(srum)], [20_000, 40_000])
            out = root / "out.json"
            args = ["recover", "--steam-vr-auto", tmp, "--vrchat-logs", tmp, "--srum-csv", str(srum), "-o", str(out)]
            with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()):
                main()
            sessions = json.loads(out.read_text(encoding="utf-8"))["sessions"]
            self.assertEqual([s["durationMs"] for s in sessions], [20_000, 40_000, 20_000])
            self.assertEqual([s["localDate"] for s in sessions], ["2020-01-01", "2020-01-02", "2020-01-02"])
            self.assertEqual(len({s["sessionId"] for s in sessions}), 3)

    def test_apple_health_midnight_uses_original_offset_and_meta_preserves_short_duration(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml = root / "export.xml"
            xml.write_text(
                '<HealthData><Workout sourceName="PICO" startDate="2020-01-01 23:58:00 -0700" '
                'endDate="2020-01-02 00:01:00 -0700" /></HealthData>', encoding="utf-8"
            )
            self.assertEqual([s["durationMs"] for s in recover_apple_health_xml(xml)], [120_000, 60_000])
            start = to_ms(dt.datetime(2020, 1, 1, 23, 59, 50)) // 1000
            data = [{"timestamp": start, "title": "You played Beat Saber", "duration_seconds": 25}]
            (root / "oculus.json").write_text(json.dumps(data), encoding="utf-8")
            self.assertEqual([s["durationMs"] for s in recover_meta_archive(root)], [10_000, 15_000])

    def test_restarted_game_ignores_rotated_duplicate_and_inactive_gap(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            launch = (
                "[2020-01-01 20:00:00] AppID 438100 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2020-01-01 20:10:00] Remove 438100 from running list\n"
            )
            (logs / "gameprocess_log.previous.txt").write_text(launch, encoding="utf-8")
            (logs / "gameprocess_log.txt").write_text(
                launch + "[2020-01-01 20:13:00] AppID 438100 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2020-01-01 20:23:00] Remove 438100 from running list\n", encoding="utf-8",
            )
            sessions = recover_steam_gameprocess_logs([root], include_live=False)
            self.assertEqual(len(sessions), 1)
            self.assertEqual(sessions[0]["durationMs"], 20 * 60_000)

    def test_poll_pending_game_even_if_logs_unchanged_and_watch_all_inputs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "logs").mkdir()
            (root / "logs" / "gameprocess_log.txt").write_text(
                "[2020-01-01 20:00:00] AppID 438100 adding PID 123 as a tracked process\n"
                "[2020-01-01 20:00:01] AppID 438100 start in VR mode with 'Pico' 'PICO 4S'\n",
                encoding="utf-8",
            )
            sig = pcvr_source_signature([root], root)
            start = to_ms(dt.datetime(2020, 1, 1, 20)) // 1000
            with patch("vrtime_recover._is_pid_running", return_value=True):
                with patch("time.time", return_value=start + 20):
                    sessions, _, meta = recover_all_local_pcvr(tmp, vrchat_dir=root)
                    self.assertTrue(meta["hasPendingLive"])
                    self.assertFalse(sessions)
                with patch("time.time", return_value=start + 60):
                    sessions, _, meta = recover_all_local_pcvr(tmp, vrchat_dir=root)
                    self.assertFalse(meta["hasPendingLive"])
                    self.assertEqual(meta["liveGames"], ["VRChat"])
                    self.assertEqual(sessions[0]["durationMs"], 60_000)
            self.assertEqual(sig, pcvr_source_signature([root], root))
            for rel in ("userdata/123/config/localconfig.vdf", "output_log_1.txt", "logs/vrmonitor.previous.txt"):
                path = root / rel
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("new", encoding="utf-8")
                new_sig = pcvr_source_signature([root], root)
                self.assertNotEqual(sig, new_sig)
                sig = new_sig

    def test_cli_watcher_retries_failed_push_with_unchanged_inputs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "out.json"
            args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                    "--push-url", "http://test.invalid", "-o", str(out)]
            with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    patch("time.sleep", side_effect=[None, KeyboardInterrupt]), \
                    patch("vrtime_recover.push_bundle", side_effect=[OSError("offline"), {}]) as push:
                main()
            self.assertEqual(push.call_count, 2)

    def test_cli_retries_missing_acknowledgement_and_keeps_rotated_logs(self) -> None:
        for first in ({"rejected": 1}, {"accepted": 0}, OSError("offline")):
            with self.subTest(first=first), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                log = root / "output_log_1.txt"
                log.write_text("2020.01.01 20:00:00 Debug - VR Enabled\n2020.01.01 21:00:00 Exit\n", encoding="utf-8")
                args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                        "--push-url", "http://test.invalid", "-o", str(root / "out.json")]
                pauses = iter(range(2))

                def sleep(_):
                    if next(pauses):
                        raise KeyboardInterrupt
                    if isinstance(first, OSError):
                        log.unlink()

                with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                        patch("time.sleep", side_effect=sleep), \
                        patch("vrtime_recover.push_bundle", side_effect=[first, {"accepted": 1}]) as push:
                    main()
                self.assertEqual(push.call_count, 2)
                initial, retried = (call.args[2]["sessions"] for call in push.call_args_list)
                self.assertEqual(len(initial), 1)
                self.assertEqual(initial, retried)

    def test_watcher_restart_restores_only_unchanged_export_for_original_destination(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            out = root / "out.json"
            marker = root / "out.json.pending"
            log = root / "output_log_test.txt"
            log.write_text("2020.01.01 20:00:00 Debug - VR Enabled\n2020.01.01 21:00:00 Exit\n", encoding="utf-8")

            def run(account="alice", url="https://one.invalid", result=None):
                args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                        "--push-url", url, "--account", account, "--password", "fake-password", "-o", str(out)]
                with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                        patch("time.sleep", side_effect=KeyboardInterrupt), \
                        patch("vrtime_recover.login_and_get_token", return_value="fake-token"), \
                        patch("vrtime_recover.push_bundle", side_effect=[result]) as push:
                    main()
                return push.call_args.args[2]["sessions"]

            original = run(result=OSError("offline"))
            self.assertEqual(len(original), 1)
            log.unlink()
            self.assertEqual(set(root.iterdir()), {out, marker})
            self.assertRegex(marker.read_text(), r"^[0-9a-f]{64}$")
            initial = out.read_bytes()
            for opts in ({"account": "bob"}, {"url": "https://two.invalid"}):
                with self.assertRaises(SystemExit):
                    run(**opts)
                self.assertEqual(out.read_bytes(), initial)
            out.write_bytes(initial + b" ")
            with self.assertRaises(SystemExit):
                run()
            self.assertEqual(out.read_bytes(), initial + b" ")
            out.write_bytes(initial)
            self.assertEqual(run(result={"accepted": 1}), original)
            self.assertFalse(marker.exists())
            self.assertEqual(run(result={"accepted": 0}), [])

    def test_watcher_resume_with_sync_key_rejects_other_keys_and_missing_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "recover.json"
            marker = Path(tmp) / "recover.json.pending"
            args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                    "--push-url", "https://test.invalid", "-o", str(out), "--sync-key"]
            with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    patch("time.sleep", side_effect=KeyboardInterrupt), \
                    patch("vrtime_recover.push_bundle", side_effect=OSError("offline")) as push:
                with patch.object(sys, "argv", args + ["original-key"]):
                    main()
                self.assertNotIn("original-key", marker.read_text() + out.read_text(encoding="utf-8"))
                with patch.object(sys, "argv", args + ["other-key"]), self.assertRaises(SystemExit):
                    main()
                out.unlink()
                with patch.object(sys, "argv", args + ["original-key"]), self.assertRaises(SystemExit):
                    main()
                self.assertEqual(push.call_count, 1)
                self.assertTrue(marker.is_file())

    def test_watch_drops_unverified_vrchat_rows_from_an_old_pending_export(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "recover.json"
            args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                    "--push-url", "https://test.invalid", "--sync-key", "test", "-o", str(out)]
            old = {"sessionId": "pc-vrchat:steam:438100:1000", "packageName": "steam:438100",
                   "platform": "pcvr", "startTimeMs": 1000, "endTimeMs": 61000,
                   "durationMs": 60000, "localDate": "1970-01-01"}
            meta = dict(steamSessionCount=0, vrchatExtraSessionCount=1, baselineCount=0,
                        liveGames=[], hasPendingLive=False)
            with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    patch("time.sleep", side_effect=KeyboardInterrupt), \
                    patch("vrtime_recover.push_bundle", side_effect=[OSError("offline"), {}]) as push:
                with patch("vrtime_recover.recover_all_local_pcvr", return_value=([old], [], meta)):
                    main()
                self.assertEqual(push.call_args.args[2]["sessions"], [old])
                main()
                self.assertEqual(push.call_args.args[2]["sessions"], [])

    def test_cli_watches_explicit_vdf_and_stops_retrying_conflicts(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            vdf = Path(tmp) / "localconfig.vdf"
            vdf.write_text('"Steam" { "apps" { "546560" { "Playtime" "60" } } }', encoding="utf-8")
            args = ["recover", "--watch", "--steam-local", str(vdf), "--vrchat-logs", tmp,
                    "--push-url", "http://test.invalid", "-o", str(Path(tmp) / "out.json")]
            pauses = iter(range(3))

            def sleep(_):
                tick = next(pauses)
                if tick == 0:
                    vdf.write_text('"Steam" { "apps" { "546560" { "Playtime" "120" } } }', encoding="utf-8")
                if tick == 2:
                    raise KeyboardInterrupt

            with patch.object(sys, "argv", args), redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    patch("time.sleep", side_effect=sleep), \
                    patch("vrtime_recover.push_bundle", return_value={"conflicts": 1}) as push:
                main()
            self.assertEqual([call.args[2]["baselines"][0]["cumulativeMs"] for call in push.call_args_list],
                             [3_600_000, 7_200_000])

    def test_only_direct_pcvr_upload_marks_source_device(self) -> None:
        for platform in ("pcvr", "quest"):
            bundle = {"sessions": [{"platform": platform}]}
            with patch("urllib.request.urlopen", return_value=io.BytesIO(b'{"accepted": 1}')) as send:
                push_bundle("http://test.invalid", "test", bundle)
            posted = json.loads(send.call_args.args[0].data)
            self.assertNotIn("device", bundle)
            if platform == "pcvr":
                self.assertEqual(posted["device"]["deviceId"], "pc-steamvr")
            else:
                self.assertNotIn("device", posted)

    def test_cli_reuses_login_on_network_failure_and_renews_only_after_401(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            args = ["recover", "--watch", "--steam-vr-auto", tmp, "--vrchat-logs", tmp,
                    "--push-url", "http://test.invalid", "--account", "test", "-o", str(Path(tmp) / "out.json")]
            with patch.object(sys, "argv", args), redirect_stderr(io.StringIO()), \
                    patch("vrtime_recover.push_bundle") as push, self.assertRaises(SystemExit):
                main()
            push.assert_not_called()
            expired = urllib.error.HTTPError("http://test.invalid", 401, "expired", {}, None)
            with patch.object(sys, "argv", args + ["--password", "test"]), \
                    redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()), \
                    patch("time.sleep", side_effect=[None, None, KeyboardInterrupt]), \
                    patch("vrtime_recover.login_and_get_token", side_effect=["first", "second"]), \
                    patch("vrtime_recover.push_bundle", side_effect=[OSError("offline"), expired, {}]) as push:
                main()
            self.assertEqual([call.args[1] for call in push.call_args_list], ["first", "first", "second"])

    def test_steam_vdf_parser(self) -> None:
        sample_vdf = """
        "UserLocalConfigStore"
        {
            "Software"
            {
                "Valve"
                {
                    "Steam"
                    {
                        "apps"
                        {
                            "546560"
                            {
                                "LastPlayed"    "1764000000"
                                "Playtime"      "2520"
                            }
                            "438100"
                            {
                                "Playtime"      "18000"
                            }
                            "730"
                            {
                                "Playtime"      "999"
                            }
                        }
                    }
                }
            }
        }
        """
        parsed = parse_vdf_apps_playtime(sample_vdf)
        self.assertEqual(parsed["546560"]["playtime_min"], 2520)
        self.assertEqual(parsed["438100"]["playtime_min"], 18000)

        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "localconfig.vdf"
            p.write_text(sample_vdf, encoding="utf-8")
            baselines = recover_steam_local([p])
            self.assertEqual(len(baselines), 1)  # Exclude flat games and mixed-mode VRChat totals.
            self.assertEqual(baselines[0]["packageName"], "steam:546560")
            self.assertEqual(baselines[0]["durationMs"], 2520 * 60_000)

    def test_vrchat_logs_recovery(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "output_log_2026-10-01_20-00-00.txt"
            log.write_text(
                "2026.10.01 20:00:10 Log        - Starting VRChat\n"
                "2026.10.01 20:00:12 Debug      - STEAMVR HMD Model: Oculus Quest2\n"
                "2026.10.01 20:00:13 Debug      - XR Device: None\n"
                "2026.10.01 20:00:14 Debug      - Chat: --no-vr\n"
                "2026.10.01 21:35:10 Log        - Exiting VRChat\n",
                encoding="utf-8",
            )
            sessions = recover_vrchat_logs(Path(tmp))
            self.assertEqual(len(sessions), 1)
            self.assertEqual(sessions[0]["localDate"], "2026-10-01")
            self.assertEqual(sessions[0]["durationMs"], 95 * 60_000)

    def test_vrchat_logs_require_headset_and_desktop_flag_wins(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "output_log_1.txt"
            for marker, expected in (
                ("Arg: --no-vr", 0), ('Arg: "--NO-VR"', 0), ("VR Disabled", 0),
                ("STEAMVR HMD Model: None", 0), ("OpenXR controller", 0),
                ("<b>[SteamVR]</b> Not Initialized (109)", 0),
                ("<b>[SteamVR]</b> Initialized. Connected to oculus(pico)", 1),
            ):
                with self.subTest(marker=marker):
                    log.write_text(f"2026.11.22 19:56:16 Debug      -  {marker}\n"
                                   "2026.11.22 20:01:35 Log - Exit\n")
                    self.assertEqual(len(recover_vrchat_logs(Path(tmp))), expected)
            log.write_text("2026.11.22 19:56:16 Debug - STEAMVR HMD Model: Quest\n"
                           "2026.11.22 19:56:17 Debug - VR Disabled\n"
                           "2026.11.22 20:01:35 Log - Exit\n")
            self.assertEqual(recover_vrchat_logs(Path(tmp)), [])

    def test_apple_health_pico_workout_recovery(self) -> None:
        xml = """<?xml version="1.0" encoding="UTF-8"?>
        <HealthData>
          <Workout workoutActivityType="HKWorkoutActivityTypeFitnessGaming"
                   sourceName="PICO"
                   startDate="2026-08-15 20:00:00 +0800"
                   endDate="2026-08-15 20:45:00 +0800" />
          <Workout workoutActivityType="HKWorkoutActivityTypeRunning"
                   sourceName="Apple Watch"
                   startDate="2026-08-15 07:00:00 +0800"
                   endDate="2026-08-15 07:30:00 +0800" />
        </HealthData>
        """
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "export.xml"
            p.write_text(xml, encoding="utf-8")
            sessions = recover_apple_health_xml(p)
            self.assertEqual(len(sessions), 1)
            self.assertEqual(sessions[0]["platform"], "pico")
            self.assertEqual(sessions[0]["localDate"], "2026-08-15")
            self.assertEqual(sessions[0]["durationMs"], 45 * 60_000)

    def test_meta_archive_and_srum_csv_recovery(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            meta_json = Path(tmp) / "oculus_app_activity.json"
            meta_json.write_text(
                '[{"timestamp": 1762000000, "title": "You played Beat Saber", "duration_seconds": 1800}]',
                encoding="utf-8",
            )
            meta_sessions = recover_meta_archive(Path(tmp))
            self.assertEqual(len(meta_sessions), 1)
            self.assertEqual(meta_sessions[0]["appName"], "Beat Saber")
            self.assertEqual(meta_sessions[0]["durationMs"], 1_800_000)

            srum_csv = Path(tmp) / "srum.csv"
            srum_csv.write_text(
                "Timestamp,ExeInfo,FaceTime\n"
                "2026-11-10 21:00:00,C:\\Program Files\\Virtual Desktop Streamer\\VirtualDesktop.Streamer.exe,2400\n"
                "2026-11-10 22:00:00,C:\\Windows\\notepad.exe,1200\n",
                encoding="utf-8",
            )
            srum_sessions = recover_srum_csv(srum_csv)
            self.assertEqual(len(srum_sessions), 1)
            self.assertEqual(srum_sessions[0]["packageName"], "com.VirtualDesktop.Android")
            self.assertEqual(srum_sessions[0]["durationMs"], 2_400_000)

    def test_short_breaks_count_individually_and_still_filter_2d_games(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "logs").mkdir()
            (root / "config" / "vrappconfig").mkdir(parents=True)
            (root / "steamapps").mkdir()

            # Register Arizona Sunshine 2 (1540210) & Red Matter 2 (2081470) as real VR apps, NOT RDR2 (1174180)
            (root / "config" / "vrappconfig" / "steam.app.1540210.vrappconfig").write_text("{}", encoding="utf-8")
            (root / "config" / "vrappconfig" / "steam.app.2081470.vrappconfig").write_text("{}", encoding="utf-8")
            (root / "steamapps" / "appmanifest_1540210.acf").write_text(
                '"AppState" { "appid" "1540210" "name" "Arizona Sunshine 2" }', encoding="utf-8"
            )

            # Two separate breaks total 25m, but neither one exceeds 15m.
            (root / "logs" / "gameprocess_log.txt").write_text(
                "[2026-12-06 17:00:00] AppID 1540210 adding PID 100 as a tracked process\n"
                "[2026-12-06 17:00:05] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S' 1\n"
                "[2026-12-06 17:10:00] AppID 1174180 adding PID 200 as a tracked process\n"
                "[2026-12-06 17:10:01] AppID 1174180 start in VR mode with 'Pico' 'PICO 4S' 1\n"
                "[2026-12-06 17:12:00] Remove 1174180 from running list\n"
                "[2026-12-06 18:00:00] Remove 1540210 from running list\n",
                encoding="utf-8",
            )
            (root / "logs" / "vrmonitor.txt").write_text(
                "Sun Dec 06 2026 17:20:00.000 [Info] - [System] Unknown Transition from 'SteamVRSystemState_Ready' to 'SteamVRSystemState_Standby'.\n"
                "Sun Dec 06 2026 17:30:00.000 [Info] - [System] Unknown Transition from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'.\n"
                "Sun Dec 06 2026 17:40:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
                "Sun Dec 06 2026 17:55:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n",
                encoding="utf-8",
            )

            standby = parse_vrmonitor_standby_intervals(root / "logs")
            self.assertEqual([end - start for start, end in standby], [10 * 60_000, 15 * 60_000])

            sessions = recover_steam_gameprocess_logs([root])
            self.assertEqual(len(sessions), 1)  # RDR2 cleanly filtered out!
            s = sessions[0]
            self.assertEqual(s["packageName"], "steam:1540210")
            self.assertEqual(s["appName"], "Arizona Sunshine 2")
            self.assertEqual(s["deviceName"], "PCVR · PICO 4 Ultra")
            self.assertEqual(s["durationMs"], 60 * 60_000)
            self.assertEqual(s["localDate"], "2026-12-06")

            # Count short breaks only once, even when Steam's cumulative total covers them.
            vdf = root / "localconfig.vdf"
            vdf.write_text(
                '"UserLocalConfigStore" { "Software" { "Valve" { "Steam" { "apps" { "1540210" { "Playtime" "120" } } } } } }',
                encoding="utf-8",
            )
            cutoff = to_ms(dt.datetime(2026, 12, 6, 18)) // 1000
            os.utime(vdf, (cutoff, cutoff))
            baselines = recover_steam_local([vdf], recovered_sessions=sessions)
            self.assertEqual(len(baselines), 1)
            self.assertEqual(baselines[0]["durationMs"], 60 * 60_000)

    def test_standby_threshold_uses_milliseconds_across_log_rotation(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            (logs / "gameprocess_log.txt").write_text(
                "[2026-12-06 20:00:00] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2026-12-06 21:00:00] Remove 1540210 from running list\n")
            (logs / "vrmonitor.previous.txt").write_text(
                "Sun Dec 06 2026 20:10:00.500 [Info] - to 'SteamVRSystemState_Standby'\n")
            for ms, expected in ((500, 3_600_000), (501, 2_699_999)):
                with self.subTest(wake_ms=ms):
                    (logs / "vrmonitor.txt").write_text(
                        f"Sun Dec 06 2026 20:25:00.{ms} [Info] - "
                        "from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
                    sessions = recover_steam_gameprocess_logs([root], include_live=False)
                    self.assertEqual([s["durationMs"] for s in sessions], [expected])

    def test_steam_counters_cannot_add_long_standby_back(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            (logs / "gameprocess_log.txt").write_text(
                "[2020-01-01 20:00:00] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2020-01-01 21:00:00] Remove 1540210 from running list\n")
            (logs / "vrmonitor.txt").write_text(
                "Wed Jan 01 2020 20:20:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
                "Wed Jan 01 2020 20:40:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
            (root / "localconfig.vdf").write_text('"Steam" { "apps" { "1540210" { "Playtime" "120" } } }')

            def check(sessions, baselines):
                self.assertEqual([s["durationMs"] for s in sessions], [40 * 60_000])
                self.assertEqual(len(baselines), 1)
                self.assertEqual(baselines[0]["steamReportedMs"], 120 * 60_000)
                self.assertEqual(baselines[0]["cumulativeMs"], 100 * 60_000)
                self.assertEqual(baselines[0]["durationMs"], 60 * 60_000)

            sessions, baselines, _ = recover_all_local_pcvr(tmp, include_live=False, vrchat_dir=root)
            check(sessions, baselines)
            out = root / "export.json"
            args = ["recover", "--steam-vr-auto", tmp, "--vrchat-logs", tmp, "-o", str(out)]
            for extra in ([], ["--steam-id", "1", "--steam-api-key", "fake"]):
                response = io.BytesIO(b'{"response":{"games":[{"appid":1540210,"playtime_forever":120}]}}')
                with patch.object(sys, "argv", args + extra), redirect_stdout(io.StringIO()), \
                        patch("urllib.request.urlopen", return_value=response):
                    main()
                bundle = json.loads(out.read_bytes())
                check(bundle["sessions"], bundle["baselines"])

    def test_vrchat_log_cannot_fill_standby_at_the_end_of_a_game(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            logs = root / "logs"
            logs.mkdir()
            (logs / "gameprocess_log.txt").write_text(
                "[2020-01-01 20:00:00] AppID 438100 start in VR mode with 'Pico' 'PICO 4S'\n"
                "[2020-01-01 21:00:00] Remove 438100 from running list\n")
            (logs / "vrmonitor.txt").write_text(
                "Wed Jan 01 2020 20:40:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
                "Wed Jan 01 2020 21:00:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
            (root / "output_log_1.txt").write_text(
                "2020.01.01 20:00:01 Debug - VR Enabled\n2020.01.01 21:00:00 Log - Exit\n")
            sessions, _, meta = recover_all_local_pcvr(tmp, include_live=False, vrchat_dir=root)
            self.assertEqual(meta["vrchatExtraSessionCount"], 0)
            self.assertEqual([s["durationMs"] for s in sessions], [40 * 60_000])

    def test_live_ongoing_pcvr_game_syncs_mid_stream(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "logs").mkdir()
            (root / "config" / "vrappconfig").mkdir(parents=True)
            (root / "config" / "vrappconfig" / "steam.app.1540210.vrappconfig").write_text("{}", encoding="utf-8")
            # Ongoing game started at 20:00:00, still running (PID 7777 alive) at 20:25:00 with a 5m standby
            (root / "logs" / "gameprocess_log.txt").write_text(
                "[2026-12-06 20:00:00] AppID 1540210 adding PID 7777 as a tracked process\n"
                "[2026-12-06 20:00:02] AppID 1540210 start in VR mode with 'Pico' 'PICO 4S' 1\n",
                encoding="utf-8",
            )
            (root / "logs" / "vrmonitor.txt").write_text(
                "Sun Dec 06 2026 20:10:00.000 [Info] - [System] Unknown Transition from 'SteamVRSystemState_Ready' to 'SteamVRSystemState_Standby'.\n"
                "Sun Dec 06 2026 20:15:00.000 [Info] - [System] Unknown Transition from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'.\n",
                encoding="utf-8",
            )
            tz = dt.timezone(dt.timedelta(hours=8))
            mid_ms = int(dt.datetime(2026, 12, 6, 20, 25, 0, tzinfo=tz).timestamp() * 1000)
            live_names: list[str] = []
            sessions = recover_steam_gameprocess_logs(
                [root],
                include_live=True,
                live_now_ms=mid_ms,
                pid_checker=lambda pid: pid == 7777,
                live_games_out=live_names,
            )
            self.assertEqual(len(sessions), 1)
            self.assertEqual(sessions[0]["durationMs"], 25 * 60_000)
            self.assertEqual(live_names, ["Arizona Sunshine 2"])

            # Dead/crashed PID must NOT emit a ghost live session
            sessions_dead = recover_steam_gameprocess_logs(
                [root],
                include_live=True,
                live_now_ms=mid_ms,
                pid_checker=lambda pid: False,
            )
            self.assertEqual(len(sessions_dead), 0)

            # A second, still-open break crosses the threshold without new log lines.
            with (root / "logs" / "vrmonitor.txt").open("a", encoding="utf-8") as log:
                log.write("Sun Dec 06 2026 20:30:00.000 [Info] - to 'SteamVRSystemState_Standby'\n")
            boundary = to_ms(dt.datetime(2026, 12, 6, 20, 45))
            for now, minutes in ((boundary, 45), (boundary + 1_000, 30)):
                rows = recover_steam_gameprocess_logs([root], live_now_ms=now, pid_checker=lambda pid: True)
                self.assertEqual(rows[0]["sessionId"], sessions[0]["sessionId"])
                self.assertEqual(rows[0]["durationMs"], minutes * 60_000)


class OpenVRRecoveryTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.logs = self.root / "logs"
        self.logs.mkdir()
        self.log = self.logs / "vrcompositor.txt"
        self.previous = self.logs / "vrcompositor.previous.txt"
        self.monitor = self.logs / "vrmonitor.txt"
        self.steam = self.logs / "gameprocess_log.txt"
        self.midnight = to_ms(dt.datetime(2020, 1, 2))

    def recover(self, exe="SampleGame.exe", *, since=0, now=None):
        self.ends = {}
        self.pending = []
        return recover_openvr_game(
            [self.root], exe, "Sample Game", started_after_ms=since,
            run_ends_out=self.ends, pending_games_out=self.pending, live_now_ms=now,
        )

    def test_exact_executable_and_pid_across_rotation_ignore_probes_and_open_connections(self):
        self.steam.write_text(
            "[2020-01-01 19:30:00] AppID 250820 adding PID 51 as a tracked process\n"
            "[2020-01-01 19:30:01] AppID 250820 start in VR mode with 'Pico' 'PICO 4S' 1\n")
        self.assertEqual([], self.recover())  # The runtime alone isn't gameplay.
        self.previous.write_text(
            "Wed Jan 01 2020 19:00:00.000 [Info] - External connection from C:\\NotSampleGame.exe 100\n"
            "Wed Jan 01 2020 19:08:00.000 [Info] - Process SampleGame (100) disconnected\n"
            "Wed Jan 01 2020 19:10:00.000 [Info] - External connection from C:\\SampleGameXexe 101\n"
            "Wed Jan 01 2020 19:20:00.000 [Info] - Process SampleGame (101) disconnected\n"
            "Wed Jan 01 2020 19:29:50.000 [Info] - External connection from C:\\SampleGame.exe 102\n"
            "Wed Jan 01 2020 19:29:52.111 [Info] - Process SampleGame (102) disconnected (Thread(0x0)\n"
            "Wed Jan 01 2020 19:30:00.123 [Info] - External connection from C:\\Test Games\\SAMPLEGAME.EXE 102\n"
            "Wed Jan 01 2020 19:31:00.000 [Info] - Process SampleGame (103) disconnected\n")
        self.log.write_text(
            "Wed Jan 01 2020 19:31:00.000 [Info] - Process SampleGame (103) disconnected\n"
            "Wed Jan 01 2020 19:32:00.000 [Info] - Process SomeOtherGame (102) disconnected\n"
            "Wed Jan 01 2020 19:35:00.456 [Info] - Process samplegame (102) disconnected (Thread(0x0)\n"
            "Wed Jan 01 2020 19:36:00.000 [Info] - External connection from C:\\SampleGame.exe 104\n")
        [row] = self.recover()
        start = to_ms(dt.datetime(2020, 1, 1, 19, 30)) + 123
        self.assertEqual(f"steamvr:openvr:samplegame.exe:{start}", row["sessionId"])
        self.assertEqual("openvr:samplegame.exe", row["packageName"])
        self.assertEqual("Sample Game", row["appName"])
        self.assertEqual("PCVR · PICO 4 Ultra", row["deviceName"])
        self.assertEqual(300_333, row["durationMs"])
        self.assertEqual({row["sessionId"]: start + 300_333}, self.ends)
        self.assertEqual([], self.recover(since=start + 1))
        self.assertEqual([], recover_steam_gameprocess_logs([self.root]))
        for exe in ("", "*.exe", r"C:\SampleGame.exe", "folder/SampleGame.exe", "SampleGame",
                    "One\nTwo.exe", "a" * 245 + ".exe"):
            with self.assertRaises(ValueError):
                self.recover(exe)

    def test_non_ascii_filenames_with_spaces_and_literal_punctuation(self):
        self.log.write_text(
            "Thu Jan 02 2020 00:00:00.000 [Info] - External connection from C:\\游戏\\演示 (A) [1].exe 7\n"
            "Thu Jan 02 2020 00:02:00.000 [Info] - Process 演示 (A) [1] (7) disconnected\n", encoding="utf-8")
        [row] = self.recover("演示 (a) [1].EXE")
        self.assertEqual("openvr:演示 (a) [1].exe", row["packageName"])

    def test_restarts_overlap_rotation_and_cross_midnight_with_one_exit_checkpoint(self):
        self.steam.write_text(
            "[2020-01-01 20:00:00] AppID 250820 start in VR mode with 'Pico' 'PICO 4S'\n"
            "[2020-01-01 20:01:00] Remove 250820 from running list\n")
        run = (
            "Wed Jan 01 2020 23:40:00.000 [Info] - External connection from C:\\SampleGame.exe 1\n"
            "Wed Jan 01 2020 23:45:00.000 [Info] - Process SampleGame (1) disconnected\n")
        self.previous.write_text(run)
        self.log.write_text(run +
            "Wed Jan 01 2020 23:50:00.000 [Info] - External connection from C:\\SampleGame.exe 2\n"
            "Thu Jan 02 2020 00:15:00.000 [Info] - Process SampleGame (2) disconnected\n"
            "Thu Jan 02 2020 00:20:00.001 [Info] - External connection from C:\\SampleGame.exe 3\n"
            "Thu Jan 02 2020 00:20:30.001 [Info] - Process SampleGame (3) disconnected\n")
        self.monitor.write_text(
            "Wed Jan 01 2020 23:55:00.000 [Info] - to 'SteamVRSystemState_Standby'\n"
            "Thu Jan 02 2020 00:11:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
        rows = self.recover()
        self.assertEqual([600_000, 240_000, 30_000], [r["durationMs"] for r in rows])
        self.assertEqual(["2020-01-01", "2020-01-02", "2020-01-02"], [r["localDate"] for r in rows])
        self.assertEqual("PCVR (SteamVR)", rows[0]["deviceName"])
        self.assertEqual(self.midnight + 660_000, rows[1]["startTimeMs"])
        self.assertEqual([self.midnight + m for m in (900_000, 900_000, 1_230_001)],
                         [self.ends[r["sessionId"]] for r in rows])
        enrolled = self.recover(since=self.midnight - 600_000)
        self.assertEqual([300_000, 240_000, 30_000], [r["durationMs"] for r in enrolled])

    def test_open_break_defers_until_wake_or_threshold_and_preserves_disconnect(self):
        self.log.write_text(
            "Thu Jan 02 2020 00:00:00.000 [Info] - External connection from C:\\SampleGame.exe 7\n"
            "Thu Jan 02 2020 00:08:00.000 [Info] - Process SampleGame (7) disconnected\n")
        self.monitor.write_text("Thu Jan 02 2020 00:02:00.000 [Info] - to 'SteamVRSystemState_Standby'\n")
        boundary = self.midnight + 17 * 60_000
        self.assertEqual([], self.recover(now=boundary))
        self.assertTrue(self.pending)
        self.assertFalse(self.ends)
        [row] = self.recover(now=boundary + 1)
        self.assertEqual(120_000, row["durationMs"])
        self.assertEqual(self.midnight + 480_000, self.ends[row["sessionId"]])
        self.assertFalse(self.pending)
        with self.monitor.open("a") as log:
            log.write("Thu Jan 02 2020 00:17:00.000 [Info] - from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'\n")
        [row] = self.recover(now=boundary)
        self.assertEqual(480_000, row["durationMs"])


if __name__ == "__main__":
    unittest.main()
