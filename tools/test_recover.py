import tempfile
import unittest
from pathlib import Path

from vrtime_recover import (
    parse_vdf_apps_playtime,
    recover_apple_health_xml,
    recover_meta_archive,
    recover_srum_csv,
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


if __name__ == "__main__":
    unittest.main()
