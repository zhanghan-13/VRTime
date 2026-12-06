#!/usr/bin/env python3
"""
VRTime Sync Server (v1.2.0)
Zero-dependency Python 3 + SQLite (WAL) backend for syncing VR playtime across
Meta Quest, PICO, and PCVR streaming companions.

Features:
- Multi-user account system (PBKDF2-SHA256 password hashing + hashed bearer tokens + strict per-user isolation)
- TV/VR-style 6-digit headset pairing flow (start -> web confirm -> headset auto-login)
- Cross-platform game unification (Quest + PICO + Steam/PCVR merged into one game with per-platform breakdown)
- Dual-layer history: exact play_sessions (heatmap) + legacy_baselines (multi-year totals)
- Backward-compatible legacy VRTIME_SYNC_TOKEN support for local demo & CLI tools
"""

from __future__ import annotations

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
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlparse

APP_VERSION = "1.3.0"
DISCOVERY_MAGIC = b"VRTIME_DISCOVER_V1"
DEFAULT_DISCOVERY_PORT = 8788
BASE_DIR = Path(__file__).resolve().parent
WEB_DIR = BASE_DIR / "web"

LEGACY_USER_ID = "legacy-default"
PBKDF2_ITERATIONS = 200_000
PAIRING_TTL_MS = 10 * 60 * 1000  # 10 minutes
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


def now_ms() -> int:
    return int(time.time() * 1000)


def parse_tz_offset_minutes(raw: str | None) -> int:
    try:
        return int(raw) if raw is not None else 480  # Default UTC+8 (Asia/Shanghai)
    except ValueError:
        return 480


def ms_to_local_date(timestamp_ms: int, tz_offset_minutes: int = 480) -> str:
    tz = dt.timezone(dt.timedelta(minutes=tz_offset_minutes))
    return dt.datetime.fromtimestamp(timestamp_ms / 1000.0, tz=tz).strftime("%Y-%m-%d")


def ms_to_local_datetime(timestamp_ms: int, tz_offset_minutes: int = 480) -> str:
    tz = dt.timezone(dt.timedelta(minutes=tz_offset_minutes))
    return dt.datetime.fromtimestamp(timestamp_ms / 1000.0, tz=tz).strftime("%Y-%m-%d %H:%M:%S")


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


def format_pairing_code(code: str) -> str:
    digits = re.sub(r"\D", "", code)
    if len(digits) == 6:
        return f"{digits[:3]}-{digits[3:]}"
    return digits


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

            # Ensure legacy default user exists for backward-compatible VRTIME_SYNC_TOKEN
            conn.execute(
                """
                INSERT OR IGNORE INTO users (user_id, username, email, display_name, password_hash, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                (LEGACY_USER_ID, "local-demo", "", "本地同步空间", "disabled", now_ms()),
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
        if clean_user == "local-demo":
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

    # ------------------------------------------------------------------
    # 6-Digit VR Headset Pairing Flow (Scheme A)
    # ------------------------------------------------------------------
    def start_pairing(self, device_id: str, device_name: str, platform: str) -> dict[str, Any]:
        dev_id = device_id.strip()[:80]
        if not dev_id:
            raise ValueError("Missing deviceId")
        dev_name = (device_name.strip() or dev_id)[:80]
        plat = platform.strip().lower()
        if plat not in {"quest", "pico", "pcvr", "android"}:
            plat = "android"

        ts = now_ms()
        expires = ts + PAIRING_TTL_MS
        poll_secret = secrets.token_urlsafe(24)

        with self._lock, self._connect() as conn:
            # Clean expired codes
            conn.execute("DELETE FROM pairing_codes WHERE expires_at_ms < ?", (ts,))
            # Also clear any previous pending code from the same device
            conn.execute("DELETE FROM pairing_codes WHERE device_id = ? AND status = 'pending'", (dev_id,))

            code = ""
            for _ in range(20):
                candidate = f"{secrets.randbelow(900000) + 100000:06d}"
                exists = conn.execute("SELECT 1 FROM pairing_codes WHERE code = ?", (candidate,)).fetchone()
                if not exists:
                    code = candidate
                    break
            if not code:
                raise RuntimeError("无法生成配对码，请重试")

            conn.execute(
                """
                INSERT INTO pairing_codes (
                    code, poll_secret, device_id, device_name, platform,
                    status, approved_user_id, issued_token, created_at_ms, expires_at_ms
                ) VALUES (?, ?, ?, ?, ?, 'pending', '', '', ?, ?)
                """,
                (code, poll_secret, dev_id, dev_name, plat, ts, expires),
            )

        return {
            "code": code,
            "formattedCode": format_pairing_code(code),
            "pollSecret": poll_secret,
            "expiresAtMs": expires,
            "expiresInSec": PAIRING_TTL_MS // 1000,
        }

    def confirm_pairing(self, user_id: str, raw_code: str) -> dict[str, Any]:
        code = re.sub(r"\D", "", raw_code or "")
        if len(code) != 6:
            raise ValueError("请输入头显上显示的 6 位数字配对码")

        ts = now_ms()
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM pairing_codes WHERE code = ?", (code,)).fetchone()
            if not row:
                raise ValueError("配对码无效或不存在，请检查后重试")
            if row["expires_at_ms"] < ts:
                conn.execute("UPDATE pairing_codes SET status = 'expired' WHERE code = ?", (code,))
                raise ValueError("配对码已过期，请在头显上重新获取")
            if row["status"] != "pending":
                raise ValueError("该配对码已被使用")

            token = self._issue_token(
                conn,
                user_id=user_id,
                client_type="headset",
                device_id=row["device_id"],
                device_name=row["device_name"],
            )
            conn.execute(
                """
                UPDATE pairing_codes
                SET status = 'approved', approved_user_id = ?, issued_token = ?
                WHERE code = ?
                """,
                (user_id, token, code),
            )
            # Register device immediately under this account
            conn.execute(
                """
                INSERT INTO devices (user_id, device_id, device_name, platform, app_version, last_sync_at_ms, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(user_id, device_id) DO UPDATE SET
                    device_name = excluded.device_name,
                    platform = excluded.platform,
                    last_sync_at_ms = excluded.last_sync_at_ms
                """,
                (user_id, row["device_id"], row["device_name"], row["platform"], APP_VERSION, ts, ts),
            )

        return {
            "ok": True,
            "device": {
                "deviceId": row["device_id"],
                "deviceName": row["device_name"],
                "platform": row["platform"],
            },
        }

    def poll_pairing(self, poll_secret: str) -> dict[str, Any]:
        secret = (poll_secret or "").strip()
        if not secret:
            raise ValueError("Missing poll secret")

        ts = now_ms()
        with self._lock, self._connect() as conn:
            row = conn.execute("SELECT * FROM pairing_codes WHERE poll_secret = ?", (secret,)).fetchone()
            if not row:
                return {"status": "expired"}
            if row["expires_at_ms"] < ts and row["status"] == "pending":
                conn.execute("UPDATE pairing_codes SET status = 'expired' WHERE poll_secret = ?", (secret,))
                return {"status": "expired"}
            if row["status"] == "pending":
                return {
                    "status": "pending",
                    "code": row["code"],
                    "formattedCode": format_pairing_code(row["code"]),
                    "expiresAtMs": row["expires_at_ms"],
                }
            if row["status"] == "approved" and row["issued_token"]:
                token = row["issued_token"]
                user_row = conn.execute(
                    "SELECT * FROM users WHERE user_id = ?", (row["approved_user_id"],)
                ).fetchone()
                # One-time token pickup: wipe plaintext token from pairing table immediately
                conn.execute(
                    "UPDATE pairing_codes SET status = 'consumed', issued_token = '' WHERE poll_secret = ?",
                    (secret,),
                )
                return {
                    "status": "approved",
                    "token": token,
                    "user": self._row_to_user(user_row) if user_row else None,
                }
            return {"status": row["status"]}

    # ------------------------------------------------------------------
    # Custom Cross-Platform Game Aliases (per user)
    # ------------------------------------------------------------------
    def list_aliases(self, user_id: str) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? ORDER BY updated_at_ms DESC",
                (user_id,),
            ).fetchall()
        return [
            {
                "packageName": r["package_name"],
                "canonicalId": r["canonical_id"],
                "displayName": r["display_name"],
                "updatedAtMs": r["updated_at_ms"],
            }
            for r in rows
        ]

    def _get_alias_map(self, conn: sqlite3.Connection, user_id: str) -> dict[str, tuple[str, str]]:
        rows = conn.execute(
            "SELECT package_name, canonical_id, display_name FROM game_aliases WHERE user_id = ?",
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
        """
        Resolve which local user receives automatic PCVR SteamVR background syncs:
        1. Explicit `pcvr_auto_user_id` bound when the user logs in / pairs / scans on localhost.
        2. Fallback: if this personal PC server has exactly ONE registered formal account, auto-bind it!
        """
        with self._lock, self._connect() as conn:
            row = conn.execute(
                "SELECT value FROM server_settings WHERE key = 'pcvr_auto_user_id'"
            ).fetchone()
            if row and row["value"]:
                u = conn.execute(
                    "SELECT user_id, username, display_name FROM users WHERE user_id = ?",
                    (row["value"],),
                ).fetchone()
                if u:
                    return {"userId": u["user_id"], "username": u["username"], "displayName": u["display_name"]}
            formal_users = conn.execute(
                "SELECT user_id, username, display_name FROM users WHERE user_id != ?",
                (LEGACY_USER_ID,),
            ).fetchall()
            if len(formal_users) == 1:
                u = formal_users[0]
                return {"userId": u["user_id"], "username": u["username"], "displayName": u["display_name"]}
        return None

    def upsert_aliases(self, user_id: str, items: list[dict[str, Any]]) -> int:
        ts = now_ms()
        count = 0
        with self._lock, self._connect() as conn:
            for item in items:
                pkg = str(item.get("packageName") or "").strip().lower()
                cid = str(item.get("canonicalId") or "").strip()
                dname = str(item.get("displayName") or "").strip()[:120]
                if not pkg or not cid or not dname:
                    continue
                conn.execute(
                    """
                    INSERT INTO game_aliases (user_id, package_name, canonical_id, display_name, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(user_id, package_name) DO UPDATE SET
                        canonical_id = excluded.canonical_id,
                        display_name = excluded.display_name,
                        updated_at_ms = excluded.updated_at_ms
                    """,
                    (user_id, pkg, cid, dname, ts),
                )
                count += 1
        return count

    def delete_alias(self, user_id: str, package_name: str) -> int:
        pkg = package_name.strip().lower()
        if not pkg:
            return 0
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "DELETE FROM game_aliases WHERE user_id = ? AND package_name = ?",
                (user_id, pkg),
            )
            return cur.rowcount

    # ------------------------------------------------------------------
    # Multi-User Sync & Data Operations
    # ------------------------------------------------------------------
    def push_sync(self, payload: dict[str, Any], user_id: str = LEGACY_USER_ID) -> dict[str, Any]:
        server_now = now_ms()
        device = payload.get("device") or {}
        device_id = str(device.get("deviceId") or payload.get("deviceId") or "").strip()
        if not device_id:
            raise ValueError("Missing required field: device.deviceId")

        device_name = str(device.get("deviceName") or device_id).strip()[:80]
        platform = str(device.get("platform") or "android").strip().lower()
        if platform not in {"quest", "pico", "pcvr", "android"}:
            platform = "android"
        app_version = str(device.get("appVersion") or "").strip()[:32]

        sessions = payload.get("sessions") or []
        if not isinstance(sessions, list):
            raise ValueError("Field 'sessions' must be a list")

        baselines = payload.get("baselines") or []
        if not isinstance(baselines, list):
            raise ValueError("Field 'baselines' must be a list")

        aliases = payload.get("aliases") or []
        if not isinstance(aliases, list):
            aliases = []

        accepted = 0
        accepted_baselines = 0
        accepted_aliases = 0
        with self._lock, self._connect() as conn:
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
                (user_id, device_id, device_name, platform, app_version, server_now, server_now),
            )

            for item in sessions:
                if not isinstance(item, dict):
                    continue
                session_id = str(item.get("sessionId") or "").strip()
                package_name = str(item.get("packageName") or "").strip()
                if not session_id or not package_name:
                    continue

                start_ms = int(item.get("startTimeMs") or 0)
                end_ms = int(item.get("endTimeMs") or start_ms)
                duration_ms = int(item.get("durationMs") or max(0, end_ms - start_ms))
                if start_ms <= 0 or duration_ms <= 0:
                    continue
                if end_ms < start_ms:
                    end_ms = start_ms + duration_ms

                s_device_id = str(item.get("deviceId") or device_id).strip()
                s_device_name = str(item.get("deviceName") or device_name).strip()[:80]
                s_platform = str(item.get("platform") or platform).strip().lower()
                if s_platform not in {"quest", "pico", "pcvr", "android"}:
                    s_platform = platform

                app_name = str(item.get("appName") or package_name).strip()[:120]
                category = str(item.get("category") or "standalone").strip().lower()
                if category not in {"standalone", "streaming"}:
                    category = "standalone"

                local_date = str(item.get("localDate") or "").strip()
                if len(local_date) != 10:
                    local_date = ms_to_local_date(start_ms, self.tz_offset_minutes)

                streaming_client = str(item.get("streamingClient") or "").strip()[:80]
                deleted = 1 if item.get("deleted") else 0

                conn.execute(
                    """
                    INSERT INTO play_sessions (
                        user_id, session_id, device_id, device_name, platform, package_name,
                        app_name, category, start_time_ms, end_time_ms, duration_ms,
                        local_date, streaming_client, updated_at_ms, deleted
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(user_id, session_id) DO UPDATE SET
                        device_name = excluded.device_name,
                        platform = excluded.platform,
                        app_name = excluded.app_name,
                        category = excluded.category,
                        end_time_ms = MAX(play_sessions.end_time_ms, excluded.end_time_ms),
                        duration_ms = MAX(play_sessions.duration_ms, excluded.duration_ms),
                        local_date = excluded.local_date,
                        streaming_client = excluded.streaming_client,
                        updated_at_ms = excluded.updated_at_ms,
                        deleted = excluded.deleted
                    """,
                    (
                        user_id,
                        session_id,
                        s_device_id,
                        s_device_name,
                        s_platform,
                        package_name,
                        app_name,
                        category,
                        start_ms,
                        end_ms,
                        duration_ms,
                        local_date,
                        streaming_client,
                        server_now,
                        deleted,
                    ),
                )
                accepted += 1

            for b in baselines:
                if not isinstance(b, dict):
                    continue
                baseline_id = str(b.get("baselineId") or "").strip()
                package_name = str(b.get("packageName") or "").strip()
                if not baseline_id or not package_name:
                    continue
                duration_ms = int(b.get("durationMs") or 0)
                deleted = 1 if b.get("deleted") else 0
                if duration_ms <= 0 and not deleted:
                    continue

                b_platform = str(b.get("platform") or platform).strip().lower()
                if b_platform not in {"quest", "pico", "pcvr", "android"}:
                    b_platform = platform
                app_name = str(b.get("appName") or package_name).strip()[:120]
                category = str(b.get("category") or "standalone").strip().lower()
                if category not in {"standalone", "streaming"}:
                    category = "standalone"
                source = str(b.get("source") or "manual").strip()[:48]
                note = str(b.get("note") or "").strip()[:200]

                conn.execute(
                    """
                    INSERT INTO legacy_baselines (
                        user_id, baseline_id, platform, package_name, app_name, category,
                        duration_ms, source, note, updated_at_ms, deleted
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(user_id, baseline_id) DO UPDATE SET
                        platform = excluded.platform,
                        package_name = excluded.package_name,
                        app_name = excluded.app_name,
                        category = excluded.category,
                        duration_ms = excluded.duration_ms,
                        source = excluded.source,
                        note = excluded.note,
                        updated_at_ms = excluded.updated_at_ms,
                        deleted = excluded.deleted
                    """,
                    (
                        user_id,
                        baseline_id,
                        b_platform,
                        package_name,
                        app_name,
                        category,
                        max(0, duration_ms),
                        source,
                        note,
                        server_now,
                        deleted,
                    ),
                )
                accepted_baselines += 1

            for a in aliases:
                if not isinstance(a, dict):
                    continue
                pkg = str(a.get("packageName") or "").strip().lower()
                cid = str(a.get("canonicalId") or "").strip()
                dname = str(a.get("displayName") or "").strip()[:120]
                if not pkg or not cid or not dname:
                    continue
                conn.execute(
                    """
                    INSERT INTO game_aliases (user_id, package_name, canonical_id, display_name, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(user_id, package_name) DO UPDATE SET
                        canonical_id = excluded.canonical_id,
                        display_name = excluded.display_name,
                        updated_at_ms = excluded.updated_at_ms
                    """,
                    (user_id, pkg, cid, dname, server_now),
                )
                accepted_aliases += 1

        return {
            "accepted": accepted,
            "acceptedBaselines": accepted_baselines,
            "acceptedAliases": accepted_aliases,
            "serverTimeMs": server_now,
        }

    def pull_sync(
        self,
        since_ms: int = 0,
        exclude_device: str = "",
        user_id: str = LEGACY_USER_ID,
    ) -> dict[str, Any]:
        server_now = now_ms()
        with self._lock, self._connect() as conn:
            if exclude_device:
                rows = conn.execute(
                    """
                    SELECT * FROM play_sessions
                    WHERE user_id = ? AND updated_at_ms > ? AND device_id != ?
                    ORDER BY start_time_ms ASC
                    """,
                    (user_id, since_ms, exclude_device),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT * FROM play_sessions
                    WHERE user_id = ? AND updated_at_ms > ?
                    ORDER BY start_time_ms ASC
                    """,
                    (user_id, since_ms),
                ).fetchall()

            baseline_rows = conn.execute(
                """
                SELECT * FROM legacy_baselines
                WHERE user_id = ? AND updated_at_ms > ?
                ORDER BY updated_at_ms ASC
                """,
                (user_id, since_ms),
            ).fetchall()

            dev_rows = conn.execute(
                "SELECT * FROM devices WHERE user_id = ? ORDER BY last_sync_at_ms DESC",
                (user_id,),
            ).fetchall()

            alias_rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? ORDER BY updated_at_ms ASC",
                (user_id,),
            ).fetchall()

        return {
            "serverTimeMs": server_now,
            "sessions": [self._row_to_session(r) for r in rows],
            "baselines": [self._row_to_baseline(r) for r in baseline_rows],
            "devices": [self._row_to_device(r) for r in dev_rows],
            "aliases": [
                {
                    "packageName": r["package_name"],
                    "canonicalId": r["canonical_id"],
                    "displayName": r["display_name"],
                    "updatedAtMs": r["updated_at_ms"],
                }
                for r in alias_rows
            ],
        }

    def _build_filter_sql(
        self, user_id: str, platform: str, category: str
    ) -> tuple[str, list[Any]]:
        clauses = ["user_id = ?", "deleted = 0"]
        params: list[Any] = [user_id]
        if platform and platform != "all":
            clauses.append("platform = ?")
            params.append(platform.lower())
        if category and category != "all":
            clauses.append("category = ?")
            params.append(category.lower())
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
                "SELECT * FROM legacy_baselines WHERE user_id = ? AND deleted = 0 ORDER BY duration_ms DESC",
                (user_id,),
            ).fetchall()
            alias_rows = conn.execute(
                "SELECT * FROM game_aliases WHERE user_id = ? ORDER BY updated_at_ms ASC",
                (user_id,),
            ).fetchall()
        sessions = [self._row_to_session(r) for r in rows]
        baselines = [self._row_to_baseline(r) for r in base_rows]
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

    def list_devices(self, user_id: str = LEGACY_USER_ID) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT d.*,
                       COUNT(CASE WHEN s.deleted = 0 THEN 1 END) AS session_count,
                       COALESCE(SUM(CASE WHEN s.deleted = 0 THEN s.duration_ms ELSE 0 END), 0) AS total_duration_ms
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
    def _effective_sessions_for_totals(cls, sessions: list[dict[str, Any]]) -> list[dict[str, Any]]:
        """
        Mirrors Android `SessionAggregator.effectiveSessionsForTotals`:
        When headset streaming-transport sessions (e.g. PICO 互联, Virtual Desktop) overlap
        with concrete PCVR game sessions (`platform == 'pcvr'`), deduct the overlapped time
        from the transport session so total VR duration is never double-counted.
        """
        pcvr_ivs = sorted(
            (int(s["startTimeMs"]), int(s["endTimeMs"]))
            for s in sessions
            if s.get("platform") == "pcvr" and int(s["endTimeMs"]) > int(s["startTimeMs"])
        )
        if not pcvr_ivs:
            return sessions
        merged_pcvr: list[tuple[int, int]] = []
        for iv_s, iv_e in pcvr_ivs:
            if merged_pcvr and iv_s <= merged_pcvr[-1][1]:
                merged_pcvr[-1] = (merged_pcvr[-1][0], max(merged_pcvr[-1][1], iv_e))
            else:
                merged_pcvr.append((iv_s, iv_e))

        out: list[dict[str, Any]] = []
        for s in sessions:
            if not cls._is_streaming_transport(s):
                out.append(s)
                continue
            s_start = int(s["startTimeMs"])
            s_end = int(s["endTimeMs"])
            span_ms = max(1, s_end - s_start)
            overlap_ms = 0
            for p_start, p_end in merged_pcvr:
                if p_end <= s_start:
                    continue
                if p_start >= s_end:
                    break
                overlap_ms += max(0, min(s_end, p_end) - max(s_start, p_start))
            if overlap_ms <= 0:
                out.append(s)
            else:
                uncovered_ratio = max(0.0, min(1.0, 1.0 - overlap_ms / float(span_ms)))
                rem_ms = int(int(s["durationMs"]) * uncovered_ratio)
                if rem_ms >= 60_000 and uncovered_ratio >= 0.25:
                    adj = dict(s)
                    adj["durationMs"] = rem_ms
                    out.append(adj)
        return out

    def get_overview(
        self,
        platform: str = "all",
        category: str = "all",
        days: int = 182,
        today_override: str | None = None,
        user_id: str = LEGACY_USER_ID,
    ) -> dict[str, Any]:
        days = max(7, min(days, 366))
        today_str = today_override or ms_to_local_date(now_ms(), self.tz_offset_minutes)
        today_date = dt.date.fromisoformat(today_str)
        start_date = today_date - dt.timedelta(days=days - 1)
        start_str = start_date.isoformat()
        week_start_str = (today_date - dt.timedelta(days=6)).isoformat()

        where_sql, params = self._build_filter_sql(user_id, platform, category)

        with self._lock, self._connect() as conn:
            raw_session_rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql}
                ORDER BY start_time_ms ASC
                """,
                params,
            ).fetchall()
            raw_baseline_rows = conn.execute(
                f"""
                SELECT * FROM legacy_baselines
                WHERE {where_sql}
                """,
                params,
            ).fetchall()

        all_sessions = self._effective_sessions_for_totals(
            [self._row_to_session(r) for r in raw_session_rows]
        )
        all_baselines = [self._row_to_baseline(r) for r in raw_baseline_rows]

        day_map: dict[str, dict[str, Any]] = {}
        window_ms = 0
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
            if start_str <= d_str <= today_str:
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
                window_ms += dur
                if d_str >= week_start_str:
                    last7_ms += dur

        today_bucket = day_map.get(
            today_str,
            {"date": today_str, "totalMs": 0, "standaloneMs": 0, "streamingMs": 0, "sessionCount": 0},
        )

        longest_streak = 0
        running = 0
        for i in range(days):
            d = (start_date + dt.timedelta(days=i)).isoformat()
            if d in day_map and day_map[d]["totalMs"] > 0:
                running += 1
                longest_streak = max(longest_streak, running)
            else:
                running = 0
        current_streak = running
        if current_streak == 0:
            y_running = 0
            for i in range(days - 2, -1, -1):
                d = (start_date + dt.timedelta(days=i)).isoformat()
                if d in day_map and day_map[d]["totalMs"] > 0:
                    y_running += 1
                else:
                    break
            current_streak = y_running

        pcvr_game_total_ms = sum(
            int(s["durationMs"]) for s in all_sessions if s["platform"] == "pcvr"
        ) + sum(int(b["durationMs"]) for b in all_baselines if b["platform"] == "pcvr")
        transport_legacy_ms = sum(
            int(b["durationMs"]) for b in all_baselines if self._is_streaming_transport(b)
        )
        non_transport_legacy_ms = sum(
            int(b["durationMs"]) for b in all_baselines if not self._is_streaming_transport(b)
        )
        effective_transport_legacy_ms = max(0, transport_legacy_ms - pcvr_game_total_ms)
        legacy_ms = non_transport_legacy_ms + effective_transport_legacy_ms
        non_transport_legacy_stream_ms = sum(
            int(b["durationMs"])
            for b in all_baselines
            if not self._is_streaming_transport(b) and b["category"] == "streaming"
        )
        lifetime_ms = exact_all_ms + legacy_ms
        lifetime_stream_ms = exact_stream_ms + non_transport_legacy_stream_ms + effective_transport_legacy_ms
        streaming_share = round((lifetime_stream_ms / lifetime_ms) * 100) if lifetime_ms > 0 else 0

        top_apps = self.get_apps(platform=platform, category=category, user_id=user_id)[:8]

        return {
            "today": today_str,
            "startDate": start_str,
            "days": days,
            "summary": {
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
                "activeDays": len(day_map),
                "currentStreak": current_streak,
                "longestStreak": longest_streak,
            },
            "heatmap": [day_map[k] for k in sorted(day_map.keys())],
            "topApps": top_apps,
            "devices": self.list_devices(user_id=user_id),
        }

    def get_day_sessions(
        self,
        date_str: str,
        platform: str = "all",
        category: str = "all",
        user_id: str = LEGACY_USER_ID,
    ) -> dict[str, Any]:
        where_sql, params = self._build_filter_sql(user_id, platform, category)
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql} AND local_date = ?
                ORDER BY start_time_ms ASC
                """,
                [*params, date_str],
            ).fetchall()
        sessions = self._effective_sessions_for_totals([self._row_to_session(r) for r in rows])
        total_ms = sum(s["durationMs"] for s in sessions)
        streaming_ms = sum(s["durationMs"] for s in sessions if s["category"] == "streaming")
        return {
            "date": date_str,
            "totalMs": total_ms,
            "standaloneMs": total_ms - streaming_ms,
            "streamingMs": streaming_ms,
            "sessions": sessions,
        }

    def get_apps(
        self,
        platform: str = "all",
        category: str = "all",
        user_id: str = LEGACY_USER_ID,
    ) -> list[dict[str, Any]]:
        """
        Return cross-platform unified app stats:
        Merges identical games across Quest, PICO, and PCVR/Steam via custom aliases,
        built-in cross-platform catalog, and normalized title matching, and avoids double-counting
        streaming transport sessions already covered by concrete PCVR games.
        """
        where_sql, params = self._build_filter_sql(user_id, platform, category)
        with self._lock, self._connect() as conn:
            custom_aliases = self._get_alias_map(conn, user_id)
            raw_session_rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql}
                ORDER BY start_time_ms ASC
                """,
                params,
            ).fetchall()

            baseline_rows = conn.execute(
                f"""
                SELECT package_name,
                       MAX(app_name) AS app_name,
                       MAX(category) AS category,
                       SUM(duration_ms) AS legacy_ms,
                       SUM(CASE WHEN platform = 'quest' THEN duration_ms ELSE 0 END) AS quest_ms,
                       SUM(CASE WHEN platform = 'pico' THEN duration_ms ELSE 0 END) AS pico_ms,
                       SUM(CASE WHEN platform = 'pcvr' THEN duration_ms ELSE 0 END) AS pcvr_ms,
                       SUM(CASE WHEN platform = 'android' THEN duration_ms ELSE 0 END) AS android_ms
                FROM legacy_baselines
                WHERE {where_sql}
                GROUP BY package_name
                """,
                params,
            ).fetchall()

        effective_sessions = self._effective_sessions_for_totals(
            [self._row_to_session(r) for r in raw_session_rows]
        )

        # First pass: resolve canonical key per package & index by normalized title for fallback merging
        title_to_cid: dict[str, str] = {}
        merged: dict[str, dict[str, Any]] = {}

        def resolve_group(pkg: str, app_name: str) -> tuple[str, str, bool]:
            cid, cname, is_custom = resolve_canonical_game(pkg, app_name, custom_aliases)
            norm = normalize_title_key(cname)
            if cid.startswith("pkg:") and len(norm) >= 3 and norm in title_to_cid:
                existing_cid = title_to_cid[norm]
                return existing_cid, merged[existing_cid]["appName"], False
            if len(norm) >= 3 and norm not in title_to_cid:
                title_to_cid[norm] = cid
            return cid, cname, is_custom

        def ensure_bucket(cid: str, pkg: str, display_name: str, cat: str, is_custom: bool) -> dict[str, Any]:
            if cid not in merged:
                merged[cid] = {
                    "canonicalId": cid,
                    "packageName": pkg,
                    "packages": [],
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
            cur = merged[cid]
            if pkg not in cur["packages"]:
                cur["packages"].append(pkg)
            if is_custom:
                cur["isCustomMerged"] = True
            return cur

        for s in effective_sessions:
            pkg = s["packageName"]
            cid, cname, is_custom = resolve_group(pkg, s["appName"])
            cat = s["category"]
            cur = ensure_bucket(cid, pkg, cname, cat, is_custom)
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
            if d_str and (not cur["firstDate"] or d_str < cur["firstDate"]):
                cur["firstDate"] = d_str
            if d_str and (not cur["lastDate"] or d_str > cur["lastDate"]):
                cur["lastDate"] = d_str

        for r in baseline_rows:
            pkg = r["package_name"]
            cid, cname, is_custom = resolve_group(pkg, r["app_name"])
            cat = r["category"]
            cur = ensure_bucket(cid, pkg, cname, cat, is_custom)
            legacy_ms = int(r["legacy_ms"] or 0)
            cur["legacyMs"] += legacy_ms
            cur["totalMs"] += legacy_ms
            cur["questMs"] += int(r["quest_ms"] or 0)
            cur["picoMs"] += int(r["pico_ms"] or 0)
            cur["pcvrMs"] += int(r["pcvr_ms"] or 0)
            cur["androidMs"] += int(r["android_ms"] or 0)
            if cat == "streaming":
                cur["streamingMs"] += legacy_ms
            else:
                cur["standaloneMs"] += legacy_ms

        results: list[dict[str, Any]] = []
        for cur in merged.values():
            plat_count = sum(1 for v in (cur["questMs"], cur["picoMs"], cur["pcvrMs"], cur["androidMs"]) if v > 0)
            cur["platformCount"] = plat_count
            if not cur["lastDate"]:
                cur["lastDate"] = "历史存量"
            # Dominant category: pure streaming apps stay 'streaming'; cross-platform games with standalone + PCVR
            # show 'streaming' only if streaming accounts for 100% of total time
            cur["category"] = "streaming" if (cur["streamingMs"] > 0 and cur["standaloneMs"] == 0) else "standalone"
            results.append(cur)

        return sorted(results, key=lambda x: x["totalMs"], reverse=True)

    def seed_demo_data(self, days: int = 182, user_id: str = LEGACY_USER_ID) -> dict[str, Any]:
        rng = random.Random(20261204)
        today_str = ms_to_local_date(now_ms(), self.tz_offset_minutes)
        today = dt.date.fromisoformat(today_str)
        tz = dt.timezone(dt.timedelta(minutes=self.tz_offset_minutes))

        # Use authentic platform-specific package names so cross-platform unification shines!
        apps = [
            ("com.beatgames.beatsaber", "com.beatgames.beatsaber", "Beat Saber", "standalone", ["quest", "pico"], ""),
            ("com.VirtualDesktop.Android", "com.VirtualDesktop.Android", "Virtual Desktop", "streaming", ["quest", "pico"], "Virtual Desktop"),
            ("com.picovr.picostreamassistant", "com.picovr.picostreamassistant", "PICO 互联", "streaming", ["pico"], "PICO 互联"),
            ("com.valvesoftware.steamlinkvr", "com.valvesoftware.steamlinkvr", "Steam Link", "streaming", ["quest"], "Steam Link"),
            ("com.vrchat.oculus.quest", "com.vrchat.pico", "VRChat", "standalone", ["quest", "pico"], ""),
            ("com.oculus.xrstreamingclient", "com.oculus.xrstreamingclient", "Meta Quest Air Link", "streaming", ["quest"], "Air Link"),
            ("quest.eleven.forfunlabs", "com.forfunlabs.eleven", "Eleven Table Tennis", "standalone", ["quest", "pico"], ""),
            ("com.Sanzaru.Wrath2", "com.Sanzaru.Wrath2", "Asgard's Wrath 2", "standalone", ["quest"], ""),
        ]

        quest_sessions: list[dict[str, Any]] = []
        pico_sessions: list[dict[str, Any]] = []

        for offset in range(days - 1, -1, -1):
            day = today - dt.timedelta(days=offset)
            is_weekend = day.weekday() >= 5
            chance = 1.0 if offset < 7 else (0.82 if is_weekend else 0.52)
            if rng.random() > chance:
                continue

            count = 3 if offset == 0 else rng.randint(1, 3 if is_weekend else 2)
            hour = rng.randint(14, 17) if is_weekend else rng.randint(19, 21)
            minute = rng.randint(0, 45)

            for k in range(count):
                q_pkg, p_pkg, name, cat, plats, stream_client = (
                    apps[k] if offset == 0 else rng.choice(apps)
                )
                plat = plats[0] if len(plats) == 1 else ("quest" if rng.random() < 0.62 else "pico")
                pkg = q_pkg if plat == "quest" else p_pkg
                dur_min = [46, 38, 22][k] if offset == 0 else rng.randint(15, 78 if cat == "streaming" else 56)
                start_dt = dt.datetime(day.year, day.month, day.day, hour % 24, minute % 60, tzinfo=tz)
                start_ms = int(start_dt.timestamp() * 1000)
                dur_ms = dur_min * 60 * 1000
                end_ms = start_ms + dur_ms

                dev_id = "demo-quest-3" if plat == "quest" else "demo-pico-4u"
                dev_name = "Meta Quest 3" if plat == "quest" else "PICO 4 Ultra"
                item = {
                    "sessionId": f"demo:{dev_id}:{pkg}:{start_ms}",
                    "deviceId": dev_id,
                    "deviceName": dev_name,
                    "platform": plat,
                    "packageName": pkg,
                    "appName": name,
                    "category": cat,
                    "startTimeMs": start_ms,
                    "endTimeMs": end_ms,
                    "durationMs": dur_ms,
                    "localDate": day.isoformat(),
                    "streamingClient": stream_client,
                }
                if plat == "quest":
                    quest_sessions.append(item)
                else:
                    pico_sessions.append(item)

                total_min = hour * 60 + minute + dur_min + 12
                hour = (total_min // 60) % 24
                minute = total_min % 60

        demo_baselines = [
            {
                "baselineId": "demo:steam:438100",
                "platform": "pcvr",
                "packageName": "steam:438100",
                "appName": "VRChat",
                "category": "streaming",
                "durationMs": 86 * 3600 * 1000,
                "source": "steam_import",
                "note": "SteamVR 历史累计时长（与 Quest/PICO 自动合并）",
            },
            {
                "baselineId": "demo:steam:546560",
                "platform": "pcvr",
                "packageName": "steam:546560",
                "appName": "Half-Life: Alyx",
                "category": "streaming",
                "durationMs": 42 * 3600 * 1000,
                "source": "steam_import",
                "note": "SteamVR 历史累计时长",
            },
            {
                "baselineId": "demo:pico:com.beatgames.beatsaber",
                "platform": "pico",
                "packageName": "com.beatgames.beatsaber",
                "appName": "Beat Saber",
                "category": "standalone",
                "durationMs": 128 * 3600 * 1000,
                "source": "headset_usage_stats",
                "note": "PICO 历史存量基线",
            },
        ]

        r1 = self.push_sync(
            {
                "device": {
                    "deviceId": "demo-quest-3",
                    "deviceName": "Meta Quest 3",
                    "platform": "quest",
                    "appVersion": APP_VERSION,
                },
                "sessions": quest_sessions,
                "baselines": demo_baselines,
            },
            user_id=user_id,
        )
        r2 = self.push_sync(
            {
                "device": {
                    "deviceId": "demo-pico-4u",
                    "deviceName": "PICO 4 Ultra",
                    "platform": "pico",
                    "appVersion": APP_VERSION,
                },
                "sessions": pico_sessions,
            },
            user_id=user_id,
        )
        return {
            "seeded": r1["accepted"] + r2["accepted"],
            "seededBaselines": r1["acceptedBaselines"],
            "serverTimeMs": r2["serverTimeMs"],
        }

    def clear_demo_data(self, user_id: str = LEGACY_USER_ID) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            cur = conn.execute(
                "DELETE FROM play_sessions WHERE user_id = ? AND session_id LIKE 'demo:%'",
                (user_id,),
            )
            bcur = conn.execute(
                "DELETE FROM legacy_baselines WHERE user_id = ? AND baseline_id LIKE 'demo:%'",
                (user_id,),
            )
            conn.execute(
                "DELETE FROM devices WHERE user_id = ? AND device_id LIKE 'demo-%'",
                (user_id,),
            )
            return {"removed": cur.rowcount, "removedBaselines": bcur.rowcount}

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
    """
    Zero-config background daemon inside vrtime_server.py that watches SteamVR logs
    (`gameprocess_log.txt` & `vrmonitor.txt`) every 20s and automatically syncs both
    live ongoing streaming games and completed sessions into the bound local user account.
    """

    def __init__(self, store: VRTimeStore, interval_sec: int = 20, enabled: bool = True) -> None:
        self.store = store
        self.interval_sec = max(5, interval_sec)
        self._enabled = enabled
        self._stop = threading.Event()
        self._wake = threading.Event()
        self._lock = threading.RLock()
        self._thread: threading.Thread | None = None
        self._last_sync_at_ms: int = 0
        self._last_log_sig: tuple[tuple[str, float, int], ...] = ()
        self._last_session_sig: dict[tuple[str, str], tuple[int, int]] = {}
        self._last_baseline_sig: dict[tuple[str, str], int] = {}
        self._live_games: list[str] = []
        self._last_error: str = ""
        self._synced_total_sessions: int = 0

    def start(self) -> None:
        if self._thread is not None:
            return
        self._thread = threading.Thread(target=self._loop, name="vrtime-pcvr-watcher", daemon=True)
        self._thread.start()

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()

    def bind_user(self, user_id: str, enable: bool = True) -> None:
        if not user_id or user_id == LEGACY_USER_ID:
            return
        self.store.set_setting("pcvr_auto_user_id", user_id)
        if enable:
            self.store.set_setting("pcvr_auto_enabled", "1")
            with self._lock:
                self._enabled = True
        self.trigger_now()

    def set_enabled(self, enabled: bool, user_id: str | None = None) -> None:
        if user_id and user_id != LEGACY_USER_ID:
            self.store.set_setting("pcvr_auto_user_id", user_id)
        self.store.set_setting("pcvr_auto_enabled", "1" if enabled else "0")
        with self._lock:
            self._enabled = enabled
        if enabled:
            self.trigger_now()

    def trigger_now(self) -> None:
        with self._lock:
            self._last_log_sig = ()
        self._wake.set()

    def is_enabled(self) -> bool:
        stored = self.store.get_setting("pcvr_auto_enabled", "")
        if stored in {"0", "1"}:
            return stored == "1"
        with self._lock:
            return self._enabled

    def status(self) -> dict[str, Any]:
        target = self.store.resolve_auto_pcvr_user()
        with self._lock:
            return {
                "enabled": self.is_enabled(),
                "boundUser": target,
                "liveGames": list(self._live_games),
                "lastSyncAtMs": self._last_sync_at_ms,
                "syncedSessionCount": self._synced_total_sessions,
                "intervalSec": self.interval_sec,
                "lastError": self._last_error,
            }

    def _load_recover_module(self):
        tools_dir = str((BASE_DIR.parent / "tools").resolve())
        if tools_dir not in sys.path:
            sys.path.insert(0, tools_dir)
        import vrtime_recover  # type: ignore

        return vrtime_recover

    def run_tick(self, force: bool = False) -> dict[str, Any]:
        if not self.is_enabled():
            return {"skipped": "disabled"}
        target = self.store.resolve_auto_pcvr_user()
        if not target:
            return {"skipped": "no_bound_user"}
        uid = target["userId"]

        try:
            vrtime_recover = self._load_recover_module()
            roots = vrtime_recover.discover_steam_roots()
            sig_items: list[tuple[str, float, int]] = []
            for r in roots:
                for rel in ("logs/gameprocess_log.txt", "logs/vrmonitor.txt"):
                    fp = r / rel
                    if fp.exists():
                        st = fp.stat()
                        sig_items.append((str(fp), st.st_mtime, st.st_size))
            sig = tuple(sig_items)

            with self._lock:
                has_live = len(self._live_games) > 0
                unchanged = (not force) and (not has_live) and (sig == self._last_log_sig)
            if unchanged:
                return {"skipped": "unchanged"}

            pcvr_sessions, pcvr_baselines, meta = vrtime_recover.recover_all_local_pcvr(include_live=True)
            live_games = list(meta.get("liveGames") or [])

            # Diff-filter so unchanged historical sessions aren't re-written every 20s
            changed_sessions = []
            changed_baselines = []
            with self._lock:
                for s in pcvr_sessions:
                    key = (uid, s["sessionId"])
                    val = (int(s["endTimeMs"]), int(s["durationMs"]))
                    prev = self._last_session_sig.get(key)
                    if prev is None or abs(val[1] - prev[1]) >= 10_000 or abs(val[0] - prev[0]) >= 10_000:
                        changed_sessions.append(s)
                        self._last_session_sig[key] = val
                for b in pcvr_baselines:
                    key = (uid, b["baselineId"])
                    val_b = int(b["durationMs"])
                    if self._last_baseline_sig.get(key) != val_b:
                        changed_baselines.append(b)
                        self._last_baseline_sig[key] = val_b

            accepted = 0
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
                accepted = int(res.get("accepted") or 0)

            with self._lock:
                self._last_log_sig = sig
                self._live_games = live_games
                self._last_error = ""
                if accepted > 0 or self._last_sync_at_ms == 0:
                    self._last_sync_at_ms = now_ms()
                    self._synced_total_sessions = len(pcvr_sessions)

            return {"pushedSessions": len(changed_sessions), "pushedBaselines": len(changed_baselines), "liveGames": live_games}
        except Exception as exc:
            with self._lock:
                self._last_error = str(exc)
            return {"error": str(exc)}

    def _loop(self) -> None:
        # Initial quick scan shortly after startup
        self._wake.wait(timeout=2.0)
        while not self._stop.is_set():
            self._wake.clear()
            self.run_tick(force=False)
            self._wake.wait(timeout=self.interval_sec)


class VRTimeHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = True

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
        self.emulator = emulator or EmulatorBridge(enabled=False)
        self.pcvr_watcher = pcvr_watcher
        super().__init__(server_address, VRTimeRequestHandler)


class VRTimeRequestHandler(BaseHTTPRequestHandler):
    server: VRTimeHTTPServer

    def log_message(self, format: str, *args: Any) -> None:
        if os.environ.get("VRTIME_QUIET_LOGS") == "1":
            return
        sys.stderr.write(f"[VRTime] {self.address_string()} - {format % args}\n")

    def _send_cors_headers(self) -> None:
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")

    def _send_json(self, status: int, body: dict[str, Any] | list[Any]) -> None:
        raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
        self.send_response(status)
        self._send_cors_headers()
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def _send_html(self, path: Path) -> None:
        if not path.exists():
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Dashboard asset not found"})
            return
        raw = path.read_bytes()
        self.send_response(HTTPStatus.OK)
        self.send_header("Content-Type", "text/html; charset=utf-8")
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
        if raw_token:
            user = self.server.store.authenticate_token(raw_token)
            if user:
                return user
            if self.server.sync_token and hmac.compare_digest(raw_token, self.server.sync_token):
                return self.server.store.get_legacy_user()
            return None
        if not self.server.sync_token:
            return self.server.store.get_legacy_user()
        return None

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
        qs = parse_qs(parsed.query)

        if path in {"/", "/index.html"}:
            self._send_html(WEB_DIR / "index.html")
            return

        if path in {"/emulator", "/emulator.html"}:
            if not self.server.emulator.enabled:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Emulator bridge disabled"})
                return
            self._send_html(WEB_DIR / "emulator.html")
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
                    "authModes": ["account", "pairing_code"],
                    "serverTimeMs": now_ms(),
                },
            )
            return

        # Public headset pairing poll endpoint (protected by unguessable pollSecret)
        if path == "/api/v1/auth/pair/poll":
            try:
                secret = (qs.get("secret") or [""])[0]
                self._send_json(HTTPStatus.OK, self.server.store.poll_pairing(secret))
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            return

        if not path.startswith("/api/v1/"):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
            return

        user = self._resolve_user()
        if not user:
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "请先登录账号或提供有效的登录凭证"})
            return
        uid = user["userId"]

        try:
            if path == "/api/v1/auth/me":
                devices = self.server.store.list_devices(user_id=uid)
                self._send_json(HTTPStatus.OK, {"user": user, "deviceCount": len(devices)})
            elif path == "/api/v1/sync/pull":
                since = int((qs.get("since") or ["0"])[0])
                exclude = (qs.get("exclude_device") or [""])[0]
                self._send_json(HTTPStatus.OK, self.server.store.pull_sync(since, exclude, user_id=uid))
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
                    self.server.store.get_overview(platform=platform, category=category, days=days, user_id=uid),
                )
            elif path == "/api/v1/stats/day":
                date_str = (qs.get("date") or [""])[0]
                if len(date_str) != 10:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Missing or invalid date (YYYY-MM-DD)"})
                    return
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    self.server.store.get_day_sessions(date_str, platform=platform, category=category, user_id=uid),
                )
            elif path == "/api/v1/stats/apps":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    {"apps": self.server.store.get_apps(platform=platform, category=category, user_id=uid)},
                )
            elif path == "/api/v1/devices":
                self._send_json(HTTPStatus.OK, {"devices": self.server.store.list_devices(user_id=uid)})
            elif path == "/api/v1/pcvr/watcher":
                client_ip = (self.client_address[0] if self.client_address else "")
                if client_ip not in {"127.0.0.1", "::1"}:
                    self._send_json(HTTPStatus.OK, {"enabled": False, "localOnly": True})
                    return
                if self.server.pcvr_watcher is None:
                    self._send_json(HTTPStatus.OK, {"enabled": False, "available": False})
                    return
                st = self.server.pcvr_watcher.status()
                st["available"] = True
                self._send_json(HTTPStatus.OK, st)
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

        # Public Auth & Pairing Start endpoints
        if path in {"/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/pair/start"}:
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
                    if self.server.pcvr_watcher and (self.client_address and self.client_address[0] in {"127.0.0.1", "::1"}):
                        self.server.pcvr_watcher.bind_user(res["user"]["userId"], enable=True)
                    self._send_json(HTTPStatus.OK, res)
                elif path == "/api/v1/auth/login":
                    res = self.server.store.login_user(
                        account=str(body.get("account") or body.get("username") or ""),
                        password=str(body.get("password") or ""),
                        client_type=str(body.get("clientType") or "web"),
                        device_id=str(body.get("deviceId") or ""),
                        device_name=str(body.get("deviceName") or ""),
                    )
                    if self.server.pcvr_watcher and (self.client_address and self.client_address[0] in {"127.0.0.1", "::1"}):
                        self.server.pcvr_watcher.bind_user(res["user"]["userId"], enable=True)
                    self._send_json(HTTPStatus.OK, res)
                else:
                    res = self.server.store.start_pairing(
                        device_id=str(body.get("deviceId") or ""),
                        device_name=str(body.get("deviceName") or ""),
                        platform=str(body.get("platform") or "android"),
                    )
                    self._send_json(HTTPStatus.OK, res)
            except (ValueError, json.JSONDecodeError) as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            except Exception as exc:
                self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": str(exc)})
            return

        user = self._resolve_user()
        if not user:
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "请先登录账号或提供有效的登录凭证"})
            return
        uid = user["userId"]

        try:
            body = self._read_json_body()
            if path == "/api/v1/auth/logout":
                self.server.store.revoke_token(self._extract_bearer())
                self._send_json(HTTPStatus.OK, {"ok": True})
            elif path == "/api/v1/auth/pair/confirm":
                if user.get("isLegacy"):
                    raise ValueError("请先注册或登录正式账号后再绑定头显")
                res = self.server.store.confirm_pairing(uid, str(body.get("code") or ""))
                self._send_json(HTTPStatus.OK, res)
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
                        "platform": "pcvr",
                        "appVersion": APP_VERSION,
                    },
                    "sessions": body.get("sessions") or [],
                    "baselines": body.get("baselines") or [],
                    "aliases": body.get("aliases") or [],
                }
                result = self.server.store.push_sync(import_payload, user_id=uid)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/pcvr/scan-local":
                # Restrict local SteamVR filesystem scan strictly to loopback requests
                client_ip = (self.client_address[0] if self.client_address else "")
                if client_ip not in {"127.0.0.1", "::1"}:
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "仅允许本机回环请求扫描本地 SteamVR 日志"})
                    return
                tools_dir = str((BASE_DIR.parent / "tools").resolve())
                if tools_dir not in sys.path:
                    sys.path.insert(0, tools_dir)
                import vrtime_recover  # type: ignore

                pcvr_sessions, pcvr_baselines, meta = vrtime_recover.recover_all_local_pcvr()
                import_payload = {
                    "device": {
                        "deviceId": "pc-steamvr",
                        "deviceName": "PCVR (SteamVR)",
                        "platform": "pcvr",
                        "appVersion": APP_VERSION,
                    },
                    "sessions": pcvr_sessions,
                    "baselines": pcvr_baselines,
                }
                sync_res = self.server.store.push_sync(import_payload, user_id=uid)
                if self.server.pcvr_watcher and not user.get("isLegacy"):
                    self.server.pcvr_watcher.bind_user(uid, enable=True)
                active_days = len({s["localDate"] for s in pcvr_sessions})
                games = sorted({s["appName"] for s in pcvr_sessions} | {b["appName"] for b in pcvr_baselines})
                self._send_json(
                    HTTPStatus.OK,
                    {
                        "acceptedSessions": sync_res["accepted"],
                        "acceptedBaselines": sync_res["acceptedBaselines"],
                        "activeDays": active_days,
                        "games": games,
                        "meta": meta,
                    },
                )
            elif path == "/api/v1/pcvr/watcher":
                client_ip = (self.client_address[0] if self.client_address else "")
                if client_ip not in {"127.0.0.1", "::1"}:
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "仅允许本机回环请求管理自动监听"})
                    return
                if self.server.pcvr_watcher is None:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "PCVR 自动监听未启用"})
                    return
                enabled = bool(body.get("enabled", True))
                self.server.pcvr_watcher.set_enabled(enabled, user_id=None if user.get("isLegacy") else uid)
                st = self.server.pcvr_watcher.status()
                st["available"] = True
                self._send_json(HTTPStatus.OK, st)
            elif path == "/api/v1/demo/seed":
                days = int(body.get("days") or 182)
                result = self.server.store.seed_demo_data(days=days, user_id=uid)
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

        user = self._resolve_user()
        if not user:
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "请先登录账号或提供有效的登录凭证"})
            return
        uid = user["userId"]

        if path == "/api/v1/demo/clear":
            self._send_json(HTTPStatus.OK, self.server.store.clear_demo_data(user_id=uid))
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
    sync_token = os.environ.get("VRTIME_SYNC_TOKEN", "vrtime-demo-key")
    tz_offset = parse_tz_offset_minutes(os.environ.get("VRTIME_TZ_OFFSET_MINUTES", "480"))

    if sync_token == "vrtime-demo-key":
        print(
            "[WARN] Legacy demo token 'vrtime-demo-key' is active alongside multi-user accounts. "
            "Set VRTIME_SYNC_TOKEN='' or a strong secret in production!",
            file=sys.stderr,
        )

    store = VRTimeStore(db_path=db_path, tz_offset_minutes=tz_offset)
    enable_emu = os.environ.get("VRTIME_ENABLE_EMULATOR", "0") == "1"
    emulator = EmulatorBridge(enabled=enable_emu)

    auto_watch = os.environ.get("VRTIME_AUTO_PCVR_WATCH", "1") != "0"
    watch_interval = int(os.environ.get("VRTIME_PCVR_WATCH_INTERVAL", "20"))
    watcher = PCVRAutoWatcher(store=store, interval_sec=watch_interval, enabled=auto_watch)
    watcher.start()

    discovery_port = int(os.environ.get("VRTIME_DISCOVERY_PORT", str(DEFAULT_DISCOVERY_PORT)))
    lan_discovery = LanDiscoveryResponder(http_port=port, discovery_port=discovery_port)
    lan_ok = lan_discovery.start()

    httpd = VRTimeHTTPServer(
        (host, port),
        store=store,
        sync_token=sync_token,
        emulator=emulator,
        pcvr_watcher=watcher,
    )
    print(f"[VRTime] Server v{APP_VERSION} listening on http://{host}:{port}")
    if lan_ok:
        print(f"[VRTime] LAN Wi-Fi auto-discovery active on UDP :{discovery_port}")
    if auto_watch:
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
        lan_discovery.stop()
        httpd.server_close()


if __name__ == "__main__":
    main()
