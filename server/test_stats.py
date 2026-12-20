import tempfile
import unittest
from pathlib import Path

from vrtime_server import LEGACY_USER_ID, VRTimeStore


HOUR = 3_600_000


class VRTimeStatsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.store = VRTimeStore(Path(directory.name) / "stats.db", tz_offset_minutes=330)

    @staticmethod
    def baseline(key, platform, hours, category="streaming"):
        return {
            "baselineId": key,
            "packageName": key,
            "platform": platform,
            "category": category,
            "durationMs": hours * HOUR,
        }

    def assert_hours(self, hours, platform="all", category="all"):
        summary = self.store.get_overview(platform=platform, category=category)["summary"]
        apps = self.store.get_apps(platform=platform, category=category)
        self.assertEqual(hours * HOUR, summary["totalMs"])
        self.assertEqual(hours * HOUR, sum(a["totalMs"] for a in apps))

    def test_steam_credit_is_applied_once_before_platform_filter(self):
        self.store.push_sync({
            "deviceId": "test",
            "baselines": [
                self.baseline("pico-link", "pico", 22),
                self.baseline("steam:438100", "pcvr", 12),
            ],
        })
        self.assert_hours(22)
        self.assert_hours(10, platform="pico")
        self.assert_hours(12, platform="pcvr")
        self.assert_hours(22, category="streaming")
        self.assert_hours(10, platform="pico", category="streaming")
        # The raw backup and sync data must keep the original connector duration.
        self.assertEqual(22 * HOUR, self.store.list_baselines(platform="pico")[0]["durationMs"])
        self.assertEqual([], self.store.get_overview()["heatmap"])

    def test_equal_connector_baselines_use_consistent_order_across_tabs(self):
        self.store.push_sync({
            "deviceId": "test",
            "baselines": [
                self.baseline("b", "quest", 5),
                self.baseline("a", "pico", 5),
                self.baseline("steam", "pcvr", 7),
                self.baseline("native", "pico", 5, "standalone"),
            ],
        })
        self.assert_hours(15)
        self.assert_hours(5, platform="pico")
        self.assert_hours(3, platform="quest")
        self.assert_hours(0, platform="pico", category="streaming")
        self.assert_hours(5, category="standalone")
        self.assertEqual(66, self.store.get_overview()["summary"]["streamingSharePct"])

    def test_calendar_uses_filtered_dated_sessions_even_outside_top_eight(self):
        def session(sid, pkg, platform, day, category="standalone"):
            return {"sessionId": sid, "packageName": pkg, "appName": "Test game", "platform": platform,
                    "category": category, "startTimeMs": 1_760_000_000_000 + sid * HOUR,
                    "durationMs": HOUR, "localDate": day}

        self.store.push_sync({"deviceId": "test", "sessions": [
            session(1, "first", "pico", "2025-01-01"),
            session(2, "second", "quest", "2025-10-09"),
            session(3, "third", "pcvr", "2025-10-09", "streaming"),
            session(4, "link", "pico", "2025-10-09", "streaming"),
        ], "baselines": [self.baseline(f"old{i}", "quest", 4, "standalone") for i in range(9)]})
        for platform, category, expected, cid in [
            ("all", "all", 2, "pkg:first"), ("quest", "all", 1, "pkg:second"),
            ("all", "streaming", 1, "pkg:third"), ("pico", "all", 0, None),
        ]:
            with self.subTest(platform=platform, category=category):
                data = self.store.get_overview(platform, category, today_override="2025-10-09")
                if not expected:
                    self.assertEqual([], data["calendarGames"])
                    continue
                [game] = data["calendarGames"]
                self.assertEqual(cid, game["id"])
                self.assertEqual({"2025-10-09": expected * HOUR}, game["dailyMs"])
                [app] = self.store.get_day_sessions("2025-10-09", platform, category)["apps"]
                self.assertEqual(cid, app["canonicalId"])
                self.assertEqual(expected * HOUR, app["totalMs"])

    def test_only_custom_source_package_is_removable_in_either_order(self):
        for i, name in enumerate(("Target", "Source")):
            self.store.push_sync({
                "deviceId": "test",
                "sessions": [{
                    "sessionId": name,
                    "packageName": "com." + name,
                    "appName": name,
                    "startTimeMs": 1_760_000_000_000 + i * HOUR,
                    "durationMs": HOUR,
                    "localDate": "2025-10-09",
                }],
            })
        for source, target in (("Source", "Target"), ("Target", "Source")):
            with self.subTest(source=source):
                package = "com." + source
                self.store.upsert_aliases(LEGACY_USER_ID, [{
                    "packageName": package,
                    "canonicalId": "pkg:com." + target.lower(),
                    "displayName": target,
                }])
                [game] = self.store.get_apps()
                self.assertEqual(2 * HOUR, game["totalMs"])
                self.assertTrue(game["isCustomMerged"])
                self.assertEqual([package], game["customPackages"])
                day = self.store.get_day_sessions("2025-10-09")
                self.assertEqual(330, day["tzOffsetMinutes"])
                self.assertEqual([game["canonicalId"]], [app["canonicalId"] for app in day["apps"]])
                self.assertEqual(1, self.store.delete_alias(LEGACY_USER_ID, package))
                self.assertEqual(2, len(self.store.get_apps()))
                self.assertFalse(any(app["customPackages"] for app in self.store.get_apps()))


if __name__ == "__main__":
    unittest.main()
