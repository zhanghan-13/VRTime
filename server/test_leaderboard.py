import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from leaderboard import build_leaderboard
from vrtime_server import VRTimeStore


HOUR = 3_600_000


class LeaderboardTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.store = VRTimeStore(Path(temp.name) / "board.db")
        self.people = [("private-a", "Amy", "a" * 32, False), ("private-b", "Bob", "b" * 32, False)]

    def play(self, uid, package, name, hours=1, *, baseline=False, **fields):
        item = {"packageName": package, "appName": name, "durationMs": hours * HOUR,
                "platform": "quest", **fields}
        if baseline:
            item["baselineId"] = "history:" + package
            payload = {"baselines": [item]}
        else:
            item.update(sessionId="session:" + package, startTimeMs=1_700_000_000_000)
            payload = {"sessions": [item]}
        result = self.store.push_sync({"deviceId": "private-device", **payload}, user_id=uid)
        self.assertEqual(0, result["rejected"])

    def test_no_catalog_entries_or_empty_players(self):
        self.play("private-a", "quest.deleted", "Deleted", deleted=True)
        self.play("private-b", "quest.future", "Future", localDate="2999-01-01")
        for participants in [[], self.people]:
            self.assertEqual({"players": [], "games": []}, build_leaderboard(self.store, participants))
            self.assertIsNone(build_leaderboard(self.store, participants, "f" * 24))

    def test_upgrade_keeps_previous_links_and_does_not_enroll_them(self):
        auth = self.store.register_user("oldplayer", "password")
        uid = auth["user"]["userId"]
        self.play(uid, "quest.one", "One")
        with self.store._connect() as db:
            db.executescript("""
                DROP TABLE profile_shares;
                CREATE TABLE profile_shares (
                    user_id TEXT PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
                    token TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL,
                    show_times INTEGER NOT NULL DEFAULT 0
                );
            """)
            db.execute("INSERT INTO profile_shares VALUES (?, ?, ?, 1)", (uid, "a" * 32, "Player"))
        for _ in range(2):
            upgraded = VRTimeStore(self.store.db_path)
            self.assertEqual([], upgraded.leaderboard()["players"])
            self.assertEqual("a" * 32, upgraded.get_share(uid)["token"])
            self.assertTrue(upgraded.get_public_profile("a" * 32)["showTimes"])
            self.assertEqual(uid, upgraded.authenticate_token(auth["token"])["userId"])

    def test_upgrade_gives_existing_participants_a_separate_stable_profile_link(self):
        uid = self.store.register_user("listedplayer", "password")["user"]["userId"]
        self.play(uid, "quest.one", "One")
        with self.store._connect() as db:
            db.executescript("""
                DROP TABLE profile_shares;
                CREATE TABLE profile_shares (
                    user_id TEXT PRIMARY KEY, token TEXT UNIQUE NOT NULL, display_name TEXT NOT NULL,
                    show_times INTEGER NOT NULL DEFAULT 0, listed INTEGER NOT NULL DEFAULT 0
                );
            """)
            db.execute("INSERT INTO profile_shares VALUES (?, ?, ?, 0, 1)", (uid, "b" * 32, "Player"))
        upgraded = VRTimeStore(self.store.db_path)
        [player] = upgraded.leaderboard()["players"]
        self.assertNotEqual("b" * 32, player["profileId"])
        self.assertNotIn("hasAvatar", player)
        self.assertIsNone(upgraded.get_public_avatar(player["profileId"]))
        self.assertEqual(upgraded.get_public_profile("b" * 32), upgraded.get_public_profile(player["profileId"]))
        self.assertEqual([player], VRTimeStore(self.store.db_path).leaderboard()["players"])

    def test_visibility_and_public_projection(self):
        a = self.store.register_user("owner", "password", "owner@example.org")
        b = self.store.register_user("other", "password")
        uid = a["user"]["userId"]
        hidden = b["user"]["userId"]
        self.play(uid, "com.private.target", "Public Game")
        self.play(uid, "com.private.unknown", "")  # package fallback must stay private
        self.play(hidden, "com.private.other", "Unlisted Game", 50)
        self.store.set_share(hidden, {"displayName": "Unlisted"})
        self.assertEqual({"players": [], "games": []}, self.store.leaderboard())
        share = self.store.set_share(uid, {"displayName": "Player", "listed": True})
        with patch.object(self.store, "_stats_data", wraps=self.store._stats_data) as calls:
            result = self.store.leaderboard()
            self.assertEqual([uid], [call.args[0] for call in calls.call_args_list])
        profile_id = result["players"][0]["profileId"]
        self.assertRegex(profile_id, r"^[0-9a-f]{32}$")
        player = {"displayName": "Player", "profileId": profile_id}
        self.assertEqual([dict(player, totalMs=2 * HOUR)], result["players"])
        [game] = result["games"]
        self.assertRegex(game["id"], r"^[0-9a-f]{24}$")
        self.assertEqual({"id": game["id"], "name": "Public Game", "totalMs": HOUR, "players": 1}, game)
        detail = self.store.leaderboard(game["id"])
        self.assertEqual({"game": game, "players": [dict(player, totalMs=HOUR)]}, detail)
        for private in (uid, hidden, a["token"], share["token"], "owner", "Unlisted", "com.private",
                        "userId", "canonicalId", "private-device", "packageName", "sessionId", "legacyMs"):
            self.assertNotIn(private, json.dumps([result, detail]))
        self.store.revoke_share(uid)
        self.assertIsNone(self.store.leaderboard(game["id"]))

    def test_totals_follow_owner_stats_without_transport_games(self):
        self.play("private-a", "com.pico.connect", "PICO Connect", 7, category="streaming")
        self.play("private-a", "steam:620980", "Beat Saber", 3, platform="pcvr", category="streaming")
        self.play("private-a", "com.beatgames.beatsaber", "节奏光剑", 2, baseline=True)
        self.play("private-b", "com.pico.connect", "PICO Connect", 9, baseline=True, category="streaming")
        self.play("private-b", "steam:620980", "Beat Saber", 4, baseline=True, platform="pcvr", category="streaming")
        result = build_leaderboard(self.store, self.people)
        self.assertEqual([9 * HOUR, 5 * HOUR], [row["totalMs"] for row in result["players"]])
        for uid, name, profile_id, _ in self.people:
            total = self.store.get_overview(user_id=uid)["summary"]["totalMs"]
            self.assertIn({"displayName": name, "profileId": profile_id, "totalMs": total}, result["players"])
        [game] = result["games"]
        self.assertEqual(("Beat Saber", 9 * HOUR, 2), (game["name"], game["totalMs"], game["players"]))
        detail = build_leaderboard(self.store, self.people, game["id"])
        self.assertEqual([{"displayName": "Amy", "profileId": "a" * 32, "totalMs": 5 * HOUR},
                          {"displayName": "Bob", "profileId": "b" * 32, "totalMs": 4 * HOUR}], detail["players"])

    def test_localized_package_and_title_variants_keep_sequels_separate(self):
        self.play("private-a", "quest.alpha", "星际之旅", 2)
        self.play("private-b", "quest.alpha", "Star Trip", 3)
        self.play("private-a", "pico.alpha", "Ｓｔａｒ　ＴＲＩＰ", 1)
        self.play("private-a", "quest.beta", "Star Trip 2", 4)
        self.play("private-b", "quest.gamma", "Star Trip II", 1)
        board = build_leaderboard(self.store, self.people)
        self.assertEqual(board, build_leaderboard(self.store, self.people[::-1]))
        self.assertEqual([6 * HOUR, 4 * HOUR, HOUR], [g["totalMs"] for g in board["games"]])
        game = board["games"][0]
        self.assertEqual(2, game["players"])
        detail = build_leaderboard(self.store, self.people, game["id"])
        self.assertEqual([{"displayName": "Amy", "profileId": "a" * 32, "totalMs": 3 * HOUR},
                          {"displayName": "Bob", "profileId": "b" * 32, "totalMs": 3 * HOUR}], detail["players"])

    def test_alias_ids_are_private_and_only_titles_cross_accounts(self):
        for uid, title in [("private-a", "Space Run"), ("private-b", "Space Run 2")]:
            self.play(uid, "com.private.source", "Source")
            self.play(uid, "com.private.target", "Target", 2)
            self.store.upsert_aliases(uid, [
                {"packageName": "com.private." + pkg, "canonicalId": "private-id", "displayName": title}
                for pkg in ["source", "target"]
            ])
        self.play("private-b", "steam:777", "SPACE RUN", 4)
        board = build_leaderboard(self.store, self.people)
        self.assertEqual([(7 * HOUR, 2), (3 * HOUR, 1)], [(g["totalMs"], g["players"]) for g in board["games"]])
        self.assertNotIn("private", json.dumps(board))

    def test_alias_keeps_real_target_identity_without_merging_its_source_elsewhere(self):
        self.play("private-a", "quest.target", "星际之旅")
        self.play("private-a", "quest.source", "Source", 2)
        self.store.upsert_aliases("private-a", [{
            "packageName": "quest.source", "canonicalId": "pkg:quest.target", "displayName": "星际之旅"
        }])
        self.play("private-b", "quest.target", "Star Trip", 3)
        self.play("private-b", "quest.source", "Source", 1)
        games = build_leaderboard(self.store, self.people)["games"]
        self.assertEqual([(6 * HOUR, 2), (HOUR, 1)], [(g["totalMs"], g["players"]) for g in games])
        self.assertEqual("Source", games[1]["name"])

    def test_shells_streaming_tools_and_duplicate_participants(self):
        self.play("private-a", "com.oculus.vrshell.desktop", "Home")
        self.play("private-a", "com.picovr.launcher", "Launcher")
        self.play("private-a", "com.pico.browser", "浏览器")
        self.play("private-a", "com.ss.android.ttvr", "PICO 视频", baseline=True)
        self.play("private-a", "com.iqiyi.ivrcinema.pico", "爱奇艺VR")
        self.play("private-a", "com.ss.android.vrlive", "抖音XR")
        self.play("private-a", "steam:250820", "SteamVR", platform="pcvr", category="streaming")
        self.play("private-a", "com.VirtualDesktop.Android", "Virtual Desktop")
        self.play("private-a", "quest.one", "Target")
        self.play("private-b", "quest.two", "Target")
        same = [(uid, "Same", profile_id, has_avatar) for uid, _, profile_id, has_avatar in self.people]
        board = build_leaderboard(self.store, same + same[:1])
        self.assertCountEqual(["a" * 32, "b" * 32], [p["profileId"] for p in board["players"]])
        [game] = board["games"]
        self.assertEqual(("Target", 2 * HOUR, 2), (game["name"], game["totalMs"], game["players"]))


if __name__ == "__main__":
    unittest.main()
