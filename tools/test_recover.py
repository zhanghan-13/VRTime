import tempfile
import unittest
from pathlib import Path

from vrtime_recover import (
    parse_vdf_apps_playtime,
    parse_vrmonitor_standby_intervals,
    recover_apple_health_xml,
    recover_meta_archive,
    recover_srum_csv,
    recover_steam_gameprocess_logs,
    recover_steam_local,
    recover_vrchat_logs,
)


class VRTimeRecoveryTests(unittest.TestCase):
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
            self.assertEqual(len(baselines), 2)  # CS2 (730) filtered out by VR catalog
            self.assertEqual(baselines[0]["appName"], "VRChat")
            self.assertEqual(baselines[0]["durationMs"], 18000 * 60_000)

    def test_vrchat_logs_recovery(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "output_log_2026-10-01_20-00-00.txt"
            log.write_text(
                "2026.10.01 20:00:10 Log        - Starting VRChat\n"
                "2026.10.01 21:35:10 Log        - Exiting VRChat\n",
                encoding="utf-8",
            )
            sessions = recover_vrchat_logs(Path(tmp))
            self.assertEqual(len(sessions), 1)
            self.assertEqual(sessions[0]["localDate"], "2026-10-01")
            self.assertEqual(sessions[0]["durationMs"], 95 * 60_000)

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

    def test_steam_gameprocess_and_standby_deduction_filters_2d_games(self) -> None:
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

            # Simulate 60m Arizona Sunshine 2 with a 10m headset standby break + accidental RDR2 overlap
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
                "Sun Dec 06 2026 17:30:00.000 [Info] - [System] Unknown Transition from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'.\n",
                encoding="utf-8",
            )

            standby = parse_vrmonitor_standby_intervals(root / "logs")
            self.assertEqual(len(standby), 1)

            sessions = recover_steam_gameprocess_logs([root])
            self.assertEqual(len(sessions), 1)  # RDR2 cleanly filtered out!
            s = sessions[0]
            self.assertEqual(s["packageName"], "steam:1540210")
            self.assertEqual(s["appName"], "Arizona Sunshine 2")
            self.assertEqual(s["deviceName"], "PCVR · PICO 4 Ultra")
            self.assertEqual(s["durationMs"], 50 * 60_000)  # 60m wall - 10m standby = exact 50m!
            self.assertEqual(s["localDate"], "2026-12-06")

            # Verify localconfig.vdf baseline deducts already-recovered 50m from 120m total -> 70m remainder
            vdf = root / "localconfig.vdf"
            vdf.write_text(
                '"UserLocalConfigStore" { "Software" { "Valve" { "Steam" { "apps" { "1540210" { "Playtime" "120" } } } } } }',
                encoding="utf-8",
            )
            baselines = recover_steam_local([vdf], recovered_sessions=sessions)
            self.assertEqual(len(baselines), 1)
            self.assertEqual(baselines[0]["durationMs"], 70 * 60_000)

    def test_live_ongoing_pcvr_game_syncs_mid_stream(self) -> None:
        import datetime as dt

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
            self.assertEqual(sessions[0]["durationMs"], 20 * 60_000)  # 25m elapsed - 5m standby = 20m live!
            self.assertEqual(live_names, ["Arizona Sunshine 2"])

            # Dead/crashed PID must NOT emit a ghost live session
            sessions_dead = recover_steam_gameprocess_logs(
                [root],
                include_live=True,
                live_now_ms=mid_ms,
                pid_checker=lambda pid: False,
            )
            self.assertEqual(len(sessions_dead), 0)


if __name__ == "__main__":
    unittest.main()
