#!/usr/bin/env python3
"""
VRTime Sync Server (v1.5.0)
Zero-dependency Python 3 + SQLite (WAL) backend for syncing VR playtime across
Meta Quest, PICO, and PCVR streaming companions.

Features:
- Multi-user account system (PBKDF2-SHA256 password hashing + hashed bearer tokens + strict per-user isolation)
- Versioned sync and explicit PCVR account binding
- Cross-platform game unification (Quest + PICO + Steam/PCVR merged into one game with per-platform breakdown)
- Dual-layer history: exact play_sessions (heatmap) + legacy_baselines (multi-year totals)
- Opt-in, revocable read-only profiles for sharing playtime
- Optional VRTIME_SYNC_TOKEN support for headless CLI scripts
"""

from __future__ import annotations

from bisect import bisect_left
from contextlib import contextmanager
import csv
import datetime as dt
import hashlib
import hmac
import io
import json
import os
import random
import re
import secrets
import socket
import sqlite3
import subprocess
import sys
import threading
import time
import uuid
from collections import deque
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import chain
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlparse

if __package__:
    from .leaderboard import build_leaderboard
    from .share_qr import avatar_png, normalize_origin, qr_png
else:
    from leaderboard import build_leaderboard
    from share_qr import avatar_png, normalize_origin, qr_png

APP_VERSION = "1.5.0"
DISCOVERY_MAGIC = b"VRTIME_DISCOVER_V1"
DEFAULT_DISCOVERY_PORT = 8788
BASE_DIR = Path(__file__).resolve().parent
WEB_DIR = BASE_DIR / "web"
PROFILE_DAYS = 182
FIRST_PROFILE_YEAR = 1970  # Synced session timestamps are positive Unix milliseconds.
WEB_ASSETS = {
    "profile.css": "text/css", "mobile.css": "text/css",
    "profile.js": "text/javascript", "mobile.js": "text/javascript",
    "headset.js": "text/javascript", "headset.css": "text/css",
    "leaderboard.js": "text/javascript", "leaderboard.css": "text/css",
    "share.js": "text/javascript",
    "sw.js": "text/javascript", "icon.svg": "image/svg+xml",
    "favicon.ico": "image/x-icon", "apple-touch-icon.png": "image/png",
    "icon-192.png": "image/png", "icon-512.png": "image/png",
    "manifest.webmanifest": "application/manifest+json",
}

LEGACY_USER_ID = "legacy-default"
PBKDF2_ITERATIONS = 200_000
WEB_TOKEN_TTL_MS = 90 * 24 * 3600 * 1000
HEADSET_TOKEN_TTL_MS = 365 * 24 * 3600 * 1000

# Built-in cross-platform VR game catalog: maps platform-specific package names / Steam AppIDs
# into one canonical game entry so Quest + PICO + PCVR playtimes merge cleanly.
CROSS_PLATFORM_GAMES: list[tuple[str, str, list[str]]] = [
    ("game:vrchat", "VRChat", [
        "com.vrchat.oculus.quest", "com.vrchat.pico", "com.vrchat.vrchat",
        "steam:438100", "vrchat.pcvr", "vrchat",
    ]),
    ("game:beat_saber", "Beat Saber", [
        "com.beatgames.beatsaber", "steam:620980",
    ]),
    ("game:eleven_table_tennis", "Eleven Table Tennis", [
        "quest.eleven.forfunlabs", "com.forfunlabs.eleven", "com.eleven.tabletennis",
        "steam:488310",
    ]),
    ("game:real_vr_fishing", "Real VR Fishing", [
        "com.devsunitedgames.realvrfishing", "com.devsunitedgames.realvrfishingp",
        "steam:1266470",
    ]),
    ("game:fruit_ninja_vr", "Fruit Ninja VR", [
        "com.halfbrick.fruitninjavr", "steam:486780",
    ]),
    ("game:fruit_ninja_vr_2", "Fruit Ninja VR 2", [
        "com.halfbrick.fruitninjavr2", "steam:1575520",
    ]),
    ("game:half_life_alyx", "Half-Life: Alyx", [
        "steam:546560",
    ]),
    ("game:arizona_sunshine_2", "Arizona Sunshine 2", [
        "com.vertigogames.arizonasunshine2", "steam:1540210",
    ]),
    ("game:red_matter_2", "Red Matter 2", [
        "com.verticalrobot.redmatter2", "steam:2081470", "steam:1286880",
    ]),
    ("game:skyrim_vr", "The Elder Scrolls V: Skyrim VR", [
        "steam:611670",
    ]),
    ("game:fallout_4_vr", "Fallout 4 VR", [
        "steam:611660",
    ]),
    ("game:no_mans_sky", "No Man's Sky", [
        "steam:275850",
    ]),
    ("game:subnautica", "Subnautica", [
        "steam:264710",
    ]),
    ("game:the_lab", "The Lab", [
        "steam:450390",
    ]),
    ("game:asgards_wrath_2", "Asgard's Wrath 2", [
        "com.sanzaru.wrath2",
    ]),
    ("game:ac_nexus_vr", "Assassin's Creed Nexus VR", [
        "com.ubisoft.acnexusvr",
    ]),
    ("game:batman_arkham_shadow", "Batman: Arkham Shadow", [
        "com.camouflaj.manta",
    ]),
    ("game:moss_2", "Moss: Book II", [
        "com.polyarc.moss2", "steam:2059670",
    ]),
    ("game:moss", "Moss", [
        "com.polyarc.moss", "steam:846470",
    ]),
    ("game:demeo", "Demeo", [
        "com.resolutiongames.demeo", "steam:1484280",
    ]),
    ("game:angry_birds_vr", "Angry Birds VR: Isle of Pigs", [
        "com.resolutiongames.abvriop", "com.resolutiongames.abvriop.demo", "steam:1001140",
    ]),
    ("game:bodycombat", "Les Mills Bodycombat", [
        "com.odders.shapeit", "com.odders.bodycombat",
    ]),
    ("game:the_wizards", "The Wizards", [
        "com.carbonstudio.thewizards", "steam:586950",
    ]),
    ("game:vacation_simulator", "Vacation Simulator", [
        "com.owlchemylabs.vacationsimulator", "steam:726830",
    ]),
    ("game:job_simulator", "Job Simulator", [
        "com.owlchemylabs.jobsimulator", "steam:448280",
    ]),
    ("game:superhot_vr", "SUPERHOT VR", [
        "com.superhot.superhotvr", "steam:617830",
    ]),
    ("game:pistol_whip", "Pistol Whip", [
        "com.cloudheadgames.pistolwhip", "steam:1079800",
    ]),
    ("game:rec_room", "Rec Room", [
        "com.againstgravity.recroom", "steam:471710",
    ]),
    ("game:pavlov_vr", "Pavlov VR", [
        "com.vankrupt.pavlov", "steam:555160",
    ]),
    ("game:walkabout_mini_golf", "Walkabout Mini Golf", [
        "com.mightycoconut.walkaboutminigolf", "steam:1408230",
    ]),
    ("game:bonelab", "BONELAB", [
        "com.stresslevelzero.bonelab", "steam:1592190",
    ]),
    ("game:blade_and_sorcery", "Blade & Sorcery", [
        "com.warpfrog.bladeandsorcery", "steam:629730",
    ]),
    ("game:i_am_cat", "I Am Cat", [
        "com.newfoldergames.iamcat", "steam:2934990",
    ]),
    ("game:youtube_vr", "YouTube VR", [
        "com.google.android.apps.youtube.vr.oculus", "com.google.android.apps.youtube.vr",
    ]),
    # Streaming clients unified across package variants
    ("stream:virtual_desktop", "Virtual Desktop", [
        "virtualdesktop.android", "com.virtualdesktop.android", "com.guy.virtualdesktop",
    ]),
    ("stream:pico_connect", "PICO 互联", [
        "com.picovr.picostreamassistant", "com.picovr.streamingassistant",
        "com.pvr.streamingassistant", "com.pico.connect", "com.bytedance.pico.connect",
    ]),
    ("stream:steam_link", "Steam Link", [
        "com.valvesoftware.steamlinkvr", "com.valvesoftware.steamlink",
    ]),
    ("stream:meta_quest_link", "Meta Quest Link / Air Link", [
        "com.oculus.xrstreamingclient", "com.oculus.link",
    ]),
    ("stream:meta_remote_desktop", "Meta Remote Desktop", [
        "com.oculus.remotedesktop",
    ]),
    ("stream:alvr", "ALVR", [
        "alvr.client", "alvr.client.stable", "alvr.client.nightly",
    ]),
]

_BUILTIN_PKG_TO_CANONICAL: dict[str, tuple[str, str]] = {}
for _cid, _title, _pkgs in CROSS_PLATFORM_GAMES:
    for _p in _pkgs:
        _BUILTIN_PKG_TO_CANONICAL[_p.lower()] = (_cid, _title)


def normalize_title_key(name: str) -> str:
    cleaned = re.sub(r"[\s\-_:：·•'\"()（）\[\]【】!！?？.,，]+", "", name.strip().lower())
    return cleaned


def resolve_canonical_game(
    package_name: str,
    app_name: str,
    custom_aliases: dict[str, tuple[str, str]] | None = None,
) -> tuple[str, str, bool]:
    """Return (canonical_id, display_name, is_custom_alias)."""
    pkg_low = package_name.strip().lower()
    if custom_aliases and pkg_low in custom_aliases:
        cid, cname = custom_aliases[pkg_low]
        return cid, cname, True
    if pkg_low in _BUILTIN_PKG_TO_CANONICAL:
        cid, cname = _BUILTIN_PKG_TO_CANONICAL[pkg_low]
        return cid, cname, False
    return f"pkg:{pkg_low}", (app_name.strip() or package_name), False


def _game_resolver(aliases: dict[str, tuple[str, str]]):
    """Apply the ranking's title fallback in first-play order, across dates."""
    titles: dict[str, str] = {}
    names: dict[str, str] = {}

    def resolve(pkg: str, app_name: str) -> tuple[str, str, bool]:
        cid, name, custom = resolve_canonical_game(pkg, app_name, aliases)
        title = normalize_title_key(name)
        if len(title) >= 3:
            first = titles.setdefault(title, cid)
            if not custom and cid.startswith("pkg:"):
                cid = first
        return cid, names.setdefault(cid, name), custom

    return resolve


def now_ms() -> int:
    return int(time.time() * 1000)


def parse_tz_offset_minutes(raw: str | None) -> int:
    try:
        return int(raw) if raw is not None else 480  # Default UTC+8 (Asia/Shanghai)
    except ValueError:
        return 480


def _local_time(timestamp_ms: int, tz_offset_minutes: int) -> dt.datetime:
    # Windows fromtimestamp() stops at year 3000, well below the backup limit.
    return dt.datetime(1970, 1, 1) + dt.timedelta(milliseconds=timestamp_ms, minutes=tz_offset_minutes)


def ms_to_local_date(timestamp_ms: int, tz_offset_minutes: int = 480) -> str:
    return _local_time(timestamp_ms, tz_offset_minutes).date().isoformat()


def _requested_year(qs: dict[str, list[str]]) -> int | None:
    if "year" not in qs:
        return None
    if len(qs["year"]) != 1 or not re.fullmatch(r"[0-9]{4}", qs["year"][0]):
        raise ValueError("请提供单个四位年份（YYYY）")
    return int(qs["year"][0])


def _calendar_date(date: str, today: dt.date, annual: bool) -> None:
    earliest = dt.date(FIRST_PROFILE_YEAR, 1, 1) if annual else today - dt.timedelta(days=PROFILE_DAYS - 1)
    try:
        day = dt.date.fromisoformat(date)
        if day.isoformat() != date or not earliest <= day <= today:
            raise ValueError
    except ValueError:
        if annual:
            raise ValueError(f"请选择 {earliest} 至 {today} 的日期（YYYY-MM-DD）") from None
        raise ValueError(f"请选择最近 {PROFILE_DAYS} 天内的日期（YYYY-MM-DD）") from None


def ms_to_local_datetime(timestamp_ms: int, tz_offset_minutes: int = 480) -> str:
    return _local_time(timestamp_ms, tz_offset_minutes).isoformat(sep=" ", timespec="seconds")


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    dk = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, PBKDF2_ITERATIONS)
    return f"pbkdf2_sha256${PBKDF2_ITERATIONS}${salt.hex()}${dk.hex()}"


def verify_password(password: str, stored_hash: str) -> bool:
    try:
        algo, iters_s, salt_hex, dk_hex = stored_hash.split("$", 3)
        if algo != "pbkdf2_sha256":
            return False
        iters = int(iters_s)
        salt = bytes.fromhex(salt_hex)
        expected = bytes.fromhex(dk_hex)
        actual = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, iters)
        return hmac.compare_digest(actual, expected)
    except Exception:
        return False


def hash_token(raw_token: str) -> str:
    return hashlib.sha256(raw_token.encode("utf-8")).hexdigest()


class VRTimeStore:
    """Thread-safe multi-user SQLite store (WAL mode) with account auth, pairing, and game unification."""

    def __init__(self, db_path: str | Path, tz_offset_minutes: int = 480) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self.tz_offset_minutes = tz_offset_minutes
        self._lock = threading.RLock()
        self._init_schema()

    @contextmanager
    def _connect(self):
        conn = sqlite3.connect(str(self.db_path), timeout=30.0, check_same_thread=False)
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA synchronous=NORMAL;")
        conn.execute("PRAGMA foreign_keys=ON;")
        try:
            with conn:
                yield conn
        finally:
            conn.close()

    @staticmethod
    def _table_columns(conn: sqlite3.Connection, table: str) -> set[str]:
        rows = conn.execute(f"PRAGMA table_info({table})").fetchall()
        return {r["name"] for r in rows}

    def _init_schema(self) -> None:
        with self._lock, self._connect() as conn:
            # 1. Account, auth tokens, pairing codes, custom game aliases
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS users (
                    user_id TEXT PRIMARY KEY,
                    username TEXT UNIQUE NOT NULL,
                    email TEXT NOT NULL DEFAULT '',
                    display_name TEXT NOT NULL,
                    password_hash TEXT NOT NULL,
                    created_at_ms INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS auth_tokens (
                    token_hash TEXT PRIMARY KEY,
                    user_id TEXT NOT NULL,
                    client_type TEXT NOT NULL DEFAULT 'web',
                    device_id TEXT NOT NULL DEFAULT '',
                    device_name TEXT NOT NULL DEFAULT '',
                    created_at_ms INTEGER NOT NULL,
                    last_used_at_ms INTEGER NOT NULL,
                    expires_at_ms INTEGER NOT NULL,
                    revoked INTEGER NOT NULL DEFAULT 0
                );
                CREATE INDEX IF NOT EXISTS idx_tokens_user ON auth_tokens(user_id, revoked);

                CREATE TABLE IF NOT EXISTS profile_shares (
                    user_id TEXT PRIMARY KEY REFERENCES users(user_id) ON DELETE CASCADE,
                    token TEXT UNIQUE NOT NULL,
                    display_name TEXT NOT NULL,
                    show_times INTEGER NOT NULL DEFAULT 0,
                    listed INTEGER NOT NULL DEFAULT 0,
                    listed_id TEXT,
                    avatar_png BLOB
                );

                CREATE TABLE IF NOT EXISTS hidden_game_packages (
                    user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
                    package_name TEXT NOT NULL,
                    PRIMARY KEY (user_id, package_name)
                );

                CREATE TABLE IF NOT EXISTS pairing_codes (
                    code TEXT PRIMARY KEY,
                    poll_secret TEXT UNIQUE NOT NULL,
                    device_id TEXT NOT NULL,
                    device_name TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'pending',
                    approved_user_id TEXT NOT NULL DEFAULT '',
                    issued_token TEXT NOT NULL DEFAULT '',
                    created_at_ms INTEGER NOT NULL,
                    expires_at_ms INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS game_aliases (
                    user_id TEXT NOT NULL,
                    package_name TEXT NOT NULL,
                    canonical_id TEXT NOT NULL,
                    display_name TEXT NOT NULL,
                    updated_at_ms INTEGER NOT NULL,
                    PRIMARY KEY (user_id, package_name)
                );

                CREATE TABLE IF NOT EXISTS server_settings (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                );
                """
            )

            # Existing unlisted links stay private to their holders until the owner opts in.
            share_columns = self._table_columns(conn, "profile_shares")
            if "listed" not in share_columns:
                conn.execute("ALTER TABLE profile_shares ADD COLUMN listed INTEGER NOT NULL DEFAULT 0")
            if "listed_id" not in share_columns:
                conn.execute("ALTER TABLE profile_shares ADD COLUMN listed_id TEXT")
            if "avatar_png" not in share_columns:
                conn.execute("ALTER TABLE profile_shares ADD COLUMN avatar_png BLOB")
            conn.execute("CREATE UNIQUE INDEX IF NOT EXISTS idx_shares_listed_id ON profile_shares(listed_id)")
            conn.execute("UPDATE profile_shares SET listed_id = lower(hex(randomblob(16))) "
                         "WHERE listed = 1 AND listed_id IS NULL")

            # Ensure legacy default user exists for v1.1 DB migration and optional VRTIME_SYNC_TOKEN
            conn.execute(
                """
                INSERT OR IGNORE INTO users (user_id, username, email, display_name, password_hash, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (LEGACY_USER_ID, "local-legacy", "", "本地同步空间", "disabled", now_ms()),
            )

            # 2. Migrate v1.1 single-tenant tables -> v1.2 multi-user composite-PK tables if needed
            dev_cols = self._table_columns(conn, "devices")
            if dev_cols and "user_id" not in dev_cols:
                conn.executescript(
                    f"""
                    CREATE TABLE devices_v2 (
                        user_id TEXT NOT NULL,
                        device_id TEXT NOT NULL,
                        device_name TEXT NOT NULL,
                        platform TEXT NOT NULL,
                        app_version TEXT NOT NULL DEFAULT '',
                        last_sync_at_ms INTEGER NOT NULL,
                        created_at_ms INTEGER NOT NULL,
                        PRIMARY KEY (user_id, device_id)
                    );
                    INSERT INTO devices_v2 (user_id, device_id, device_name, platform, app_version, last_sync_at_ms, created_at_ms)
                    SELECT '{LEGACY_USER_ID}', device_id, device_name, platform, app_version, last_sync_at_ms, created_at_ms FROM devices;
                    DROP TABLE devices;
                    ALTER TABLE devices_v2 RENAME TO devices;
                    """
                )

            sess_cols = self._table_columns(conn, "play_sessions")
            if sess_cols and "user_id" not in sess_cols:
                conn.executescript(
                    f"""
                    CREATE TABLE play_sessions_v2 (
                        user_id TEXT NOT NULL,
                        session_id TEXT NOT NULL,
                        device_id TEXT NOT NULL,
                        device_name TEXT NOT NULL DEFAULT '',
                        platform TEXT NOT NULL,
                        package_name TEXT NOT NULL,
                        app_name TEXT NOT NULL,
                        category TEXT NOT NULL,
                        start_time_ms INTEGER NOT NULL,
                        end_time_ms INTEGER NOT NULL,
                        duration_ms INTEGER NOT NULL,
                        local_date TEXT NOT NULL,
                        streaming_client TEXT NOT NULL DEFAULT '',
                        updated_at_ms INTEGER NOT NULL,
                        deleted INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (user_id, session_id)
                    );
                    INSERT INTO play_sessions_v2 (
                        user_id, session_id, device_id, device_name, platform, package_name,
                        app_name, category, start_time_ms, end_time_ms, duration_ms,
                        local_date, streaming_client, updated_at_ms, deleted
                    )
                    SELECT '{LEGACY_USER_ID}', session_id, device_id, device_name, platform, package_name,
                           app_name, category, start_time_ms, end_time_ms, duration_ms,
                           local_date, streaming_client, updated_at_ms, deleted
                    FROM play_sessions;
                    DROP TABLE play_sessions;
                    ALTER TABLE play_sessions_v2 RENAME TO play_sessions;
                    """
                )

            base_cols = self._table_columns(conn, "legacy_baselines")
            if base_cols and "user_id" not in base_cols:
                conn.executescript(
                    f"""
                    CREATE TABLE legacy_baselines_v2 (
                        user_id TEXT NOT NULL,
                        baseline_id TEXT NOT NULL,
                        platform TEXT NOT NULL,
                        package_name TEXT NOT NULL,
                        app_name TEXT NOT NULL,
                        category TEXT NOT NULL,
                        duration_ms INTEGER NOT NULL,
                        source TEXT NOT NULL DEFAULT 'manual',
                        note TEXT NOT NULL DEFAULT '',
                        updated_at_ms INTEGER NOT NULL,
                        deleted INTEGER NOT NULL DEFAULT 0,
                        PRIMARY KEY (user_id, baseline_id)
                    );
                    INSERT INTO legacy_baselines_v2 (
                        user_id, baseline_id, platform, package_name, app_name, category,
                        duration_ms, source, note, updated_at_ms, deleted
                    )
                    SELECT '{LEGACY_USER_ID}', baseline_id, platform, package_name, app_name, category,
                           duration_ms, source, note, updated_at_ms, deleted
                    FROM legacy_baselines;
                    DROP TABLE legacy_baselines;
                    ALTER TABLE legacy_baselines_v2 RENAME TO legacy_baselines;
                    """
                )

            # 3. Create fresh v1.2 tables & indexes if not existing
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS devices (
                    user_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    device_name TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    app_version TEXT NOT NULL DEFAULT '',
                    last_sync_at_ms INTEGER NOT NULL,
                    created_at_ms INTEGER NOT NULL,
                    PRIMARY KEY (user_id, device_id)
                );

                CREATE TABLE IF NOT EXISTS play_sessions (
                    user_id TEXT NOT NULL,
                    session_id TEXT NOT NULL,
                    device_id TEXT NOT NULL,
                    device_name TEXT NOT NULL DEFAULT '',
                    platform TEXT NOT NULL,
                    package_name TEXT NOT NULL,
                    app_name TEXT NOT NULL,
                    category TEXT NOT NULL,
                    start_time_ms INTEGER NOT NULL,
                    end_time_ms INTEGER NOT NULL,
                    duration_ms INTEGER NOT NULL,
                    local_date TEXT NOT NULL,
                    streaming_client TEXT NOT NULL DEFAULT '',
                    updated_at_ms INTEGER NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (user_id, session_id)
                );

                CREATE TABLE IF NOT EXISTS legacy_baselines (
                    user_id TEXT NOT NULL,
                    baseline_id TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    package_name TEXT NOT NULL,
                    app_name TEXT NOT NULL,
                    category TEXT NOT NULL,
                    duration_ms INTEGER NOT NULL,
                    source TEXT NOT NULL DEFAULT 'manual',
                    note TEXT NOT NULL DEFAULT '',
                    updated_at_ms INTEGER NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (user_id, baseline_id)
                );

                CREATE INDEX IF NOT EXISTS idx_sessions_user_date
                    ON play_sessions(user_id, local_date, deleted);
                CREATE INDEX IF NOT EXISTS idx_sessions_user_pkg
                    ON play_sessions(user_id, package_name, deleted);
                CREATE INDEX IF NOT EXISTS idx_sessions_user_updated
                    ON play_sessions(user_id, updated_at_ms);
                CREATE INDEX IF NOT EXISTS idx_sessions_user_device
                    ON play_sessions(user_id, device_id, updated_at_ms);
                CREATE INDEX IF NOT EXISTS idx_baselines_user_pkg
                    ON legacy_baselines(user_id, package_name, deleted);
                CREATE INDEX IF NOT EXISTS idx_baselines_user_updated
                    ON legacy_baselines(user_id, updated_at_ms);
                """
            )

            # v2 is additive so pre-sync backups and v1.1 migrations use the same code path.
            conn.execute("BEGIN IMMEDIATE")
            conn.execute("""
                CREATE TABLE IF NOT EXISTS sync_clock (
                    user_id TEXT PRIMARY KEY,
                    revision INTEGER NOT NULL,
                    last_ms INTEGER NOT NULL
                )
            """)
            for table in ("play_sessions", "legacy_baselines", "game_aliases"):
                cols = self._table_columns(conn, table)
                if "revision" not in cols:
                    # Existing rows all belong to revision 1, visible on the first full pull.
                    conn.execute(f"ALTER TABLE {table} ADD COLUMN revision INTEGER NOT NULL DEFAULT 1")
                    conn.execute(f"""
                        INSERT INTO sync_clock (user_id, revision, last_ms)
                        SELECT user_id, 1, MAX(updated_at_ms) FROM {table} GROUP BY user_id
                        ON CONFLICT(user_id) DO UPDATE SET last_ms = MAX(last_ms, excluded.last_ms)
                    """)
                if "deleted" not in cols:
                    conn.execute(f"ALTER TABLE {table} ADD COLUMN deleted INTEGER NOT NULL DEFAULT 0")
                conn.execute(
                    f"CREATE INDEX IF NOT EXISTS idx_{table}_revision ON {table}(user_id, revision)"
                )
            migrate_pcvr = "source_duration_ms" not in self._table_columns(conn, "play_sessions")
            if migrate_pcvr:
                conn.execute("ALTER TABLE play_sessions ADD COLUMN source_duration_ms INTEGER NOT NULL DEFAULT 0")
            baseline_cols = self._table_columns(conn, "legacy_baselines")
            for col in ("cumulative_ms", "covered_from_ms", "covered_until_ms"):
                if col not in baseline_cols:
                    conn.execute(f"ALTER TABLE legacy_baselines ADD COLUMN {col} INTEGER NOT NULL DEFAULT 0")
            if migrate_pcvr:
                # Old logs can have rotated away before the first post-upgrade scan.
                # Reconcile imported estimates once, retaining their source durations.
                packages: dict[str, list[str]] = {}
                for row in conn.execute(
                    "SELECT DISTINCT user_id, package_name FROM play_sessions "
                    "WHERE platform = 'pcvr' AND deleted = 0 "
                    "AND (session_id GLOB 'pc-vrchat:*' OR session_id GLOB 'srum:*')"
                ):
                    packages.setdefault(row["user_id"], []).append(row["package_name"])
                for uid, names in packages.items():
                    revision, last_ms = self._clock(conn, uid)
                    stamp = max(now_ms(), last_ms + 1)
                    before = conn.total_changes
                    for name in names:
                        self._reconcile_pcvr(conn, uid, name, revision + 1, stamp)
                    self._reconcile_pcvr_transports(conn, uid, revision + 1, stamp)
                    if conn.total_changes != before:
                        self._save_clock(conn, uid, revision + 1, stamp)

    @staticmethod
    def _clock(conn: sqlite3.Connection, user_id: str) -> tuple[int, int]:
        row = conn.execute(
            "SELECT revision, last_ms FROM sync_clock WHERE user_id = ?", (user_id,)
        ).fetchone()
        return (row["revision"], row["last_ms"]) if row is not None else (0, 0)

    @staticmethod
    def _save_clock(conn: sqlite3.Connection, user_id: str, revision: int, stamp: int) -> None:
        conn.execute(
            "INSERT INTO sync_clock (user_id, revision, last_ms) VALUES (?, ?, ?) "
            "ON CONFLICT(user_id) DO UPDATE SET revision = excluded.revision, last_ms = excluded.last_ms",
            (user_id, revision, stamp),
        )

    @classmethod
    def _begin_changes(cls, conn: sqlite3.Connection, user_id: str) -> tuple[int, int]:
        # One atomic write batch = one revision, including any derived Steam adjustments.
        conn.execute("BEGIN IMMEDIATE")
        revision, last_ms = cls._clock(conn, user_id)
        return revision + 1, max(now_ms(), last_ms + 1)

    # ------------------------------------------------------------------
    # Account & Auth Methods
    # ------------------------------------------------------------------
    def _issue_token(
        self,
        conn: sqlite3.Connection,
        user_id: str,
        client_type: str = "web",
        device_id: str = "",
        device_name: str = "",
    ) -> str:
        raw_token = "vrt_" + secrets.token_urlsafe(32)
        t_hash = hash_token(raw_token)
        ts = now_ms()
        ttl = HEADSET_TOKEN_TTL_MS if client_type in {"headset", "cli"} else WEB_TOKEN_TTL_MS
        conn.execute(
            """
            INSERT INTO auth_tokens (
                token_hash, user_id, client_type, device_id, device_name,
                created_at_ms, last_used_at_ms, expires_at_ms, revoked
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)
            """,
            (t_hash, user_id, client_type, device_id[:80], device_name[:80], ts, ts, ts + ttl),
        )
        return raw_token

    @staticmethod
    def _row_to_user(row: sqlite3.Row, is_legacy: bool = False) -> dict[str, Any]:
        return {
            "userId": row["user_id"],
            "username": row["username"],
            "email": row["email"],
            "displayName": row["display_name"],
            "createdAtMs": row["created_at_ms"],
            "isLegacy": is_legacy,
        }

    def register_user(
        self,
        username: str,
        password: str,
        email: str = "",
        display_name: str = "",
        client_type: str = "web",
        device_id: str = "",
        device_name: str = "",
    ) -> dict[str, Any]:
        clean_user = username.strip().lower()
        clean_email = email.strip().lower()
        clean_display = display_name.strip() or username.strip()

        if len(clean_user) < 2 or len(clean_user) > 48:
            raise ValueError("用户名长度需在 2~48 个字符之间")
        if not re.match(r"^[a-z0-9._@\-]+$", clean_user):
            raise ValueError("用户名仅支持字母、数字及 . _ - @")
        if clean_user in {"local-demo", "local-legacy"}:
            raise ValueError("该用户名为系统保留名称")
        if clean_email and ("@" not in clean_email or len(clean_email) > 120):
            raise ValueError("邮箱格式不正确")
        if len(password) < 6 or len(password) > 128:
            raise ValueError("密码长度至少为 6 位")

        user_id = str(uuid.uuid4())
        ts = now_ms()
        pw_hash = hash_password(password)

        with self._lock, self._connect() as conn:
            exists = conn.execute(
                "SELECT 1 FROM users WHERE username = ? OR (? != '' AND email = ?)",
                (clean_user, clean_email, clean_email),
            ).fetchone()
            if exists:
                raise ValueError("该用户名或邮箱已被注册")

            conn.execute(
                """
                INSERT INTO users (user_id, username, email, display_name, password_hash, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (user_id, clean_user, clean_email, clean_display[:48], pw_hash, ts),
            )
            token = self._issue_token(conn, user_id, client_type, device_id, device_name)
            row = conn.execute("SELECT * FROM users WHERE user_id = ?", (user_id,)).fetchone()

        return {"token": token, "user": self._row_to_user(row)}

    def login_user(
        self,
        account: str,
        password: str,
        client_type: str = "web",
        device_id: str = "",
        device_name: str = "",
    ) -> dict[str, Any]:
        clean = account.strip().lower()
        if not clean or not password:
            raise ValueError("请输入账号与密码")

        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT * FROM users WHERE username = ? OR (? != '' AND email = ?)",
                (clean, clean, clean),
            ).fetchone()
            if not row or row["user_id"] == LEGACY_USER_ID or not verify_password(password, row["password_hash"]):
                raise ValueError("账号或密码错误")

            token = self._issue_token(conn, row["user_id"], client_type, device_id, device_name)
            return {"token": token, "user": self._row_to_user(row)}

    def authenticate_token(self, raw_token: str) -> dict[str, Any] | None:
        if not raw_token:
            return None
        t_hash = hash_token(raw_token)
        ts = now_ms()
        with self._lock, self._connect() as conn:
            row = conn.execute(
                """
                SELECT u.* FROM auth_tokens t
                JOIN users u ON u.user_id = t.user_id
                WHERE t.token_hash = ? AND t.revoked = 0 AND t.expires_at_ms > ?
                """,
                (t_hash, ts),
            ).fetchone()
            if not row:
                return None
            conn.execute("UPDATE auth_tokens SET last_used_at_ms = ? WHERE token_hash = ?", (ts, t_hash))
            return self._row_to_user(row, is_legacy=(row["user_id"] == LEGACY_USER_ID))

    def get_legacy_user(self) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM users WHERE user_id = ?", (LEGACY_USER_ID,)).fetchone()
            return self._row_to_user(row, is_legacy=True)

    def revoke_token(self, raw_token: str) -> None:
        if not raw_token:
            return
        t_hash = hash_token(raw_token)
        with self._lock, self._connect() as conn:
            conn.execute("UPDATE auth_tokens SET revoked = 1 WHERE token_hash = ?", (t_hash,))

    # A share link can only select a public projection. It is never a login token.
    def get_share(self, user_id: str) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            return self._share_settings(conn, user_id)

    @staticmethod
    def _share_settings(conn: sqlite3.Connection, user_id: str) -> dict[str, Any]:
        row = conn.execute(
            "SELECT token, display_name, show_times, listed, avatar_png IS NOT NULL AS has_avatar "
            "FROM profile_shares WHERE user_id = ?", (user_id,),
        ).fetchone()
        if not row:
            return {"enabled": False}
        settings = {"enabled": True, "token": row["token"], "displayName": row["display_name"],
                    "showTimes": bool(row["show_times"])}
        if row["listed"]:
            settings["listed"] = True
        if row["has_avatar"]:
            settings["hasAvatar"] = True
        return settings

    def set_share(self, user_id: str, settings: dict[str, Any]) -> dict[str, Any]:
        name = settings.get("displayName")
        show_times = settings.get("showTimes", False)
        rotate = settings.get("rotate", False)
        listed = settings.get("listed")
        if "listed" in settings and not isinstance(listed, bool):
            raise ValueError("listed 需为布尔值")
        if not isinstance(name, str) or not 1 <= len(name.strip()) <= 32 or not name.strip().isprintable():
            raise ValueError("公开昵称需为 1–32 个可显示字符")
        if not isinstance(show_times, bool) or not isinstance(rotate, bool):
            raise ValueError("showTimes 和 rotate 需为布尔值")
        pixels = settings.get("avatarPixels")
        avatar = avatar_png(pixels) if pixels is not None else None
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO profile_shares (user_id, token, display_name, show_times, listed)
                VALUES (?, ?, ?, ?, COALESCE(?, 0))
                ON CONFLICT(user_id) DO UPDATE SET
                    token = CASE WHEN ? THEN excluded.token ELSE profile_shares.token END,
                    listed = COALESCE(?, profile_shares.listed),
                    display_name = excluded.display_name, show_times = excluded.show_times
                """,
                (user_id, secrets.token_urlsafe(24), name.strip(), show_times, listed, rotate, listed),
            )
            # A saved leaderboard URL must stop working on opt-out, even after rejoining.
            conn.execute(
                """UPDATE profile_shares SET listed_id = CASE
                       WHEN listed = 0 THEN NULL
                       WHEN ? OR listed_id IS NULL THEN lower(hex(randomblob(16)))
                       ELSE listed_id END,
                       avatar_png = CASE WHEN ? THEN ? ELSE avatar_png END
                   WHERE user_id = ?""",
                (rotate, "avatarPixels" in settings, avatar, user_id),
            )
            return self._share_settings(conn, user_id)

    def leaderboard(self, game_id: str | None = None) -> dict[str, Any] | None:
        with self._lock:
            with self._connect() as conn:
                participants = conn.execute(
                    "SELECT user_id, display_name, listed_id, avatar_png IS NOT NULL "
                    "FROM profile_shares WHERE listed = 1 AND user_id <> ?",
                    (LEGACY_USER_ID,),
                ).fetchall()
            return build_leaderboard(self, participants, game_id)

    def revoke_share(self, user_id: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute("DELETE FROM profile_shares WHERE user_id = ?", (user_id,))

    def hide_package(self, user_id: str, package_name: str) -> None:
        """Reserve a private package before its first import."""
        if (not isinstance(package_name, str) or not package_name.strip()
                or not package_name.isprintable() or len(package_name) > 255):
            raise ValueError("包名需为 1–255 个可显示字符")
        with self._lock, self._connect() as conn:
            conn.execute("INSERT OR IGNORE INTO hidden_game_packages VALUES (?, ?)",
                         (user_id, package_name.strip().lower()))

    @staticmethod
    def _hidden_packages(conn: sqlite3.Connection, user_id: str) -> set[str]:
        return {row[0] for row in conn.execute(
            "SELECT package_name FROM hidden_game_packages WHERE user_id = ?", (user_id,)
        )}

    @staticmethod
    def _expand_hidden(hidden, groups) -> set[str]:
        # One package may have several historical titles. Treat overlapping
        # groups as private together, including new ports of a hidden game.
        covered = hidden.copy()
        groups = list(groups)
        while True:
            before = len(covered)
            for packages in groups:
                if not covered.isdisjoint(packages):
                    covered.update(packages)
            if len(covered) == before:
                return covered

    def share_visibility(self, user_id: str, change: dict[str, Any] | None = None) -> dict[str, Any]:
        """Persist the source packages so renames, alias splits and link changes cannot unhide them."""
        with self._lock, self._connect() as conn:
            today = ms_to_local_date(now_ms(), self.tz_offset_minutes)
            apps = self._rank_apps(*self._stats_data(user_id, public_until=today))
            apps.sort(key=lambda a: (a["sessionCount"] > 0, a["lastDate"]), reverse=True)
            groups = {self._profile_game_id(user_id, a["canonicalId"]): {p.lower() for p in a["packages"]}
                      for a in apps}
            result = {}
            if change is not None and "packageName" in change:
                if change.get("hidden") is not True or "gameId" in change:
                    raise ValueError("按包名设置时只能预先隐藏游戏")
                self.hide_package(user_id, change["packageName"])
                result["hidden"] = True
            elif change is not None:
                game_id, hidden = change.get("gameId"), change.get("hidden")
                if not isinstance(hidden, bool) or not isinstance(game_id, str) or game_id not in groups:
                    raise ValueError("请选择本账号的游戏并提供布尔值 hidden")
                packages = self._expand_hidden(groups[game_id], groups.values())
                statement = ("INSERT OR IGNORE INTO hidden_game_packages VALUES (?, ?)" if hidden else
                             "DELETE FROM hidden_game_packages WHERE user_id = ? AND package_name = ?")
                conn.executemany(statement, [(user_id, pkg) for pkg in packages])
            private = self._expand_hidden(self._hidden_packages(conn, user_id), groups.values())
            result["games"] = [
                {"gameId": gid, "appName": app["appName"], "hidden": not private.isdisjoint(groups[gid])}
                for gid, app in zip(groups, apps)
            ]
            return result

    @classmethod
    def _private_groups(cls, hidden, aliases, identities, baselines) -> set[str]:
        # Resolve identities in the same order as _rank_apps, before computing
        # any shared totals, dates or game names.
        resolve = _game_resolver(aliases)
        groups: dict[str, set[str]] = {}
        for package, name in chain(identities, ((b["packageName"], b["appName"]) for b in baselines)):
            cid, _, _ = resolve(package, name)
            groups.setdefault(cid, set()).add(package.lower())
        return cls._expand_hidden(hidden, groups.values())

    def _lookup_share(self, token: str, *, include_avatar: bool = False) -> sqlite3.Row | None:
        with self._lock, self._connect() as conn:
            return conn.execute(
                "SELECT user_id, display_name, show_times, avatar_png IS NOT NULL AS has_avatar, "
                "CASE WHEN ? THEN avatar_png END AS avatar_png "
                "FROM profile_shares WHERE token = ? OR (listed = 1 AND listed_id = ? AND user_id <> ?)",
                (include_avatar, token, token, LEGACY_USER_ID),
            ).fetchone()

    def has_share(self, token: str) -> bool:
        return self._lookup_share(token) is not None

    def get_public_avatar(self, token: str) -> bytes | None:
        row = self._lookup_share(token, include_avatar=True)
        return row["avatar_png"] if row else None

    def get_public_profile(
        self, token: str, date: str | None = None, year: int | None = None,
    ) -> dict[str, Any] | None:
        with self._lock:
            row = self._lookup_share(token)
            if not row:
                return None
            profile = self.get_profile(row["user_id"], row["display_name"], bool(row["show_times"]), date,
                                       public=True, year=year)
            if date is None and row["has_avatar"]:
                profile["hasAvatar"] = True
            return profile

    # ------------------------------------------------------------------
    # Custom Cross-Platform Game Aliases (per user)
    # ------------------------------------------------------------------
    @staticmethod
    def _row_to_alias(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "packageName": row["package_name"],
            "canonicalId": row["canonical_id"],
            "displayName": row["display_name"],
            "updatedAtMs": row["updated_at_ms"],
            "revision": row["revision"],
            "deleted": bool(row["deleted"]),
        }

    def list_aliases(self, user_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? AND deleted = 0 ORDER BY updated_at_ms DESC",
                (user_id,),
            ).fetchall()
        return [self._row_to_alias(row) for row in rows]

    def _get_alias_map(self, conn: sqlite3.Connection, user_id: str) -> dict[str, tuple[str, str]]:
        rows = conn.execute(
            "SELECT package_name, canonical_id, display_name FROM game_aliases "
            "WHERE user_id = ? AND deleted = 0",
            (user_id,),
        ).fetchall()
        return {r["package_name"].lower(): (r["canonical_id"], r["display_name"]) for r in rows}

    def get_setting(self, key: str, default: str = "") -> str:
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT value FROM server_settings WHERE key = ?", (key,)).fetchone()
            return str(row["value"]) if row else default

    def set_setting(self, key: str, value: str) -> None:
        with self._lock, self._connect() as conn:
            conn.execute(
                "INSERT INTO server_settings (key, value) VALUES (?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (key, value),
            )

    def resolve_auto_pcvr_user(self) -> dict[str, str] | None:
        # Older versions auto-bound on login. Only honor the new explicit binding.
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT u.user_id, u.username, u.display_name FROM users u "
                "JOIN server_settings s ON s.value = u.user_id "
                "WHERE s.key = 'pcvr_bound_user_id' AND u.user_id != ?",
                (LEGACY_USER_ID,),
            ).fetchone()
        if not row:
            return None
        return {"userId": row["user_id"], "username": row["username"], "displayName": row["display_name"]}

    @staticmethod
    def _save_alias(
        conn: sqlite3.Connection, user_id: str, pkg: str, cid: str, name: str,
        revision: int, stamp: int, deleted: bool = False,
    ) -> None:
        conn.execute(
            """
            INSERT INTO game_aliases (
                user_id, package_name, canonical_id, display_name, revision, updated_at_ms, deleted
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(user_id, package_name) DO UPDATE SET
                canonical_id = excluded.canonical_id, display_name = excluded.display_name,
                revision = excluded.revision, updated_at_ms = excluded.updated_at_ms, deleted = excluded.deleted
            """,
            (user_id, pkg, cid, name, revision, stamp, int(deleted)),
        )

    def upsert_aliases(self, user_id: str, items: list[dict[str, Any]]) -> int:
        count = 0
        with self._lock, self._connect() as conn:
            revision, stamp = self._begin_changes(conn, user_id)
            for item in items:
                if not isinstance(item, dict):
                    continue
                pkg = str(item.get("packageName") or "").strip().lower()
                cid = str(item.get("canonicalId") or "").strip()
                name = str(item.get("displayName") or "").strip()[:120]
                if pkg and cid and name:
                    self._save_alias(conn, user_id, pkg, cid, name, revision, stamp)
                    count += 1
            if count:
                self._save_clock(conn, user_id, revision, stamp)
        return count

    def delete_alias(self, user_id: str, package_name: str) -> int:
        pkg = package_name.strip().lower()
        if not pkg:
            return 0
        with self._lock, self._connect() as conn:
            revision, stamp = self._begin_changes(conn, user_id)
            cur = conn.execute(
                "UPDATE game_aliases SET deleted = 1, updated_at_ms = ?, revision = ? "
                "WHERE user_id = ? AND package_name = ? AND deleted = 0",
                (stamp, revision, user_id, pkg),
            )
            if cur.rowcount:
                self._save_clock(conn, user_id, revision, stamp)
            return cur.rowcount

    @staticmethod
    def _pcvr_transport(package_name: str) -> bool:
        # Windows SRUM produces Steam app IDs for games and package names for
        # streaming clients. SteamVR itself is also a transport, not a game.
        return package_name == "steam:250820" or not package_name.startswith("steam:")

    @staticmethod
    def _set_fallback_duration(
        conn: sqlite3.Connection, user_id: str, row: sqlite3.Row,
        intervals: list[tuple[int, int]], revision: int, stamp: int,
    ) -> None:
        duration = row["source_duration_ms"] or row["duration_ms"]
        active = min(duration, sum(hi - lo for lo, hi in intervals))
        if active != row["duration_ms"]:
            conn.execute(
                "UPDATE play_sessions SET duration_ms = ?, source_duration_ms = ?, deleted = ?, "
                "revision = ?, updated_at_ms = ? WHERE user_id = ? AND session_id = ?",
                (active, duration if active < duration else 0, int(active == 0),
                 revision, stamp, user_id, row["session_id"]),
            )

    @classmethod
    def _reconcile_pcvr_transports(
        cls, conn: sqlite3.Connection, user_id: str, revision: int, stamp: int,
    ) -> None:
        # A connector can be imported separately from its games. Count the union of
        # uncovered time only, even if both SteamVR and a headset client were logged.
        transports = [
            row for row in conn.execute(
                "SELECT * FROM play_sessions WHERE user_id = ? AND platform = 'pcvr' "
                "AND session_id GLOB 'srum:*' AND (deleted = 0 OR source_duration_ms > 0) "
                "ORDER BY start_time_ms, end_time_ms DESC, session_id", (user_id,),
            ) if cls._pcvr_transport(row["package_name"])
        ]
        if not transports:
            return
        covered: list[tuple[int, int]] = []
        for row in conn.execute(
            "SELECT session_id, package_name, start_time_ms, end_time_ms FROM play_sessions "
            "WHERE user_id = ? AND platform = 'pcvr' AND deleted = 0 "
            "AND end_time_ms > ? AND start_time_ms < ? ORDER BY start_time_ms",
            (user_id, transports[0]["start_time_ms"], max(row["end_time_ms"] for row in transports)),
        ):
            if row["session_id"].startswith("srum:") and cls._pcvr_transport(row["package_name"]):
                continue
            cls._claim_interval(covered, row["start_time_ms"], row["end_time_ms"])
        for row in transports:
            intervals = cls._claim_interval(covered, row["start_time_ms"], row["end_time_ms"])
            cls._set_fallback_duration(conn, user_id, row, intervals, revision, stamp)

    @staticmethod
    def _reconcile_pcvr(
        conn: sqlite3.Connection, user_id: str, package_name: str, revision: int, stamp: int,
    ) -> None:
        # SteamVR is authoritative. Prefer VRChat logs over SRUM estimates regardless
        # of import order. Source durations let a later correction restore a hidden
        # fallback without reviving an explicitly deleted row.
        snapshots = conn.execute(
            "SELECT * FROM legacy_baselines WHERE user_id = ? AND package_name = ? "
            "AND source = 'steam_import' AND cumulative_ms > 0",
            (user_id, package_name),
        ).fetchall()
        remaining = {b["baseline_id"]: b["cumulative_ms"] for b in snapshots}
        rows = conn.execute(
            """
            SELECT session_id, start_time_ms, end_time_ms, duration_ms, source_duration_ms,
                   CASE WHEN session_id LIKE 'steamvr:%' THEN 0
                        WHEN session_id LIKE 'pc-vrchat:%' THEN 1
                        WHEN session_id LIKE 'srum:%' THEN 2 ELSE -1 END AS priority
            FROM play_sessions
            WHERE user_id = ? AND package_name = ? AND platform = 'pcvr'
              AND (deleted = 0 OR source_duration_ms > 0)
            ORDER BY priority, start_time_ms, end_time_ms DESC, session_id
            """,
            (user_id, package_name),
        ).fetchall()
        covered: list[tuple[int, int]] = []
        for row in rows:
            start, end = row["start_time_ms"], row["end_time_ms"]
            if end <= start or (row["priority"] == 2 and VRTimeStore._pcvr_transport(package_name)):
                continue
            duration = row["source_duration_ms"] or row["duration_ms"]
            intervals = [(start, end)]
            if row["priority"] >= 0:
                intervals = VRTimeStore._claim_interval(covered, start, end)
            if row["priority"] > 0:
                VRTimeStore._set_fallback_duration(conn, user_id, row, intervals, revision, stamp)
            else:
                # Keep exact active time (excluding standby) and unrelated imports intact.
                intervals = [(start, end)]
            for b in snapshots:
                overlap = sum(
                    max(0, min(hi, b["covered_until_ms"]) - max(lo, b["covered_from_ms"]))
                    for lo, hi in intervals
                )
                remaining[b["baseline_id"]] -= min(duration, overlap)

        # A zero remainder keeps its snapshot. User deletions clear the snapshot.
        for b in snapshots:
            amount = max(0, remaining[b["baseline_id"]])
            if amount != b["duration_ms"] or bool(b["deleted"]) != (amount == 0):
                conn.execute(
                    "UPDATE legacy_baselines SET duration_ms = ?, deleted = ?, revision = ?, updated_at_ms = ? "
                    "WHERE user_id = ? AND baseline_id = ?",
                    (amount, int(amount == 0), revision, stamp, user_id, b["baseline_id"]),
                )

    @staticmethod
    def _claim_interval(
        covered: list[tuple[int, int]], start: int, end: int,
    ) -> list[tuple[int, int]]:
        """Add to a sorted, disjoint interval union and return only previously uncovered portions."""
        left = bisect_left(covered, (start,))
        if left and covered[left - 1][1] >= start:
            left -= 1
        right = left
        cursor = start
        fresh = []
        while right < len(covered) and covered[right][0] <= end:
            lo, hi = covered[right]
            if cursor < lo:
                fresh.append((cursor, lo))
            cursor = max(cursor, hi)
            right += 1
        if cursor < end:
            fresh.append((cursor, end))
        if left < right:
            start = min(start, covered[left][0])
            end = max(end, covered[right - 1][1])
        covered[left:right] = [(start, end)]
        return fresh

    @staticmethod
    def _millis(value: Any) -> int:
        # Leave room for timezone conversion before the end of year 9999.
        if isinstance(value, str) and re.fullmatch(r"[0-9]+", value.strip()):
            value = int(value)
        if type(value) is not int or not 0 <= value < 253402214400000:
            raise ValueError("Invalid timestamp or duration")
        return value

    @staticmethod
    def _conflicts(row: sqlite3.Row | None, item: dict[str, Any], versioned: bool) -> bool:
        if versioned:
            expected = item.get("revision", 0)
            if type(expected) is not int or expected < 0:
                raise ValueError("Invalid revision")
            return expected != (row["revision"] if row else 0)
        # Old clients send cached rows on login. Never let these restore a tombstone.
        return bool(row and row["deleted"])

    def _save_session(
        self, conn: sqlite3.Connection, user_id: str, item: dict[str, Any],
        device: dict[str, str], versioned: bool, revision: int, stamp: int, affected: set[str],
    ) -> str:
        sid = str(item.get("sessionId") or "").strip()
        if not sid:
            return "rejected"
        old = conn.execute(
            "SELECT * FROM play_sessions WHERE user_id = ? AND session_id = ?", (user_id, sid)
        ).fetchone()
        if self._conflicts(old, item, versioned):
            if versioned or not old["source_duration_ms"]:
                return "conflicts"

        deleted = bool(item.get("deleted"))
        if old and deleted:
            conn.execute(
                "UPDATE play_sessions SET deleted = 1, source_duration_ms = 0, revision = ?, updated_at_ms = ? "
                "WHERE user_id = ? AND session_id = ?", (revision, stamp, user_id, sid),
            )
            if old["platform"] == "pcvr":
                affected.add(old["package_name"])
            return "accepted"

        pkg = str(item.get("packageName") or "").strip()
        start = self._millis(item.get("startTimeMs"))
        end = self._millis(item.get("endTimeMs", 0))
        duration = self._millis(item.get("durationMs", max(0, end - start)))
        if not pkg or start <= 0 or duration <= 0:
            return "rejected"
        end = self._millis(max(end, start + duration))

        device_id = str(item.get("deviceId") or device["deviceId"]).strip()
        device_name = str(item.get("deviceName") or device["deviceName"]).strip()[:80]
        platform = self._platform(item, device["platform"])
        # Old clients resend their entire cache. Daily totals can now be residuals,
        # so a larger value from an old scan is not necessarily a longer session.
        # Only live PCVR uploads may correct active time down (e.g. standby).
        if old and not versioned:
            if (old["package_name"] != pkg or old["platform"] != platform
                    or sid.startswith("daily-agg:")):
                return "conflicts"
            live_pc = device["platform"] == platform == "pcvr"
            same_device = old["device_id"] == device_id == device["deviceId"]
            if not live_pc and (not same_device or duration <= old["duration_ms"]):
                return "conflicts"
        name = str(item.get("appName") or pkg).strip()[:120]
        category = self._category(item)
        local_date = str(item.get("localDate") or "").strip()
        if len(local_date) != 10:
            local_date = ms_to_local_date(start, self.tz_offset_minutes)
        else:
            local_date = dt.date.fromisoformat(local_date).isoformat()
        streaming_client = str(item.get("streamingClient") or "").strip()[:80]
        conn.execute(
            """
            INSERT INTO play_sessions (
                user_id, session_id, device_id, device_name, platform, package_name,
                app_name, category, start_time_ms, end_time_ms, duration_ms,
                local_date, streaming_client, updated_at_ms, deleted, revision
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(user_id, session_id) DO UPDATE SET
                device_id = excluded.device_id, device_name = excluded.device_name,
                platform = excluded.platform, package_name = excluded.package_name,
                app_name = excluded.app_name, category = excluded.category,
                start_time_ms = excluded.start_time_ms, end_time_ms = excluded.end_time_ms,
                duration_ms = excluded.duration_ms, local_date = excluded.local_date,
                source_duration_ms = 0,
                streaming_client = excluded.streaming_client, updated_at_ms = excluded.updated_at_ms,
                deleted = excluded.deleted, revision = excluded.revision
            """,
            (
                user_id, sid, device_id, device_name, platform, pkg, name, category,
                start, end, duration, local_date, streaming_client, stamp, int(deleted), revision,
            ),
        )
        if platform == "pcvr":
            affected.add(pkg)
        if old and old["platform"] == "pcvr":
            affected.add(old["package_name"])
        return "accepted"

    def _save_baseline(
        self, conn: sqlite3.Connection, user_id: str, item: dict[str, Any],
        platform: str, versioned: bool, revision: int, stamp: int, affected: set[str],
    ) -> str:
        bid = str(item.get("baselineId") or "").strip()
        if not bid:
            return "rejected"
        old = conn.execute(
            "SELECT * FROM legacy_baselines WHERE user_id = ? AND baseline_id = ?", (user_id, bid)
        ).fetchone()
        deleted = bool(item.get("deleted"))
        pkg = str(item.get("packageName") or "").strip()
        source = str(item.get("source") or "manual").strip()[:48]
        cumulative = self._millis(item.get("cumulativeMs", 0))
        covered_from = self._millis(item.get("coveredFromMs", 0))
        covered_until = self._millis(item.get("coveredUntilMs", 0))
        steam_snapshot = source == "steam_import" and cumulative > 0 and not deleted
        if versioned:
            if self._conflicts(old, item, True):
                return "conflicts"
        elif old:
            # Without a base revision only a Steam snapshot is authoritative. A fully
            # covered snapshot can be refreshed, but an explicit deletion is final for v1.
            if (not steam_snapshot or old["source"] != "steam_import" or old["package_name"] != pkg
                    or (old["deleted"] and not old["cumulative_ms"])):
                return "conflicts"
        if old and deleted:
            # A consumed headset balance can grow again. Keep a positive original amount
            # only for explicit dismissals, so later OS scans will respect them.
            retired = versioned and old["source"] == "headset_usage_stats" and item.get("durationMs") == 0
            amount = 0 if retired else old["duration_ms"]
            conn.execute(
                "UPDATE legacy_baselines SET deleted = 1, duration_ms = ?, cumulative_ms = 0, covered_from_ms = 0, "
                "covered_until_ms = 0, revision = ?, updated_at_ms = ? "
                "WHERE user_id = ? AND baseline_id = ?", (amount, revision, stamp, user_id, bid),
            )
            return "acceptedBaselines"

        duration = self._millis(item.get("durationMs", 0))
        if not pkg or (not duration and not steam_snapshot and not deleted):
            return "rejected"
        if deleted:
            cumulative = covered_from = covered_until = 0
        if cumulative and (covered_until <= covered_from or duration > cumulative):
            return "rejected"
        if steam_snapshot and old and old["cumulative_ms"]:
            if (covered_until, cumulative) < (old["covered_until_ms"], old["cumulative_ms"]):
                return "conflicts"
        platform = self._platform(item, platform)
        name = str(item.get("appName") or pkg).strip()[:120]
        note = str(item.get("note") or "").strip()[:200]
        conn.execute(
            """
            INSERT INTO legacy_baselines (
                user_id, baseline_id, platform, package_name, app_name, category,
                duration_ms, source, note, updated_at_ms, deleted, revision,
                cumulative_ms, covered_from_ms, covered_until_ms
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(user_id, baseline_id) DO UPDATE SET
                platform = excluded.platform, package_name = excluded.package_name,
                app_name = excluded.app_name, category = excluded.category,
                duration_ms = excluded.duration_ms, source = excluded.source, note = excluded.note,
                updated_at_ms = excluded.updated_at_ms, deleted = excluded.deleted,
                revision = excluded.revision, cumulative_ms = excluded.cumulative_ms,
                covered_from_ms = excluded.covered_from_ms, covered_until_ms = excluded.covered_until_ms
            """,
            (
                user_id, bid, platform, pkg, name, self._category(item), duration, source, note,
                stamp, int(deleted or not duration), revision, cumulative, covered_from, covered_until,
            ),
        )
        if steam_snapshot:
            affected.add(pkg)
        return "acceptedBaselines"

    def _sync_alias(
        self, conn: sqlite3.Connection, user_id: str, item: dict[str, Any],
        versioned: bool, revision: int, stamp: int,
    ) -> str:
        pkg = str(item.get("packageName") or "").strip().lower()
        if not pkg:
            return "rejected"
        old = conn.execute(
            "SELECT * FROM game_aliases WHERE user_id = ? AND package_name = ?", (user_id, pkg),
        ).fetchone()
        if self._conflicts(old, item, versioned) or (old and not versioned):
            return "conflicts"
        deleted = bool(item.get("deleted"))
        cid = str(item.get("canonicalId") or "").strip()
        name = str(item.get("displayName") or "").strip()[:120]
        if deleted and old:
            cid, name = old["canonical_id"], old["display_name"]
        if not deleted and (not cid or not name):
            return "rejected"
        self._save_alias(conn, user_id, pkg, cid, name, revision, stamp, deleted)
        return "acceptedAliases"

    @staticmethod
    def _platform(item: dict[str, Any], fallback: str = "android") -> str:
        platform = str(item.get("platform") or fallback).strip().lower()
        return platform if platform in {"quest", "pico", "pcvr", "android"} else fallback

    @staticmethod
    def _category(item: dict[str, Any]) -> str:
        return "streaming" if str(item.get("category") or "").strip().lower() == "streaming" else "standalone"

    @staticmethod
    def _private_import_packages(payload: dict[str, Any]) -> set[str]:
        sessions = payload.get("sessions")
        if set(payload) != {"sessions"} or not isinstance(sessions, list) or not sessions:
            raise ValueError("私密导入仅接受非空的 sessions 列表")
        text_fields = {"sessionId", "deviceName", "appName", "streamingClient", "localDate"}
        fields = text_fields | {"platform", "category", "packageName", "deviceId", "deleted",
                                "startTimeMs", "endTimeMs", "durationMs"}
        packages = set()
        for row in sessions:
            if (not isinstance(row, dict) or not fields.issuperset(row)
                    or any(not isinstance(row.get(k, ""), str) for k in text_fields)
                    or not row.get("sessionId", "").strip() or row.get("deleted", False) is not False
                    or row.get("platform") != "pcvr" or row.get("category") != "streaming"
                    or row.get("deviceId", "pc-steamvr") != "pc-steamvr"):
                raise ValueError("私密导入仅接受 PCVR 游戏会话")
            pkg = row.get("packageName")
            if (not isinstance(pkg, str) or len(pkg) > 255 or not pkg.isprintable() or pkg != pkg.lower()
                    or not re.fullmatch(r'openvr:[^\\/:*?"<>|]+\.exe', pkg)):
                raise ValueError("请提供小写的 OpenVR 程序文件名，不含路径")
            packages.add(pkg)
        return packages

    def push_sync(
        self, payload: dict[str, Any], user_id: str = LEGACY_USER_ID, *, importing: bool = False,
        private_import: bool = False,
    ) -> dict[str, Any]:
        if private_import:
            packages = self._private_import_packages(payload)
            payload = {**payload, "device": {"deviceId": "pc-steamvr", "deviceName": "PCVR (SteamVR)",
                                            "platform": "pcvr"}}
        device = payload.get("device") or {}
        if not isinstance(device, dict):
            raise ValueError("Invalid device")
        device_id = str(device.get("deviceId") or payload.get("deviceId") or "").strip()
        if not device_id:
            raise ValueError("Missing required field: device.deviceId")
        device_name = str(device.get("deviceName") or device_id).strip()[:80]
        platform = self._platform(device)
        app_version = str(device.get("appVersion") or "").strip()[:32]
        defaults = {"deviceId": device_id, "deviceName": device_name, "platform": platform}
        version = payload.get("syncVersion", 1)
        if type(version) is not int or version not in (1, 2):
            raise ValueError("Unsupported sync protocol")
        versioned = version == 2
        counts = {"accepted": 0, "acceptedBaselines": 0, "acceptedAliases": 0, "conflicts": 0, "rejected": 0}
        affected: set[str] = set()
        with self._lock, self._connect() as conn:
            revision, stamp = self._begin_changes(conn, user_id)
            if private_import:
                # No reader can see this batch without its privacy settings, even on a separate connection.
                conn.executemany(
                    "INSERT INTO hidden_game_packages (user_id, package_name) VALUES (?, ?) "
                    "ON CONFLICT(user_id, package_name) DO NOTHING",
                    [(user_id, pkg) for pkg in packages],
                )
            conn.execute(
                """
                INSERT INTO devices (user_id, device_id, device_name, platform, app_version, last_sync_at_ms, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id, device_id) DO UPDATE SET
                    device_name = excluded.device_name,
                    platform = excluded.platform,
                    app_version = excluded.app_version,
                    last_sync_at_ms = excluded.last_sync_at_ms
                """,
                (user_id, device_id, device_name, platform, app_version, stamp, stamp),
            )
            for kind in ("sessions", "baselines", "aliases"):
                items = payload.get(kind, [])
                if not isinstance(items, list):
                    raise ValueError(f"Field '{kind}' must be a list")
                for item in items:
                    if not isinstance(item, dict) or not isinstance(item.get("deleted", False), bool):
                        counts["rejected"] += 1
                        continue
                    # A backup is never a deletion request. Preserve explicit v1
                    # session deletes but do not apply stale cached tombstones.
                    if item.get("deleted"):
                        explicit = kind == "sessions" and set(item) == {"sessionId", "deleted"}
                        if importing or (not versioned and not explicit):
                            counts["conflicts"] += 1
                            continue
                    try:
                        if kind == "sessions":
                            status = self._save_session(
                                conn, user_id, item, defaults, versioned, revision, stamp, affected
                            )
                        elif kind == "baselines":
                            status = self._save_baseline(
                                conn, user_id, item, platform, versioned, revision, stamp, affected
                            )
                        else:
                            status = self._sync_alias(conn, user_id, item, versioned, revision, stamp)
                    except (TypeError, ValueError, OverflowError):
                        status = "rejected"
                    counts[status] += 1
            if private_import:
                if counts["rejected"]:
                    raise ValueError("私密导入包含无效会话，本次未导入任何记录")
                counts["hidden"] = True
            for pkg in sorted(affected):
                self._reconcile_pcvr(conn, user_id, pkg, revision, stamp)
            if affected:
                self._reconcile_pcvr_transports(conn, user_id, revision, stamp)
            if counts["accepted"] or counts["acceptedBaselines"] or counts["acceptedAliases"]:
                self._save_clock(conn, user_id, revision, stamp)
        return {**counts, "syncVersion": 2, "serverTimeMs": stamp}

    def pull_sync(
        self,
        since_ms: int = 0,
        exclude_device: str = "",
        user_id: str = LEGACY_USER_ID,
        since_revision: int | None = None,
    ) -> dict[str, Any]:
        versioned = since_revision is not None
        cursor = since_revision if versioned else since_ms
        if cursor is None or not 0 <= cursor < 2**63:
            raise ValueError("Invalid sync cursor")
        with self._lock, self._connect() as conn:
            # All three tables and the high-water mark must share one SQLite snapshot.
            conn.execute("BEGIN" if versioned else "BEGIN IMMEDIATE")
            revision, last_ms = self._clock(conn, user_id)
            stamp = max(now_ms(), last_ms)
            if not versioned and stamp > last_ms:
                # Keep old timestamp clients safe even when a push occurs in this same millisecond.
                self._save_clock(conn, user_id, revision, stamp)
            column = "revision" if versioned else "updated_at_ms"
            if versioned and cursor > revision:
                cursor = 0  # Full refresh after a database restore.
            omit_device = bool(not versioned and exclude_device)
            device_clause = " AND device_id != ?" if omit_device else ""
            args = (user_id, cursor, exclude_device) if omit_device else (user_id, cursor)
            rows = conn.execute(
                f"SELECT * FROM play_sessions WHERE user_id = ? AND {column} > ?{device_clause} "
                "ORDER BY start_time_ms ASC", args,
            ).fetchall()
            baseline_rows = conn.execute(
                f"SELECT * FROM legacy_baselines WHERE user_id = ? AND {column} > ? "
                "ORDER BY updated_at_ms ASC", (user_id, cursor),
            ).fetchall()
            dev_rows = conn.execute(
                "SELECT * FROM devices WHERE user_id = ? ORDER BY last_sync_at_ms DESC", (user_id,),
            ).fetchall()
            alias_rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? AND "
                + ("revision > ?" if versioned else "deleted = 0")
                + " ORDER BY updated_at_ms ASC",
                (user_id, cursor) if versioned else (user_id,),
            ).fetchall()
        return {
            "syncVersion": 2,
            "revision": revision,
            "serverTimeMs": stamp,
            "sessions": [self._row_to_session(r) for r in rows],
            "baselines": [self._row_to_baseline(r) for r in baseline_rows],
            "devices": [self._row_to_device(r) for r in dev_rows],
            "aliases": [self._row_to_alias(r) for r in alias_rows],
        }

    def _build_filter_sql(
        self, user_id: str, platform: str, category: str, public_until: str | None = None,
    ) -> tuple[str, list[Any]]:
        clauses = ["user_id = ?", "deleted = 0"]
        params: list[Any] = [user_id]
        if platform and platform != "all":
            clauses.append("platform = ?")
            params.append(platform.lower())
        if category and category != "all":
            clauses.append("category = ?")
            params.append(category.lower())
        if public_until is not None:
            # Older imports may contain invalid dates. Apply the same bounds when
            # deciding whether a real PCVR session supersedes headset streaming.
            clauses.extend(["duration_ms > 0", "local_date BETWEEN ? AND ?", "date(local_date, '+0 days') = local_date"])
            params.extend([f"{FIRST_PROFILE_YEAR}-01-01", public_until])
        return " AND ".join(clauses), params

    def list_baselines(
        self,
        platform: str = "all",
        category: str = "all",
        user_id: str = LEGACY_USER_ID,
    ) -> list[dict[str, Any]]:
        where_sql, params = self._build_filter_sql(user_id, platform, category)
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                f"""
                SELECT * FROM legacy_baselines
                WHERE {where_sql}
                ORDER BY duration_ms DESC
                """,
                params,
            ).fetchall()
        return [self._row_to_baseline(r) for r in rows]

    def export_sessions(
        self, fmt: str = "json", user_id: str = LEGACY_USER_ID
    ) -> tuple[bytes, str, str]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM play_sessions WHERE user_id = ? AND deleted = 0 ORDER BY start_time_ms ASC",
                (user_id,),
            ).fetchall()
            base_rows = conn.execute(
                "SELECT * FROM legacy_baselines WHERE user_id = ? "
                "AND (deleted = 0 OR (cumulative_ms > 0 AND ?)) ORDER BY duration_ms DESC",
                (user_id, fmt.lower() != "csv"),
            ).fetchall()
            alias_rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? AND deleted = 0 ORDER BY updated_at_ms ASC",
                (user_id,),
            ).fetchall()
        sessions = [self._row_to_session(r) for r in rows]
        # A fully covered snapshot must survive JSON backup and be re-evaluated on import.
        baselines = [dict(self._row_to_baseline(r), deleted=False) for r in base_rows]
        aliases = [
            {
                "packageName": r["package_name"],
                "canonicalId": r["canonical_id"],
                "displayName": r["display_name"],
            }
            for r in alias_rows
        ]
        stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")

        if fmt.lower() == "csv":
            buf = io.StringIO()
            writer = csv.writer(buf)
            writer.writerow(
                ["记录类型", "日期", "应用名称", "包名", "分类", "设备平台", "设备名称/来源", "开始时间", "结束时间", "时长(分钟)", "备注/串流客户端"]
            )
            for s in sessions:
                writer.writerow(
                    [
                        "精确会话",
                        s["localDate"],
                        s["appName"],
                        s["packageName"],
                        "PCVR 串流" if s["category"] == "streaming" else "一体机原生",
                        s["platform"],
                        s["deviceName"],
                        ms_to_local_datetime(s["startTimeMs"], self.tz_offset_minutes),
                        ms_to_local_datetime(s["endTimeMs"], self.tz_offset_minutes),
                        f"{s['durationMs'] / 60000.0:.1f}",
                        s["streamingClient"],
                    ]
                )
            for b in baselines:
                writer.writerow(
                    [
                        "历史存量",
                        "",
                        b["appName"],
                        b["packageName"],
                        "PCVR 串流" if b["category"] == "streaming" else "一体机原生",
                        b["platform"],
                        b["source"],
                        "",
                        "",
                        f"{b['durationMs'] / 60000.0:.1f}",
                        b["note"],
                    ]
                )
            data = ("\ufeff" + buf.getvalue()).encode("utf-8")
            return data, "text/csv; charset=utf-8", f"vrtime-export-{stamp}.csv"

        payload = {
            "app": "VRTime",
            "schemaVersion": 2,
            "exportedAtMs": now_ms(),
            "sessionCount": len(sessions),
            "baselineCount": len(baselines),
            "sessions": sessions,
            "baselines": baselines,
            "aliases": aliases,
        }
        data = json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")
        return data, "application/json; charset=utf-8", f"vrtime-export-{stamp}.json"

    def _user_has_pcvr_sessions(
        self, conn: sqlite3.Connection, user_id: str, public_until: str | None = None,
    ) -> bool:
        where, params = self._build_filter_sql(user_id, "pcvr", "all", public_until)
        return conn.execute(f"SELECT 1 FROM play_sessions WHERE {where} LIMIT 1", params).fetchone() is not None

    def list_devices(self, user_id: str = LEGACY_USER_ID) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            has_pcvr = self._user_has_pcvr_sessions(conn, user_id)
            extra_filter = (
                "AND NOT (s.category = 'streaming' AND s.platform != 'pcvr')"
                if has_pcvr
                else ""
            )
            rows = conn.execute(
                f"""
                SELECT d.*,
                       COUNT(CASE WHEN s.deleted = 0 {extra_filter} THEN 1 END) AS session_count,
                       COALESCE(SUM(CASE WHEN s.deleted = 0 {extra_filter} THEN s.duration_ms ELSE 0 END), 0) AS total_duration_ms
                FROM devices d
                LEFT JOIN play_sessions s
                  ON s.user_id = d.user_id AND s.device_id = d.device_id
                WHERE d.user_id = ?
                GROUP BY d.user_id, d.device_id
                ORDER BY d.last_sync_at_ms DESC
                """,
                (user_id,),
            ).fetchall()
        result = []
        for r in rows:
            item = self._row_to_device(r)
            item["sessionCount"] = r["session_count"]
            item["totalDurationMs"] = r["total_duration_ms"]
            result.append(item)
        return result

    @staticmethod
    def _is_streaming_transport(item: dict[str, Any]) -> bool:
        return item.get("category") == "streaming" and item.get("platform") != "pcvr"

    @classmethod
    def _effective_sessions_for_totals(
        cls,
        sessions: list[dict[str, Any]],
        suppress_streaming_transport: bool = False,
    ) -> list[dict[str, Any]]:
        """
        Mirrors Android `SessionAggregator.effectiveSessionsForTotals`:
        Once concrete PCVR game sessions (`platform == 'pcvr'`) exist for the account,
        headset streaming-transport connectors (PICO 互联, Virtual Desktop, Steam Link,
        Air Link, ALVR) are excluded across ALL platform tabs so they never double-count
        or leak residual desktop/lobby fragments into PICO/Quest native views.
        """
        has_pcvr = suppress_streaming_transport or any(
            s.get("platform") == "pcvr" for s in sessions
        )
        if not has_pcvr:
            return sessions
        return [s for s in sessions if not cls._is_streaming_transport(s)]

    @classmethod
    def _effective_baselines_for_totals(
        cls,
        baselines: list[dict[str, Any]],
        has_pcvr: bool,
    ) -> list[dict[str, Any]]:
        """
        Mirrors Android `SessionAggregator.effectiveBaselinesForTotals`:
        Excludes headset streaming-transport historical baselines (e.g. PICO 互联 22h)
        whenever concrete PCVR game tracking is active across the account.
        """
        if has_pcvr:
            return [b for b in baselines if not cls._is_streaming_transport(b)]

        pcvr_baseline_total_ms = sum(
            int(b["durationMs"]) for b in baselines if b.get("platform") == "pcvr"
        )
        if pcvr_baseline_total_ms <= 0:
            return baselines

        remaining_credit = pcvr_baseline_total_ms
        out: list[dict[str, Any]] = []
        for b in sorted(baselines, key=lambda x: (-int(x["durationMs"]), x["baselineId"])):
            if not cls._is_streaming_transport(b):
                out.append(b)
            else:
                dur = int(b["durationMs"])
                deducted = min(dur, remaining_credit)
                remaining_credit -= deducted
                left = dur - deducted
                if left >= 60_000:
                    adj = dict(b)
                    adj["durationMs"] = left
                    out.append(adj)
        return out

    def _stats_baselines(
        self,
        conn: sqlite3.Connection,
        user_id: str,
        platform: str,
        category: str,
        has_pcvr: bool,
    ) -> list[dict[str, Any]]:
        # Allocate Steam credit once across the account before hiding other platforms.
        rows = conn.execute(
            "SELECT * FROM legacy_baselines WHERE user_id = ? AND deleted = 0",
            (user_id,),
        )
        effective = self._effective_baselines_for_totals([self._row_to_baseline(r) for r in rows], has_pcvr)
        return [
            b for b in effective
            if (not platform or platform == "all" or b["platform"] == platform.lower())
            and (not category or category == "all" or b["category"] == category.lower())
        ]

    def get_overview(
        self,
        platform: str = "all",
        category: str = "all",
        days: int = 182,
        today_override: str | None = None,
        user_id: str = LEGACY_USER_ID,
        *, annual: bool = False, year: int | None = None,
    ) -> dict[str, Any]:
        annual = annual or year is not None
        today = today_override or ms_to_local_date(now_ms(), self.tz_offset_minutes)
        sessions, baselines, aliases = self._stats_data(user_id, platform, category, today if annual else None)
        stats = self._overview_stats(sessions, baselines, days, today, year, annual=annual)
        daily_ms = {}
        ranking = self._rank_apps(sessions, baselines, aliases, daily_ms)
        stats["topApps"] = ranking[:8]
        stats["calendarGames"] = self._calendar_games(ranking, daily_ms, stats)
        stats["devices"] = self.list_devices(user_id=user_id)
        return stats

    def _stats_data(
        self, user_id: str, platform: str = "all", category: str = "all", public_until: str | None = None,
        *, for_sharing: bool = False,
    ) -> tuple[list[dict[str, Any]], list[dict[str, Any]], dict[str, tuple[str, str]]]:
        # The heatmap and ranking share one filtered set of sessions and baselines.
        where_sql, params = self._build_filter_sql(user_id, platform, category, public_until)
        with self._lock, self._connect() as conn:
            custom_aliases = self._get_alias_map(conn, user_id)
            raw_session_rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql}
                ORDER BY start_time_ms, package_name, app_name
                """,
                params,
            ).fetchall()
            if platform == category == "all":
                has_pcvr = any(r["platform"] == "pcvr" for r in raw_session_rows)
            else:
                has_pcvr = self._user_has_pcvr_sessions(conn, user_id, public_until)
            all_baselines = self._stats_baselines(conn, user_id, platform, category, has_pcvr)
            hidden = self._hidden_packages(conn, user_id) if for_sharing else set()

        all_sessions = self._effective_sessions_for_totals(
            [self._row_to_session(r) for r in raw_session_rows],
            suppress_streaming_transport=has_pcvr,
        )
        if hidden:
            # Deduplicate streaming first. Hiding the last PCVR game must
            # never make the headset's entire transport session reappear.
            identities = ((s["packageName"], s["appName"]) for s in all_sessions)
            private = self._private_groups(hidden, custom_aliases, identities, all_baselines)
            all_sessions = [s for s in all_sessions if s["packageName"].lower() not in private]
            all_baselines = [b for b in all_baselines if b["packageName"].lower() not in private]
        return all_sessions, all_baselines, custom_aliases

    @staticmethod
    def _streaks(dates: list[str], today: dt.date) -> tuple[int, int]:
        # Sorted, distinct local dates. A streak through yesterday is still current.
        previous = running = longest = 0
        for key in dates:
            try:
                ordinal = dt.date.fromisoformat(key).toordinal()
            except ValueError:
                continue
            running = running + 1 if ordinal == previous + 1 else 1
            longest = max(longest, running)
            previous = ordinal
        return (running if today.toordinal() - previous <= 1 else 0), longest

    def _overview_stats(
        self, all_sessions: list[dict[str, Any]], all_baselines: list[dict[str, Any]],
        days: int, today_override: str | None, year: int | None = None, *, annual: bool = False,
    ) -> dict[str, Any]:
        days = max(7, min(days, 366))
        today_str = today_override or ms_to_local_date(now_ms(), self.tz_offset_minutes)
        today_date = dt.date.fromisoformat(today_str)
        if annual and year is None:
            year = max((int(s["localDate"][:4]) for s in all_sessions), default=today_date.year)
        start_date = today_date - dt.timedelta(days=days - 1)
        if year is not None:
            if not FIRST_PROFILE_YEAR <= year <= today_date.year:
                raise ValueError(f"请选择 {FIRST_PROFILE_YEAR} 至 {today_date.year} 年")
            start_date = dt.date(year, 1, 1)
            days = (min(today_date, dt.date(year, 12, 31)) - start_date).days + 1
        start_str = start_date.isoformat()
        week_start_str = (today_date - dt.timedelta(days=6)).isoformat()

        day_map: dict[str, dict[str, Any]] = {}
        last7_ms = 0
        exact_all_ms = 0
        exact_stream_ms = 0
        for s in all_sessions:
            dur = int(s["durationMs"])
            is_st = s["category"] == "streaming"
            exact_all_ms += dur
            if is_st:
                exact_stream_ms += dur
            d_str = s["localDate"]
            if year is not None or start_str <= d_str <= today_str:
                b = day_map.setdefault(
                    d_str,
                    {"date": d_str, "totalMs": 0, "standaloneMs": 0, "streamingMs": 0, "sessionCount": 0},
                )
                b["totalMs"] += dur
                if is_st:
                    b["streamingMs"] += dur
                else:
                    b["standaloneMs"] += dur
                b["sessionCount"] += 1
                if d_str >= week_start_str:
                    last7_ms += dur

        today_bucket = day_map.get(
            today_str,
            {"date": today_str, "totalMs": 0, "standaloneMs": 0, "streamingMs": 0, "sessionCount": 0},
        )

        dates = sorted(day_map)
        current_streak, longest_streak = self._streaks([d for d in dates if day_map[d]["totalMs"] > 0], today_date)
        calendar = {}
        lifetime = {}
        if year is not None:
            calendar = {"year": year, "years": sorted({int(d[:4]) for d in dates}, reverse=True)}
            lifetime = {"lifetimeActiveDays": len(dates), "lifetimeLongestStreak": longest_streak}
            dates = [d for d in dates if d.startswith(f"{year}-")]
            _, longest_streak = self._streaks(dates, today_date)
        window_ms = sum(day_map[d]["totalMs"] for d in dates)

        legacy_ms = sum(int(b["durationMs"]) for b in all_baselines)
        legacy_stream_ms = sum(
            int(b["durationMs"]) for b in all_baselines if b["category"] == "streaming"
        )
        lifetime_ms = exact_all_ms + legacy_ms
        lifetime_stream_ms = exact_stream_ms + legacy_stream_ms
        streaming_share = lifetime_stream_ms * 100 // lifetime_ms if lifetime_ms > 0 else 0

        return {
            **calendar,
            "today": today_str,
            "startDate": start_str,
            "days": days,
            "summary": {
                **lifetime,
                "todayMs": today_bucket["totalMs"],
                "todaySessions": today_bucket["sessionCount"],
                "last7DaysMs": last7_ms,
                "windowMs": window_ms,
                "legacyMs": legacy_ms,
                "legacyCount": len(all_baselines),
                "totalMs": lifetime_ms,
                "streamingMs": lifetime_stream_ms,
                "standaloneMs": lifetime_ms - lifetime_stream_ms,
                "streamingSharePct": streaming_share,
                "activeDays": len(dates),
                "currentStreak": current_streak,
                "longestStreak": longest_streak,
            },
            "heatmap": [day_map[k] for k in dates],
        }

    @staticmethod
    def _profile_app_name(app: dict[str, Any]) -> str:
        # Missing titles fall back to a package name in the private dashboard.
        name = app["appName"]
        if app["canonicalId"].startswith("pkg:") and name.lower() == app["canonicalId"][4:124]:
            return "未命名应用"
        return name

    @staticmethod
    def _profile_game_id(user_id: str, cid: str) -> str:
        # Match day rows to calendar entries without publishing package names or account IDs.
        return hashlib.sha256(f"{user_id}\0{cid}".encode()).hexdigest()[:24]

    def _calendar_games(
        self, ranking: list[dict[str, Any]], daily_ms: dict[str, dict[str, int]],
        stats: dict[str, Any], profile_user: str | None = None,
    ) -> list[dict[str, Any]]:
        # Only return dated play in this view. Annual profiles also need the
        # available years for games last played outside the displayed year.
        window = {day["date"] for day in stats["heatmap"]}
        games = []
        for app in ranking:
            cid = app["canonicalId"]
            dates = daily_ms.get(cid, {})
            visible = {d: ms for d, ms in dates.items() if d in window}
            if not dates or (not visible and "year" not in stats):
                continue
            game = {
                "id": self._profile_game_id(profile_user, cid) if profile_user else cid,
                "appName": self._profile_app_name(app) if profile_user else app["appName"],
                "dailyMs": visible,
            }
            if "year" in stats:
                game["years"] = sorted({int(d[:4]) for d in dates}, reverse=True)
            games.append(game)
        return games

    def get_profile(
        self, user_id: str, display_name: str, show_times: bool, date: str | None = None,
        *, public: bool = False, annual: bool = False, year: int | None = None,
    ) -> dict[str, Any]:
        # Explicit field lists keep new private metadata out of the public API.
        today = _local_time(now_ms(), self.tz_offset_minutes).date()
        # Existing clients and share posters still use the default rolling window.
        annual = public or annual or year is not None
        through = today.isoformat() if annual else None
        if date is not None:
            if year is not None and not FIRST_PROFILE_YEAR <= year <= today.year:
                raise ValueError(f"请选择 {FIRST_PROFILE_YEAR} 至 {today.year} 年")
            _calendar_date(date, today, annual)
            details = self.get_day_sessions(date, user_id=user_id, public_until=through, for_sharing=public)
            apps = []
            for app in details["apps"]:
                # Android daily and Windows SRUM hourly buckets lack exact start/end times.
                sessions = [
                    {k: s[k] for k in ("startTimeMs", "endTimeMs", "durationMs", "platform")}
                    for s in app["sessions"] if show_times and not s["sessionId"].startswith(("daily-agg:", "srum:"))
                ]
                apps.append({"gameId": self._profile_game_id(user_id, app["canonicalId"]),
                             "appName": self._profile_app_name(app), "totalMs": app["totalMs"],
                             "sessions": sessions})
            return {"date": date, "tzOffsetMinutes": self.tz_offset_minutes, "showTimes": show_times,
                    "totalMs": details["totalMs"], "apps": apps}

        # Legacy share cards use the rolling profile. The owner's annual
        # calendar and private day views still show the complete history.
        sessions, baselines, aliases = self._stats_data(
            user_id, public_until=through, for_sharing=public or not annual,
        )
        stats = self._overview_stats(sessions, baselines, PROFILE_DAYS, today.isoformat(), year, annual=annual)
        daily_ms = {}
        ranking = self._rank_apps(sessions, baselines, aliases, daily_ms)
        summary_keys = ("todayMs", "todaySessions", "last7DaysMs", "windowMs",
                        "totalMs", "streamingMs", "standaloneMs", "streamingSharePct", "activeDays",
                        "currentStreak", "longestStreak")
        app_keys = ("totalMs", "sessionCount", "lastDate", "picoMs", "questMs", "pcvrMs", "androidMs")
        calendar = {}
        if annual:
            calendar = {"year": stats["year"], "years": stats["years"]}
            summary_keys += ("lifetimeActiveDays", "lifetimeLongestStreak")
        if public:
            for app in ranking:
                if not app["sessionCount"]:
                    app["lastDate"] = ""
        else:
            summary_keys += ("legacyMs", "legacyCount")
            app_keys += ("legacyMs",)
        return {
            **calendar,
            "displayName": display_name, "showTimes": show_times, "tzOffsetMinutes": self.tz_offset_minutes,
            "today": stats["today"], "startDate": stats["startDate"],
            "summary": {k: stats["summary"][k] for k in summary_keys},
            "heatmap": [{k: b[k] for k in ("date", "totalMs", "sessionCount")} for b in stats["heatmap"]],
            "calendarGames": self._calendar_games(ranking, daily_ms, stats, user_id),
            "apps": [{"appName": self._profile_app_name(a), **{k: a[k] for k in app_keys}} for a in ranking],
        }

    def get_day_sessions(
        self,
        date_str: str,
        platform: str = "all",
        category: str = "all",
        user_id: str = LEGACY_USER_ID,
        *, public_until: str | None = None, for_sharing: bool = False,
    ) -> dict[str, Any]:
        where_sql, params = self._build_filter_sql(user_id, platform, category, public_until)
        with self._lock, self._connect() as conn:
            has_pcvr = self._user_has_pcvr_sessions(conn, user_id, public_until)
            custom_aliases = self._get_alias_map(conn, user_id)
            rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql} AND local_date = ?
                ORDER BY start_time_ms ASC
                """,
                [*params, date_str],
            ).fetchall()
            resolve = _game_resolver(custom_aliases)
            if rows:
                # The first package for a normalized title can be on another day.
                # Read just the distinct identities, with the same filters as _stats_data.
                transport = "AND (category <> 'streaming' OR platform = 'pcvr')" if has_pcvr else ""
                identities = conn.execute(
                    f"""SELECT package_name, app_name FROM play_sessions WHERE {where_sql} {transport}
                        GROUP BY package_name, app_name
                        ORDER BY MIN(start_time_ms), package_name, app_name""", params,
                ).fetchall()
                hidden = self._hidden_packages(conn, user_id) if for_sharing else set()
                if hidden:
                    baselines = self._stats_baselines(conn, user_id, platform, category, has_pcvr)
                    hidden = self._private_groups(hidden, custom_aliases, identities, baselines)
                    rows = [row for row in rows if row["package_name"].lower() not in hidden]
                for pkg, name in identities:
                    if pkg.lower() not in hidden:
                        resolve(pkg, name)
        sessions = self._effective_sessions_for_totals(
            [self._row_to_session(r) for r in rows],
            suppress_streaming_transport=has_pcvr,
        )
        total_ms = sum(s["durationMs"] for s in sessions)
        streaming_ms = sum(s["durationMs"] for s in sessions if s["category"] == "streaming")

        # Group the day's sessions by canonical game/app and rank by total duration descending
        grouped: dict[str, dict[str, Any]] = {}
        for s in sessions:
            cid, cname, _ = resolve(s["packageName"], s["appName"])
            bucket = grouped.get(cid)
            if bucket is None:
                bucket = {
                    "canonicalId": cid,
                    "appName": cname,
                    "totalMs": 0,
                    "streamingMs": 0,
                    "questMs": 0,
                    "picoMs": 0,
                    "pcvrMs": 0,
                    "androidMs": 0,
                    "sessions": [],
                }
                grouped[cid] = bucket
            dur = int(s["durationMs"])
            bucket["totalMs"] += dur
            if s["category"] == "streaming":
                bucket["streamingMs"] += dur
            plat = s["platform"]
            if plat == "quest":
                bucket["questMs"] += dur
            elif plat == "pico":
                bucket["picoMs"] += dur
            elif plat == "pcvr":
                bucket["pcvrMs"] += dur
            else:
                bucket["androidMs"] += dur
            bucket["sessions"].append(s)

        apps: list[dict[str, Any]] = []
        for bucket in grouped.values():
            s_list = sorted(bucket["sessions"], key=lambda x: x["startTimeMs"])
            dominant = max(s_list, key=lambda x: x["durationMs"])
            plat_count = sum(
                1 for k in ("questMs", "picoMs", "pcvrMs", "androidMs") if bucket[k] > 0
            )
            cat = (
                "streaming"
                if bucket["streamingMs"] > 0 and bucket["streamingMs"] >= bucket["totalMs"]
                else "standalone"
            )
            apps.append(
                {
                    "canonicalId": bucket["canonicalId"],
                    "appName": bucket["appName"],
                    "category": cat,
                    "totalMs": bucket["totalMs"],
                    "streamingMs": bucket["streamingMs"],
                    "questMs": bucket["questMs"],
                    "picoMs": bucket["picoMs"],
                    "pcvrMs": bucket["pcvrMs"],
                    "androidMs": bucket["androidMs"],
                    "platformCount": plat_count,
                    "primaryPlatform": dominant["platform"],
                    "primaryDeviceName": dominant.get("deviceName") or dominant["platform"],
                    "sessionCount": len(s_list),
                    "sessions": s_list,
                }
            )
        apps.sort(key=lambda x: x["totalMs"], reverse=True)

        return {
            "date": date_str,
            "tzOffsetMinutes": self.tz_offset_minutes,
            "totalMs": total_ms,
            "standaloneMs": total_ms - streaming_ms,
            "streamingMs": streaming_ms,
            "sessions": sessions,
            "apps": apps,
        }

    def get_apps(
        self,
        platform: str = "all",
        category: str = "all",
        user_id: str = LEGACY_USER_ID,
        *, include_recent: bool = False,
    ) -> list[dict[str, Any]]:
        """
        Return cross-platform unified app stats:
        Merges identical games across Quest, PICO, and PCVR/Steam via custom aliases,
        built-in cross-platform catalog, and normalized title matching, and avoids double-counting
        streaming transport sessions already covered by concrete PCVR games.
        """
        return self._rank_apps(*self._stats_data(user_id, platform, category), include_recent=include_recent)

    @staticmethod
    def _rank_apps(
        effective_sessions: list[dict[str, Any]], effective_baselines: list[dict[str, Any]],
        custom_aliases: dict[str, tuple[str, str]],
        daily_ms: dict[str, dict[str, int]] | None = None,
        *, include_recent: bool = False,
    ) -> list[dict[str, Any]]:
        resolve_group = _game_resolver(custom_aliases)
        merged: dict[str, dict[str, Any]] = {}

        def ensure_bucket(cid: str, pkg: str, display_name: str, cat: str, is_custom: bool) -> dict[str, Any]:
            if cid not in merged:
                merged[cid] = {
                    "canonicalId": cid,
                    "packageName": pkg,
                    "packages": [],
                    "customPackages": [],
                    "appName": display_name,
                    "category": cat,
                    "exactMs": 0,
                    "legacyMs": 0,
                    "totalMs": 0,
                    "questMs": 0,
                    "picoMs": 0,
                    "pcvrMs": 0,
                    "androidMs": 0,
                    "standaloneMs": 0,
                    "streamingMs": 0,
                    "sessionCount": 0,
                    "firstDate": "",
                    "lastDate": "",
                    "isCustomMerged": is_custom,
                }
                if include_recent:
                    merged[cid]["recentSessions"] = deque(maxlen=8)
            cur = merged[cid]
            if pkg not in cur["packages"]:
                cur["packages"].append(pkg)
                if is_custom:
                    cur["isCustomMerged"] = True
                    cur["customPackages"].append(pkg)
            return cur

        for s in effective_sessions:
            pkg = s["packageName"]
            cid, cname, is_custom = resolve_group(pkg, s["appName"])
            cat = s["category"]
            cur = ensure_bucket(cid, pkg, cname, cat, is_custom)
            if include_recent:
                # _stats_data reads oldest first. Keep the newest entries after merging platforms.
                cur["recentSessions"].appendleft(s)
            exact_ms = int(s["durationMs"])
            cur["exactMs"] += exact_ms
            cur["totalMs"] += exact_ms
            plat = s["platform"]
            if plat == "quest":
                cur["questMs"] += exact_ms
            elif plat == "pico":
                cur["picoMs"] += exact_ms
            elif plat == "pcvr":
                cur["pcvrMs"] += exact_ms
            else:
                cur["androidMs"] += exact_ms
            if cat == "streaming":
                cur["streamingMs"] += exact_ms
            else:
                cur["standaloneMs"] += exact_ms
            cur["sessionCount"] += 1
            d_str = s["localDate"]
            if daily_ms is not None and exact_ms > 0:
                dates = daily_ms.setdefault(cid, {})
                dates[d_str] = dates.get(d_str, 0) + exact_ms
            if d_str and (not cur["firstDate"] or d_str < cur["firstDate"]):
                cur["firstDate"] = d_str
            if d_str and (not cur["lastDate"] or d_str > cur["lastDate"]):
                cur["lastDate"] = d_str

        for b in effective_baselines:
            pkg = b["packageName"]
            cid, cname, is_custom = resolve_group(pkg, b["appName"])
            cat = b["category"]
            cur = ensure_bucket(cid, pkg, cname, cat, is_custom)
            legacy_ms = int(b["durationMs"])
            cur["legacyMs"] += legacy_ms
            cur["totalMs"] += legacy_ms
            plat = b["platform"]
            if plat == "quest":
                cur["questMs"] += legacy_ms
            elif plat == "pico":
                cur["picoMs"] += legacy_ms
            elif plat == "pcvr":
                cur["pcvrMs"] += legacy_ms
            else:
                cur["androidMs"] += legacy_ms
            if cat == "streaming":
                cur["streamingMs"] += legacy_ms
            else:
                cur["standaloneMs"] += legacy_ms

        results: list[dict[str, Any]] = []
        for cur in merged.values():
            if include_recent:
                fields = ("localDate", "startTimeMs", "endTimeMs", "durationMs", "deviceName", "platform")
                cur["recentSessions"] = [{k: s[k] for k in fields} for s in cur["recentSessions"]]
            plat_count = sum(1 for v in (cur["questMs"], cur["picoMs"], cur["pcvrMs"], cur["androidMs"]) if v > 0)
            cur["platformCount"] = plat_count
            if not cur["lastDate"]:
                cur["lastDate"] = "历史存量"
            # Dominant category: pure streaming apps stay 'streaming'; cross-platform games with standalone + PCVR
            # show 'streaming' only if streaming accounts for 100% of total time
            cur["category"] = "streaming" if (cur["streamingMs"] > 0 and cur["standaloneMs"] == 0) else "standalone"
            results.append(cur)

        return sorted(results, key=lambda x: x["totalMs"], reverse=True)

    @staticmethod
    def _row_to_session(r: sqlite3.Row) -> dict[str, Any]:
        return {
            "sessionId": r["session_id"],
            "deviceId": r["device_id"],
            "deviceName": r["device_name"],
            "platform": r["platform"],
            "packageName": r["package_name"],
            "appName": r["app_name"],
            "category": r["category"],
            "startTimeMs": r["start_time_ms"],
            "endTimeMs": r["end_time_ms"],
            "durationMs": r["duration_ms"],
            "localDate": r["local_date"],
            "streamingClient": r["streaming_client"],
            "revision": r["revision"],
            "updatedAtMs": r["updated_at_ms"],
            "deleted": bool(r["deleted"]),
        }

    @staticmethod
    def _row_to_baseline(r: sqlite3.Row) -> dict[str, Any]:
        return {
            "baselineId": r["baseline_id"],
            "platform": r["platform"],
            "packageName": r["package_name"],
            "appName": r["app_name"],
            "category": r["category"],
            "durationMs": r["duration_ms"],
            "source": r["source"],
            "note": r["note"],
            "revision": r["revision"],
            "cumulativeMs": r["cumulative_ms"],
            "coveredFromMs": r["covered_from_ms"],
            "coveredUntilMs": r["covered_until_ms"],
            "updatedAtMs": r["updated_at_ms"],
            "deleted": bool(r["deleted"]),
        }

    @staticmethod
    def _row_to_device(r: sqlite3.Row) -> dict[str, Any]:
        return {
            "deviceId": r["device_id"],
            "deviceName": r["device_name"],
            "platform": r["platform"],
            "appVersion": r["app_version"],
            "lastSyncAtMs": r["last_sync_at_ms"],
            "createdAtMs": r["created_at_ms"],
        }


class EmulatorBridge:
    """Optional local-only ADB bridge (enabled only when VRTIME_ENABLE_EMULATOR=1)."""

    def __init__(self, enabled: bool) -> None:
        self.enabled = enabled
        self.adb = self._find_adb()
        self.serial = os.environ.get("VRTIME_EMULATOR_SERIAL", "").strip()
        self._frame_lock = threading.Lock()
        self._last_frame: bytes = b""
        self._last_frame_ts: float = 0.0

    @staticmethod
    def _find_adb() -> str:
        env_adb = os.environ.get("VRTIME_ADB_PATH")
        if env_adb and Path(env_adb).exists():
            return env_adb
        local_app = os.environ.get("LOCALAPPDATA", "")
        win_default = Path(local_app) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
        if win_default.exists():
            return str(win_default)
        return "adb"

    def _run_adb(self, args: list[str], timeout: float = 6.0, target_emulator: bool = True) -> subprocess.CompletedProcess[bytes]:
        prefix = [self.adb]
        if target_emulator:
            if self.serial:
                prefix.extend(["-s", self.serial])
            else:
                prefix.append("-e")
        return subprocess.run(
            [*prefix, *args],
            capture_output=True,
            timeout=timeout,
            check=False,
        )

    def status(self) -> dict[str, Any]:
        if not self.enabled:
            return {"enabled": False, "online": False}
        try:
            proc = self._run_adb(["devices"], timeout=3.0, target_emulator=False)
            lines = proc.stdout.decode("utf-8", errors="ignore").splitlines()[1:]
            devices = [ln.split()[0] for ln in lines if "\tdevice" in ln]
            emus = [d for d in devices if d.startswith("emulator-")]
            return {"enabled": True, "online": len(emus) > 0, "devices": devices}
        except Exception as exc:
            return {"enabled": True, "online": False, "error": str(exc)}

    def capture_png(self) -> bytes:
        with self._frame_lock:
            now = time.monotonic()
            if self._last_frame and (now - self._last_frame_ts) < 0.22:
                return self._last_frame
            proc = self._run_adb(["exec-out", "screencap", "-p"], timeout=5.0)
            if proc.returncode == 0 and proc.stdout.startswith(b"\x89PNG"):
                self._last_frame = proc.stdout
                self._last_frame_ts = now
                return proc.stdout
            if self._last_frame:
                return self._last_frame
            raise RuntimeError("模拟器尚未开机完成或未连接")

    def invalidate_cache(self) -> None:
        with self._frame_lock:
            self._last_frame_ts = 0.0

    def tap(self, x: int, y: int) -> None:
        self._run_adb(["shell", "input", "tap", str(x), str(y)], timeout=4.0)
        self.invalidate_cache()

    def swipe(self, x1: int, y1: int, x2: int, y2: int, ms: int = 240) -> None:
        self._run_adb(["shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms)], timeout=4.0)
        self.invalidate_cache()

    def action(self, name: str) -> None:
        if name == "launch":
            self._run_adb(["shell", "am", "start", "-n", "com.vrtime.app/.MainActivity"], timeout=5.0)
        elif name == "back":
            self._run_adb(["shell", "input", "keyevent", "4"], timeout=4.0)
        elif name == "home":
            self._run_adb(["shell", "input", "keyevent", "3"], timeout=4.0)
        self.invalidate_cache()


class LanDiscoveryResponder:
    """
    Lightweight UDP LAN beacon responder (default port 8788).
    Allows Meta Quest / PICO headsets on the same Wi-Fi / Hotspot LAN to automatically
    discover this PC server's reachable IPv4 address without typing any IP or plugging USB.
    """

    def __init__(self, http_port: int, discovery_port: int = DEFAULT_DISCOVERY_PORT) -> None:
        self.http_port = http_port
        self.discovery_port = discovery_port
        self._stop = threading.Event()
        self._thread: threading.Thread | None = None
        self._sock: socket.socket | None = None

    def start(self) -> bool:
        try:
            sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            sock.settimeout(1.0)
            sock.bind(("0.0.0.0", self.discovery_port))
            self._sock = sock
        except OSError as exc:
            print(f"[VRTime] LAN discovery UDP:{self.discovery_port} unavailable ({exc})", file=sys.stderr)
            return False

        self._thread = threading.Thread(target=self._loop, name="vrtime-lan-discovery", daemon=True)
        self._thread.start()
        return True

    def _loop(self) -> None:
        assert self._sock is not None
        payload = json.dumps(
            {"app": "VRTime", "version": APP_VERSION, "port": self.http_port},
            ensure_ascii=False,
        ).encode("utf-8")
        while not self._stop.is_set():
            try:
                data, addr = self._sock.recvfrom(512)
            except socket.timeout:
                continue
            except OSError:
                break
            if data and DISCOVERY_MAGIC in data:
                try:
                    self._sock.sendto(payload, addr)
                except OSError:
                    pass

    def stop(self) -> None:
        self._stop.set()
        if self._sock is not None:
            try:
                self._sock.close()
            except OSError:
                pass
            self._sock = None


class PCVRAutoWatcher:
    """Sync this PC only after its owner explicitly opts in on the local dashboard."""

    def __init__(self, store: VRTimeStore, interval_sec: int = 20, enabled: bool = True) -> None:
        self.store = store
        self.interval_sec = max(5, interval_sec)
        self.available = enabled
        self._stop = threading.Event()
        self._wake = threading.Event()
        self._lock = threading.RLock()
        self._thread: threading.Thread | None = None
        self._reset()

    def _reset(self) -> None:
        self._last_sync_at_ms = 0
        self._last_log_sig: tuple[tuple[str, int, int], ...] | None = None
        self._sessions: dict[str, dict[str, Any]] = {}
        self._baselines: dict[str, dict[str, Any]] = {}
        self._live_games: list[str] = []
        self._pending_live = False
        self._last_error = ""

    def start(self) -> None:
        if self._thread is not None or not self.available:
            return
        self._thread = threading.Thread(target=self._loop, name="vrtime-pcvr-watcher", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()

    def set_enabled(self, enabled: bool, user_id: str) -> None:
        if not self.available or not user_id or user_id == LEGACY_USER_ID:
            raise PermissionError("本机 SteamVR 绑定不可用")
        with self._lock:
            target = self.store.resolve_auto_pcvr_user()
            if target and target["userId"] != user_id:
                raise PermissionError("请先使用原账号解除本机 SteamVR 绑定")
            if not enabled and not target:
                raise PermissionError("当前账号未绑定本机 SteamVR")
            if enabled and target:
                return
            self.store.set_setting("pcvr_bound_user_id", user_id if enabled else "")
            self._reset()
            self._wake.set()

    def status(self, user_id: str) -> dict[str, Any]:
        with self._lock:
            target = self.store.resolve_auto_pcvr_user() if self.available else None
            mine = target is not None and target["userId"] == user_id
            return {
                "available": self.available and (not target or mine),
                "bound": target is not None,
                "boundToMe": mine,
                "enabled": mine,
                "boundUser": target if mine else None,
                "liveGames": list(self._live_games) if mine else [],
                "lastSyncAtMs": self._last_sync_at_ms if mine else 0,
                "syncedSessionCount": len(self._sessions) if mine else 0,
                "intervalSec": self.interval_sec,
                "lastError": self._last_error if mine else "",
            }

    def _load_recover_module(self):
        tools_dir = str((BASE_DIR.parent / "tools").resolve())
        if tools_dir not in sys.path:
            sys.path.insert(0, tools_dir)
        import vrtime_recover  # type: ignore

        return vrtime_recover

    def run_tick(self, force: bool = False, user_id: str | None = None) -> dict[str, Any]:
        # A manual scan, an automatic tick and an unbind must never overlap.
        with self._lock:
            try:
                target = self.store.resolve_auto_pcvr_user() if self.available else None
                if user_id is not None and (not target or target["userId"] != user_id):
                    return {"skipped": "not_owner"}
                if not target:
                    return {"skipped": "no_bound_user" if self.available else "disabled"}
                return self._scan(target["userId"], force)
            except Exception as exc:
                self._last_log_sig = None
                self._last_error = str(exc)
                return {"error": self._last_error}

    def _scan(self, uid: str, force: bool) -> dict[str, Any]:
        recover = self._load_recover_module()
        sig = recover.pcvr_source_signature(recover.discover_steam_roots())
        if not force and not self._live_games and not self._pending_live and sig == self._last_log_sig:
            return {"skipped": "unchanged"}

        sessions, baselines, meta = recover.recover_all_local_pcvr(include_live=True)
        # updatedAtMs is generated at scan time. Keep every actual snapshot field,
        # including cumulativeMs and its coverage even when the remainder did not change.
        new_sessions = {s["sessionId"]: dict(s) for s in sessions}
        new_baselines = {
            b["baselineId"]: {k: v for k, v in b.items() if k != "updatedAtMs"}
            for b in baselines
        }
        changed_sessions = [s for sid, s in new_sessions.items() if self._sessions.get(sid) != s]
        changed_baselines = [b for bid, b in new_baselines.items() if self._baselines.get(bid) != b]
        accepted = accepted_baselines = conflicts = 0
        if changed_sessions or changed_baselines:
            res = self.store.push_sync(
                {
                    "device": {
                        "deviceId": "pc-steamvr",
                        "deviceName": "PCVR (SteamVR)",
                        "platform": "pcvr",
                        "appVersion": APP_VERSION,
                    },
                    "sessions": changed_sessions,
                    "baselines": changed_baselines,
                },
                user_id=uid,
            )
            accepted = res["accepted"]
            accepted_baselines = res["acceptedBaselines"]
            conflicts = res.get("conflicts", 0)
            # A conflict can be a deliberate deletion. Respect it, and retry invalid
            # or unacknowledged rows without advancing the in-memory checkpoint.
            acknowledged = accepted + accepted_baselines + conflicts
            if res.get("rejected") or acknowledged != len(changed_sessions) + len(changed_baselines):
                raise ValueError("SteamVR 数据未全部入库，将重试")

        self._sessions = new_sessions
        self._baselines = new_baselines
        self._last_log_sig = sig
        self._live_games = list(meta.get("liveGames") or [])
        self._pending_live = bool(meta.get("hasPendingLive"))
        self._last_sync_at_ms = now_ms()
        self._last_error = ""
        return {
            "acceptedSessions": accepted,
            "acceptedBaselines": accepted_baselines,
            "conflicts": conflicts,
            "activeDays": len({s.get("localDate") for s in sessions if s.get("localDate")}),
            "games": sorted({s["appName"] for s in sessions + baselines if s.get("appName")}),
            "meta": meta,
            "liveGames": self._live_games,
        }

    def _loop(self) -> None:
        self._wake.wait(timeout=2.0)
        while not self._stop.is_set():
            self._wake.clear()
            self.run_tick()
            self._wake.wait(timeout=self.interval_sec)


class VRTimeHTTPServer(ThreadingHTTPServer):
    # SO_REUSEADDR on Windows lets two live VRTime processes accept the same port.
    allow_reuse_address = os.name != "nt"

    def __init__(
        self,
        server_address: tuple[str, int],
        store: VRTimeStore,
        sync_token: str,
        emulator: EmulatorBridge | None = None,
        pcvr_watcher: PCVRAutoWatcher | None = None,
    ) -> None:
        self.store = store
        self.sync_token = sync_token
        public_url = os.environ.get("VRTIME_PUBLIC_URL", "").strip()
        try:
            self.public_url = normalize_origin(public_url) if public_url else ""
        except ValueError as exc:
            raise ValueError("VRTIME_PUBLIC_URL 必须填写 HTTP 或 HTTPS 服务根地址，如 https://vr.example.com") from exc
        self.emulator = emulator or EmulatorBridge(enabled=False)
        self.pcvr_watcher = pcvr_watcher
        super().__init__(server_address, VRTimeRequestHandler)


class VRTimeRequestHandler(BaseHTTPRequestHandler):
    server: VRTimeHTTPServer

    def log_message(self, format: str, *args: Any) -> None:
        if os.environ.get("VRTIME_QUIET_LOGS") == "1":
            return
        # A profile URL grants access. Don't keep working copies in the access log.
        message = re.sub(r"(/p/|/api/v1/public/)[A-Za-z0-9_-]+", r"\1[hidden]", format % args)
        sys.stderr.write(f"[VRTime] {self.address_string()} - {message}\n")

    def _send_cors_headers(self) -> None:
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")

    def _send_json(self, status: int, body: dict[str, Any] | list[Any]) -> None:
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self._send_bytes(status, raw, "application/json; charset=utf-8")

    def _send_share(self, settings: dict[str, Any]) -> None:
        if self.server.public_url:
            settings["publicUrl"] = self.server.public_url
        self._send_json(HTTPStatus.OK, settings)

    def _send_bytes(self, status: int, raw: bytes, content_type: str) -> None:
        self.send_response(status)
        self._send_cors_headers()
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Robots-Tag", "noindex")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _send_web_file(self, name: str, status: int = HTTPStatus.OK) -> None:
        path = WEB_DIR / name
        if not path.is_file():
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Dashboard asset not found"})
            return
        raw = path.read_bytes()
        self.send_response(status)
        content_type = WEB_ASSETS.get(name, "text/html")
        if not content_type.startswith("image/"):
            content_type += "; charset=utf-8"
        self.send_header("Content-Type", content_type)
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Cache-Control", "no-store" if name == "profile.html" else "no-cache")
        if name == "profile.html":
            self.send_header("X-Robots-Tag", "noindex, nofollow")
        if name == "sw.js":
            self.send_header("Service-Worker-Allowed", "/mobile/")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _extract_bearer(self) -> str:
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            return auth[len("Bearer ") :].strip()
        return ""

    def _resolve_user(self) -> dict[str, Any] | None:
        raw_token = self._extract_bearer()
        if not raw_token:
            return None
        user = self.server.store.authenticate_token(raw_token)
        if user:
            return user
        if self.server.sync_token and hmac.compare_digest(raw_token.encode(), self.server.sync_token.encode()):
            return self.server.store.get_legacy_user()
        return None

    def _require_user(self, path: str) -> dict[str, Any] | None:
        user = self._resolve_user()
        if not user:
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "请先登录账号或提供有效的登录凭证"})
            return None
        if user["isLegacy"] and path.startswith(("/api/v1/share", "/api/v1/me/profile")):
            self._send_json(HTTPStatus.FORBIDDEN, {"error": "请使用个人账号"})
            return None
        return user

    def _is_local_pcvr_request(self) -> bool:
        # A local reverse proxy also connects over loopback. Require a direct
        # dashboard host and reject forwarded and cross-origin browser requests.
        if not self.client_address or self.client_address[0] not in {"127.0.0.1", "::1"}:
            return False
        if any(h.lower().startswith("x-forwarded-") or h.lower() in {"forwarded", "x-real-ip", "via"}
               for h in self.headers):
            return False
        host = self.headers.get("Host", "").lower()
        port = self.server.server_port
        hosts = {"localhost", "127.0.0.1", "[::1]"}
        if host not in {f"{h}:{port}" for h in hosts} and not (port == 80 and host in hosts):
            return False
        origin = self.headers.get("Origin")
        return origin is None or origin.lower() == f"http://{host}"

    def _read_json_body(self) -> dict[str, Any]:
        length = int(self.headers.get("Content-Length") or 0)
        if length <= 0:
            return {}
        if length > 20 * 1024 * 1024:
            raise ValueError("Payload too large")
        raw = self.rfile.read(length)
        data = json.loads(raw.decode("utf-8"))
        if not isinstance(data, dict):
            raise ValueError("JSON body must be an object")
        return data

    def do_OPTIONS(self) -> None:
        self.send_response(HTTPStatus.NO_CONTENT)
        self._send_cors_headers()
        self.end_headers()

    def do_GET(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path
        calendar_route = path in {"/api/v1/me/profile", "/api/v1/me/profile/day",
                                  "/api/v1/stats/overview", "/api/v1/stats/day"}
        qs = parse_qs(parsed.query, keep_blank_values=calendar_route or path.startswith("/api/v1/public/")
                      or path == "/api/v1/leaderboard")

        if path in {"/leaderboard", "/leaderboard/"}:
            self._send_web_file("leaderboard.html")
            return

        if path == "/api/v1/leaderboard":
            game = qs.get("game")
            if game and (len(game) != 1 or not re.fullmatch(r"[0-9a-f]{24}", game[0])):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "游戏编号无效"})
                return
            result = self.server.store.leaderboard(game[0] if game else None)
            if result is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "该游戏暂无上榜记录"})
            else:
                self._send_json(HTTPStatus.OK, result)
            return

        if path in {"/", "/index.html", "/headset", "/headset/"}:
            self._send_web_file("index.html")
            return

        if path in {"/mobile", "/mobile/"}:
            self._send_web_file("mobile.html")
            return

        if path in {"/favicon.ico", "/apple-touch-icon.png"}:
            self._send_web_file(path[1:])
            return

        if path.startswith("/assets/") and path[8:] in WEB_ASSETS:
            self._send_web_file(path[8:])
            return

        if path.startswith("/p/"):
            token = path[3:]
            valid = re.fullmatch(r"[A-Za-z0-9_-]{32}", token) and self.server.store.has_share(token)
            self._send_web_file("profile.html", HTTPStatus.OK if valid else HTTPStatus.NOT_FOUND)
            return

        if path.startswith("/api/v1/public/"):
            match = re.fullmatch(r"/api/v1/public/([A-Za-z0-9_-]{32})(/day|/avatar)?", path)
            data = None
            if match and match[2] == "/avatar":
                avatar = self.server.store.get_public_avatar(match[1])
                if avatar is not None:
                    self._send_bytes(HTTPStatus.OK, avatar, "image/png")
                    return
            elif match:
                try:
                    year = _requested_year(qs)
                    date = None
                    if match[2]:
                        if len(qs.get("date", [])) != 1:
                            raise ValueError("请提供单个日期（YYYY-MM-DD）")
                        date = qs["date"][0]
                    data = self.server.store.get_public_profile(match[1], date, year)
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                    return
            if data is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "分享链接不存在或已失效"})
            else:
                self._send_json(HTTPStatus.OK, data)
            return

        if path in {"/emulator", "/emulator.html"}:
            if not self.server.emulator.enabled:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Emulator bridge disabled"})
                return
            self._send_web_file("emulator.html")
            return

        if path == "/api/v1/emulator/status":
            self._send_json(HTTPStatus.OK, self.server.emulator.status())
            return

        if path == "/api/v1/emulator/frame":
            if not self.server.emulator.enabled:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Emulator bridge disabled"})
                return
            try:
                png = self.server.emulator.capture_png()
                self.send_response(HTTPStatus.OK)
                self._send_cors_headers()
                self.send_header("Content-Type", "image/png")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Length", str(len(png)))
                self.end_headers()
                self.wfile.write(png)
            except Exception as exc:
                self._send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": str(exc)})
            return

        if path == "/api/v1/health":
            self._send_json(
                HTTPStatus.OK,
                {
                    "status": "ok",
                    "app": "VRTime",
                    "version": APP_VERSION,
                    "authModes": ["account"],
                    "syncVersion": 2,
                    "serverTimeMs": now_ms(),
                },
            )
            return

        if not path.startswith("/api/v1/"):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
            return

        user = self._require_user(path)
        if not user:
            return
        uid = user["userId"]

        try:
            annual = calendar_route and "calendar" in qs
            if annual and qs["calendar"] != ["annual"]:
                raise ValueError("请提供单个有效的日历范围")
            year = _requested_year(qs) if annual else None
            if annual and path.endswith("/day") and len(qs.get("date", [])) != 1:
                raise ValueError("请提供单个日期（YYYY-MM-DD）")
            if path == "/api/v1/share":
                self._send_share(self.server.store.get_share(uid))
            elif path == "/api/v1/share/visibility":
                self._send_json(HTTPStatus.OK, self.server.store.share_visibility(uid))
            elif path in {"/api/v1/me/profile", "/api/v1/me/profile/day"}:
                date = (qs.get("date") or [""])[0] if path.endswith("/day") else None
                self._send_json(HTTPStatus.OK, self.server.store.get_profile(
                    uid, user["displayName"], True, date, annual=annual, year=year,
                ))
            elif path == "/api/v1/auth/me":
                devices = self.server.store.list_devices(user_id=uid)
                self._send_json(HTTPStatus.OK, {"user": user, "deviceCount": len(devices)})
            elif path == "/api/v1/sync/pull":
                since = int((qs.get("since") or ["0"])[0])
                exclude = (qs.get("exclude_device") or [""])[0]
                revision = int(qs["sinceRevision"][0]) if "sinceRevision" in qs else None
                result = self.server.store.pull_sync(since, exclude, user_id=uid, since_revision=revision)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/baselines":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    {"baselines": self.server.store.list_baselines(platform=platform, category=category, user_id=uid)},
                )
            elif path == "/api/v1/games/aliases":
                self._send_json(HTTPStatus.OK, {"aliases": self.server.store.list_aliases(user_id=uid)})
            elif path == "/api/v1/export":
                fmt = (qs.get("format") or ["json"])[0]
                data, content_type, filename = self.server.store.export_sessions(fmt, user_id=uid)
                self.send_response(HTTPStatus.OK)
                self._send_cors_headers()
                self.send_header("Cache-Control", "no-store")
                self.send_header("Content-Type", content_type)
                self.send_header("Content-Disposition", f'attachment; filename="{filename}"')
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
            elif path == "/api/v1/stats/overview":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                days = int((qs.get("days") or ["182"])[0])
                self._send_json(
                    HTTPStatus.OK,
                    self.server.store.get_overview(platform=platform, category=category, days=days,
                                                   user_id=uid, annual=annual, year=year),
                )
            elif path == "/api/v1/stats/day":
                date_str = (qs.get("date") or [""])[0]
                if len(date_str) != 10:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Missing or invalid date (YYYY-MM-DD)"})
                    return
                through = ms_to_local_date(now_ms(), self.server.store.tz_offset_minutes) if annual else None
                if through:
                    _calendar_date(date_str, dt.date.fromisoformat(through), annual=True)
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    self.server.store.get_day_sessions(date_str, platform=platform, category=category, user_id=uid,
                                                      public_until=through),
                )
            elif path == "/api/v1/stats/apps":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                recent = qs.get("recent") == ["1"]
                apps = self.server.store.get_apps(platform, category, uid, include_recent=recent)
                result = {"apps": apps}
                if recent:
                    result["tzOffsetMinutes"] = self.server.store.tz_offset_minutes
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/devices":
                self._send_json(HTTPStatus.OK, {"devices": self.server.store.list_devices(user_id=uid)})
            elif path == "/api/v1/pcvr/watcher":
                watcher = self.server.pcvr_watcher
                if not watcher or user.get("isLegacy") or not self._is_local_pcvr_request():
                    self._send_json(HTTPStatus.OK, {"enabled": False, "available": False, "localOnly": True})
                else:
                    self._send_json(HTTPStatus.OK, watcher.status(uid))
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Endpoint not found"})
        except ValueError as exc:
            self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
        except Exception as exc:
            self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": str(exc)})

    def do_POST(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path

        if path.startswith("/api/v1/emulator/"):
            if not self.server.emulator.enabled:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Emulator bridge disabled"})
                return
            try:
                body = self._read_json_body()
                if path == "/api/v1/emulator/tap":
                    self.server.emulator.tap(int(body["x"]), int(body["y"]))
                elif path == "/api/v1/emulator/swipe":
                    self.server.emulator.swipe(
                        int(body["x1"]), int(body["y1"]),
                        int(body["x2"]), int(body["y2"]),
                        int(body.get("ms") or 240),
                    )
                elif path == "/api/v1/emulator/action":
                    self.server.emulator.action(str(body.get("action") or ""))
                else:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "Endpoint not found"})
                    return
                self._send_json(HTTPStatus.OK, {"ok": True})
            except Exception as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            return

        # Public Auth endpoints (direct account register / login)
        if path in {"/api/v1/auth/register", "/api/v1/auth/login"}:
            if path == "/api/v1/auth/register" and os.environ.get("VRTIME_ALLOW_REGISTRATION", "1") != "1":
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "该服务器已关闭注册，请使用已有账号登录"})
                return
            try:
                body = self._read_json_body()
                if path == "/api/v1/auth/register":
                    res = self.server.store.register_user(
                        username=str(body.get("username") or ""),
                        password=str(body.get("password") or ""),
                        email=str(body.get("email") or ""),
                        display_name=str(body.get("displayName") or ""),
                        client_type=str(body.get("clientType") or "web"),
                        device_id=str(body.get("deviceId") or ""),
                        device_name=str(body.get("deviceName") or ""),
                    )
                else:
                    res = self.server.store.login_user(
                        account=str(body.get("account") or body.get("username") or ""),
                        password=str(body.get("password") or ""),
                        client_type=str(body.get("clientType") or "web"),
                        device_id=str(body.get("deviceId") or ""),
                        device_name=str(body.get("deviceName") or ""),
                    )
                self._send_json(HTTPStatus.OK, res)
            except (ValueError, json.JSONDecodeError) as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            except Exception as exc:
                self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": str(exc)})
            return

        user = self._require_user(path)
        if not user:
            return
        uid = user["userId"]

        try:
            body = self._read_json_body()
            if path == "/api/v1/share":
                self._send_share(self.server.store.set_share(uid, body))
            elif path == "/api/v1/share/visibility":
                self._send_json(HTTPStatus.OK, self.server.store.share_visibility(uid, body))
            elif path == "/api/v1/share/private-import":
                result = self.server.store.push_sync(body, user_id=uid, importing=True, private_import=True)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/share/qr":
                share = self.server.store.get_share(uid)
                if not share["enabled"] or ("token" in body and body["token"] != share["token"]):
                    self._send_json(HTTPStatus.CONFLICT, {"error": "分享已关闭或链接已更换，请刷新后重试"})
                    return
                origin = self.server.public_url or body.get("origin")
                self._send_bytes(HTTPStatus.OK, qr_png(origin, share["token"]), "image/png")
            elif path == "/api/v1/auth/logout":
                self.server.store.revoke_token(self._extract_bearer())
                self._send_json(HTTPStatus.OK, {"ok": True})
            elif path == "/api/v1/games/aliases":
                items = body.get("aliases")
                if not isinstance(items, list):
                    items = [body]
                cnt = self.server.store.upsert_aliases(uid, items)
                self._send_json(HTTPStatus.OK, {"saved": cnt, "aliases": self.server.store.list_aliases(uid)})
            elif path == "/api/v1/sync/push":
                result = self.server.store.push_sync(body, user_id=uid)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/import":
                import_payload = {
                    "device": body.get("device") or {
                        "deviceId": "web-import",
                        "deviceName": "历史导入",
                        "platform": "android",
                        "appVersion": APP_VERSION,
                    },
                    "sessions": body.get("sessions") or [],
                    "baselines": body.get("baselines") or [],
                    "aliases": body.get("aliases") or [],
                }
                result = self.server.store.push_sync(import_payload, user_id=uid, importing=True)
                self._send_json(HTTPStatus.OK, result)
            elif path in {"/api/v1/pcvr/watcher", "/api/v1/pcvr/scan-local"}:
                watcher = self.server.pcvr_watcher
                if not watcher or not watcher.available or user.get("isLegacy") or not self._is_local_pcvr_request():
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "请在允许同步的本机打开 VRTime 并登录个人账号"})
                    return
                if path == "/api/v1/pcvr/watcher":
                    enabled = body.get("enabled")
                    if not isinstance(enabled, bool):
                        raise ValueError("请明确选择开启或关闭 SteamVR 同步")
                    try:
                        watcher.set_enabled(enabled, uid)
                    except PermissionError as exc:
                        self._send_json(HTTPStatus.FORBIDDEN, {"error": str(exc)})
                        return
                    self._send_json(HTTPStatus.OK, watcher.status(uid))
                else:
                    result = watcher.run_tick(force=True, user_id=uid)
                    if result.get("skipped") == "not_owner":
                        self._send_json(HTTPStatus.FORBIDDEN, {"error": "请先绑定本机 SteamVR"})
                    elif "error" in result:
                        self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, result)
                    else:
                        self._send_json(HTTPStatus.OK, result)
            else:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Endpoint not found"})
        except (ValueError, json.JSONDecodeError) as exc:
            self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
        except Exception as exc:
            self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": str(exc)})

    def do_DELETE(self) -> None:
        parsed = urlparse(self.path)
        path = parsed.path
        qs = parse_qs(parsed.query)

        user = self._require_user(path)
        if not user:
            return
        uid = user["userId"]

        if path == "/api/v1/share":
            self.server.store.revoke_share(uid)
            self._send_share({"enabled": False})
        elif path == "/api/v1/games/aliases":
            pkg = (qs.get("package") or [""])[0]
            removed = self.server.store.delete_alias(uid, pkg)
            self._send_json(HTTPStatus.OK, {"removed": removed, "aliases": self.server.store.list_aliases(uid)})
        else:
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Endpoint not found"})


def main() -> None:
    host = os.environ.get("VRTIME_HOST", "0.0.0.0")
    port = int(os.environ.get("VRTIME_PORT", "8787"))
    db_path = os.environ.get("VRTIME_DB_PATH", str(BASE_DIR / "data" / "vrtime.db"))
    sync_token = os.environ.get("VRTIME_SYNC_TOKEN", "").strip()
    tz_offset = parse_tz_offset_minutes(os.environ.get("VRTIME_TZ_OFFSET_MINUTES", "480"))

    store = VRTimeStore(db_path=db_path, tz_offset_minutes=tz_offset)
    enable_emu = os.environ.get("VRTIME_ENABLE_EMULATOR", "0") == "1"
    emulator = EmulatorBridge(enabled=enable_emu)

    auto_watch = os.environ.get("VRTIME_AUTO_PCVR_WATCH", "1") != "0"
    watch_interval = int(os.environ.get("VRTIME_PCVR_WATCH_INTERVAL", "20"))
    watcher = PCVRAutoWatcher(store=store, interval_sec=watch_interval, enabled=auto_watch)
    watcher.start()

    lan_discovery = None
    if os.environ.get("VRTIME_ENABLE_DISCOVERY", "1") == "1":
        discovery_port = int(os.environ.get("VRTIME_DISCOVERY_PORT", str(DEFAULT_DISCOVERY_PORT)))
        lan_discovery = LanDiscoveryResponder(http_port=port, discovery_port=discovery_port)

    httpd = VRTimeHTTPServer(
        (host, port),
        store=store,
        sync_token=sync_token,
        emulator=emulator,
        pcvr_watcher=watcher,
    )
    print(f"[VRTime] Server v{APP_VERSION} listening on http://{host}:{port}")
    if lan_discovery and lan_discovery.start():
        print(f"[VRTime] LAN Wi-Fi auto-discovery active on UDP :{lan_discovery.discovery_port}")
    if auto_watch and store.resolve_auto_pcvr_user():
        print(f"[VRTime] SteamVR auto-sync watcher active (every {watch_interval}s)")
    if enable_emu:
        print(f"[VRTime] Live Android Emulator view enabled at http://127.0.0.1:{port}/emulator")
    print(f"[VRTime] SQLite database: {db_path}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n[VRTime] Shutting down cleanly...")
    finally:
        watcher.stop()
        if lan_discovery:
            lan_discovery.stop()
        httpd.server_close()


if __name__ == "__main__":
    main()
