"""Aggregate only the players explicitly supplied by the visibility check."""

import datetime as dt
import hashlib
import re
import unicodedata
from collections import Counter, defaultdict


def _key(title):
    # Preserve punctuation, numbers and subtitles so sequels stay separate.
    return "".join(unicodedata.normalize("NFKC", title).casefold().split())


# Some older imports include the VR shell or a transport as a foreground app.
# Its time can count towards the owner's total without becoming a game entry.
_NON_GAMES = {
    "android", "com.vrtime.app", "com.immersed.immersed", "com.limelight",
    "steam:250820", "com.oculus.move.history", "com.picovr.fitness.history",
    "com.pico.browser", "com.ss.android.ttvr", "com.iqiyi.ivrcinema.pico", "com.ss.android.vrlive",
}
_SYSTEM = re.compile(
    r"com\.(?:android\.(?:systemui|launcher3?|settings|providers|internal|vending)\b"
    r"|oculus\.(?:os|panelapp|vrshell|shellenv|systemux|guardian|horizon|store|browser)\b"
    r"|(?:pvr|picovr|picoxr|pico|bytedance\.pico)\.(?:launcher|home|vrshell|xrshell|settings|systemui|store|service)\b)"
)
_TOOL_NAMES = {
    "steamvr", "steamvrhome", "steamvr串流", "virtualdesktop", "virtualdesktop串流",
    "steamlink", "picoconnect", "pico互联", "pico互联串流", "pico串流助手",
    "metaquestlink", "airlink", "alvr", "系统界面", "系统桌面", "桌面", "vr桌面",
    "pico桌面", "questhome", "vrtime", "未命名应用", "systemui", "steamvrdashboard",
    "steamvrdesktop", "oculushome", "picohome", "metaremotedesktop",
}


def _game_title(app):
    # Actual SteamVR games are also labelled streaming. Only the headset-side
    # streaming clients and known PC transports should be skipped.
    if app["category"] == "streaming" and not app["pcvrMs"]:
        return None
    if app["canonicalId"].startswith("stream:"):
        return None
    packages = [pkg.casefold() for pkg in app["packages"]]
    if all(pkg in _NON_GAMES or _SYSTEM.match(pkg) for pkg in packages):
        return None
    title = " ".join(app["appName"].split())
    if not title or _key(title) in _TOOL_NAMES:
        return None
    # An absent title falls back to the package, truncated to 120 characters.
    if not app["canonicalId"].startswith("game:") or app["isCustomMerged"]:
        if title == app["canonicalId"] or any(title.casefold() == p[:120] for p in packages):
            return None
    if re.fullmatch(r"(?:[a-z_]\w*\.){2,}[\w-]+|(?:steam|pkg|game|stream):\S+|vrt_\S+", title, re.I):
        return None
    return title


def _players(totals, profiles):
    rows = [{**profiles[uid], "totalMs": total} for uid, total in totals.items()]
    return sorted(rows, key=lambda row: (-row["totalMs"], _key(row["displayName"]), row["displayName"]))


def build_leaderboard(store, participants, game_id=None):
    """Return public totals or a single game, without querying unlisted accounts."""
    today = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=store.tz_offset_minutes)).date().isoformat()
    profiles = {}
    for uid, name, listed_id, has_avatar in participants:
        profiles[uid] = {"displayName": name, "profileId": listed_id}
        if has_avatar:
            profiles[uid]["hasAvatar"] = True
    totals = {}
    records = []
    parents = {}
    canonical_titles = {}

    def root(key):
        while key != parents[key]:
            parents[key] = parents[parents[key]]
            key = parents[key]
        return key

    for uid in profiles:
        sessions, baselines, aliases = store._stats_data(uid, public_until=today, for_sharing=True)
        overview = store._overview_stats(sessions, baselines, 182, today)
        total = overview["summary"]["totalMs"]
        if total <= 0:
            continue
        totals[uid] = total
        for app in store._rank_apps(sessions, baselines, aliases):
            if app["totalMs"] <= 0:
                continue
            title = _game_title(app)
            if not title:
                continue
            key = _key(title)
            parents.setdefault(key, key)
            # A package can have translated titles. Link via the real target
            # package, never via a player's private alias id or source package.
            anchors = {"pkg:" + p.casefold() for p in app["packages"] if p not in app["customPackages"]}
            if not app["isCustomMerged"]:
                anchors.add(app["canonicalId"])
            for anchor in anchors:
                other = canonical_titles.setdefault(anchor, key)
                parents[root(key)] = root(other)
            records.append((key, title, uid, app["totalMs"]))

    scores = defaultdict(Counter)
    titles = defaultdict(Counter)
    for key, title, uid, amount in records:
        group = root(key)
        scores[group][uid] += amount
        titles[group][title] += 1

    games = []
    for group, per_player in scores.items():
        counts = titles[group]
        name = min(counts, key=lambda t: (-counts[t], t.casefold(), t))
        public_id = hashlib.sha256(_key(name).encode()).hexdigest()[:24]
        game = {"id": public_id, "name": name, "totalMs": sum(per_player.values()), "players": len(per_player)}
        if public_id == game_id:
            return {"game": game, "players": _players(per_player, profiles)}
        games.append(game)
    if game_id is not None:
        return None
    games.sort(key=lambda game: (-game["totalMs"], _key(game["name"])))
    return {"players": _players(totals, profiles), "games": games}
