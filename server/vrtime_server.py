#!/usr/bin/env python3
"""
VR Time Sync Server
Zero-dependency Python 3 + SQLite (WAL) backend for syncing VR playtime across
Meta Quest, PICO, and optional PCVR streaming companions.
Supports both exact daily sessions (play_sessions) and multi-year historical
baselines (legacy_baselines) without polluting daily heatmaps.
"""

from __future__ import annotations

from contextlib import contextmanager
import csv
import datetime as dt
import hmac
import io
import json
import os
import random
import sqlite3
import subprocess
import sys
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, urlparse

APP_VERSION = "1.1.0"
BASE_DIR = Path(__file__).resolve().parent
WEB_DIR = BASE_DIR / "web"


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


class VRTimeStore:
    """Thread-safe SQLite store with WAL mode for idempotent multi-device sync."""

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

    def _init_schema(self) -> None:
        with self._lock, self._connect() as conn:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY,
                    device_name TEXT NOT NULL,
                    platform TEXT NOT NULL,
                    app_version TEXT NOT NULL DEFAULT '',
                    last_sync_at_ms INTEGER NOT NULL,
                    created_at_ms INTEGER NOT NULL
                );

                CREATE TABLE IF NOT EXISTS play_sessions (
                    session_id TEXT PRIMARY KEY,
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
                    deleted INTEGER NOT NULL DEFAULT 0
                );

                CREATE TABLE IF NOT EXISTS legacy_baselines (
                    baseline_id TEXT PRIMARY KEY,
                    platform TEXT NOT NULL,
                    package_name TEXT NOT NULL,
                    app_name TEXT NOT NULL,
                    category TEXT NOT NULL,
                    duration_ms INTEGER NOT NULL,
                    source TEXT NOT NULL DEFAULT 'manual',
                    note TEXT NOT NULL DEFAULT '',
                    updated_at_ms INTEGER NOT NULL,
                    deleted INTEGER NOT NULL DEFAULT 0
                );

                CREATE INDEX IF NOT EXISTS idx_sessions_date
                    ON play_sessions(local_date, deleted);
                CREATE INDEX IF NOT EXISTS idx_sessions_pkg
                    ON play_sessions(package_name, deleted);
                CREATE INDEX IF NOT EXISTS idx_sessions_updated
                    ON play_sessions(updated_at_ms);
                CREATE INDEX IF NOT EXISTS idx_sessions_device
                    ON play_sessions(device_id, updated_at_ms);
                CREATE INDEX IF NOT EXISTS idx_baselines_pkg
                    ON legacy_baselines(package_name, deleted);
                CREATE INDEX IF NOT EXISTS idx_baselines_updated
                    ON legacy_baselines(updated_at_ms);
                """
            )

    def push_sync(self, payload: dict[str, Any]) -> dict[str, Any]:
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

        accepted = 0
        accepted_baselines = 0
        with self._lock, self._connect() as conn:
            conn.execute(
                """
                INSERT INTO devices (device_id, device_name, platform, app_version, last_sync_at_ms, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(device_id) DO UPDATE SET
                    device_name = excluded.device_name,
                    platform = excluded.platform,
                    app_version = excluded.app_version,
                    last_sync_at_ms = excluded.last_sync_at_ms
                """,
                (device_id, device_name, platform, app_version, server_now, server_now),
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
                        session_id, device_id, device_name, platform, package_name,
                        app_name, category, start_time_ms, end_time_ms, duration_ms,
                        local_date, streaming_client, updated_at_ms, deleted
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(session_id) DO UPDATE SET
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
                        baseline_id, platform, package_name, app_name, category,
                        duration_ms, source, note, updated_at_ms, deleted
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(baseline_id) DO UPDATE SET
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

        return {
            "accepted": accepted,
            "acceptedBaselines": accepted_baselines,
            "serverTimeMs": server_now,
        }

    def pull_sync(self, since_ms: int = 0, exclude_device: str = "") -> dict[str, Any]:
        server_now = now_ms()
        with self._lock, self._connect() as conn:
            if exclude_device:
                rows = conn.execute(
                    """
                    SELECT * FROM play_sessions
                    WHERE updated_at_ms > ? AND device_id != ?
                    ORDER BY start_time_ms ASC
                    """,
                    (since_ms, exclude_device),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT * FROM play_sessions
                    WHERE updated_at_ms > ?
                    ORDER BY start_time_ms ASC
                    """,
                    (since_ms,),
                ).fetchall()

            baseline_rows = conn.execute(
                """
                SELECT * FROM legacy_baselines
                WHERE updated_at_ms > ?
                ORDER BY updated_at_ms ASC
                """,
                (since_ms,),
            ).fetchall()

            dev_rows = conn.execute(
                "SELECT * FROM devices ORDER BY last_sync_at_ms DESC"
            ).fetchall()

        return {
            "serverTimeMs": server_now,
            "sessions": [self._row_to_session(r) for r in rows],
            "baselines": [self._row_to_baseline(r) for r in baseline_rows],
            "devices": [self._row_to_device(r) for r in dev_rows],
        }

    def list_baselines(self, platform: str = "all", category: str = "all") -> list[dict[str, Any]]:
        where_sql, params = self._build_filter_sql(platform, category)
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

    def export_sessions(self, fmt: str = "json") -> tuple[bytes, str, str]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                "SELECT * FROM play_sessions WHERE deleted = 0 ORDER BY start_time_ms ASC"
            ).fetchall()
            base_rows = conn.execute(
                "SELECT * FROM legacy_baselines WHERE deleted = 0 ORDER BY duration_ms DESC"
            ).fetchall()
        sessions = [self._row_to_session(r) for r in rows]
        baselines = [self._row_to_baseline(r) for r in base_rows]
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
            "app": "VR Time",
            "schemaVersion": 2,
            "exportedAtMs": now_ms(),
            "sessionCount": len(sessions),
            "baselineCount": len(baselines),
            "sessions": sessions,
            "baselines": baselines,
        }
        data = json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")
        return data, "application/json; charset=utf-8", f"vrtime-export-{stamp}.json"

    def list_devices(self) -> list[dict[str, Any]]:
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                """
                SELECT d.*,
                       COUNT(CASE WHEN s.deleted = 0 THEN 1 END) AS session_count,
                       COALESCE(SUM(CASE WHEN s.deleted = 0 THEN s.duration_ms ELSE 0 END), 0) AS total_duration_ms
                FROM devices d
                LEFT JOIN play_sessions s ON s.device_id = d.device_id
                GROUP BY d.device_id
                ORDER BY d.last_sync_at_ms DESC
                """
            ).fetchall()
        result = []
        for r in rows:
            item = self._row_to_device(r)
            item["sessionCount"] = r["session_count"]
            item["totalDurationMs"] = r["total_duration_ms"]
            result.append(item)
        return result

    def _build_filter_sql(self, platform: str, category: str) -> tuple[str, list[Any]]:
        clauses = ["deleted = 0"]
        params: list[Any] = []
        if platform and platform != "all":
            clauses.append("platform = ?")
            params.append(platform.lower())
        if category and category != "all":
            clauses.append("category = ?")
            params.append(category.lower())
        return " AND ".join(clauses), params

    def get_overview(
        self,
        platform: str = "all",
        category: str = "all",
        days: int = 182,
        today_override: str | None = None,
    ) -> dict[str, Any]:
        days = max(7, min(days, 366))
        today_str = today_override or ms_to_local_date(now_ms(), self.tz_offset_minutes)
        today_date = dt.date.fromisoformat(today_str)
        start_date = today_date - dt.timedelta(days=days - 1)
        start_str = start_date.isoformat()
        week_start_str = (today_date - dt.timedelta(days=6)).isoformat()

        where_sql, params = self._build_filter_sql(platform, category)

        with self._lock, self._connect() as conn:
            daily_rows = conn.execute(
                f"""
                SELECT local_date,
                       SUM(duration_ms) AS total_ms,
                       SUM(CASE WHEN category = 'streaming' THEN duration_ms ELSE 0 END) AS streaming_ms,
                       SUM(CASE WHEN category != 'streaming' THEN duration_ms ELSE 0 END) AS standalone_ms,
                       COUNT(*) AS session_count
                FROM play_sessions
                WHERE {where_sql} AND local_date >= ? AND local_date <= ?
                GROUP BY local_date
                ORDER BY local_date ASC
                """,
                [*params, start_str, today_str],
            ).fetchall()

            all_exact_row = conn.execute(
                f"""
                SELECT COALESCE(SUM(duration_ms), 0) AS exact_ms,
                       COALESCE(SUM(CASE WHEN category = 'streaming' THEN duration_ms ELSE 0 END), 0) AS exact_stream_ms
                FROM play_sessions
                WHERE {where_sql}
                """,
                params,
            ).fetchone()

            legacy_row = conn.execute(
                f"""
                SELECT COALESCE(SUM(duration_ms), 0) AS legacy_ms,
                       COALESCE(SUM(CASE WHEN category = 'streaming' THEN duration_ms ELSE 0 END), 0) AS legacy_stream_ms,
                       COUNT(*) AS legacy_count
                FROM legacy_baselines
                WHERE {where_sql}
                """,
                params,
            ).fetchone()

        day_map: dict[str, dict[str, Any]] = {}
        window_ms = 0
        last7_ms = 0
        for r in daily_rows:
            d_str = r["local_date"]
            t_ms = int(r["total_ms"] or 0)
            st_ms = int(r["streaming_ms"] or 0)
            sa_ms = int(r["standalone_ms"] or 0)
            cnt = int(r["session_count"] or 0)
            day_map[d_str] = {
                "date": d_str,
                "totalMs": t_ms,
                "standaloneMs": sa_ms,
                "streamingMs": st_ms,
                "sessionCount": cnt,
            }
            window_ms += t_ms
            if d_str >= week_start_str:
                last7_ms += t_ms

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

        exact_all_ms = int(all_exact_row["exact_ms"] or 0)
        exact_stream_ms = int(all_exact_row["exact_stream_ms"] or 0)
        legacy_ms = int(legacy_row["legacy_ms"] or 0)
        legacy_stream_ms = int(legacy_row["legacy_stream_ms"] or 0)
        lifetime_ms = exact_all_ms + legacy_ms
        lifetime_stream_ms = exact_stream_ms + legacy_stream_ms
        streaming_share = round((lifetime_stream_ms / lifetime_ms) * 100) if lifetime_ms > 0 else 0

        top_apps = self.get_apps(platform=platform, category=category)[:8]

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
                "legacyCount": int(legacy_row["legacy_count"] or 0),
                "totalMs": lifetime_ms,
                "streamingMs": lifetime_stream_ms,
                "standaloneMs": lifetime_ms - lifetime_stream_ms,
                "streamingSharePct": streaming_share,
                "activeDays": len(day_map),
                "currentStreak": current_streak,
                "longestStreak": longest_streak,
            },
            "heatmap": list(day_map.values()),
            "topApps": top_apps,
            "devices": self.list_devices(),
        }

    def get_day_sessions(
        self, date_str: str, platform: str = "all", category: str = "all"
    ) -> dict[str, Any]:
        where_sql, params = self._build_filter_sql(platform, category)
        with self._lock, self._connect() as conn:
            rows = conn.execute(
                f"""
                SELECT * FROM play_sessions
                WHERE {where_sql} AND local_date = ?
                ORDER BY start_time_ms ASC
                """,
                [*params, date_str],
            ).fetchall()
        sessions = [self._row_to_session(r) for r in rows]
        total_ms = sum(s["durationMs"] for s in sessions)
        streaming_ms = sum(s["durationMs"] for s in sessions if s["category"] == "streaming")
        return {
            "date": date_str,
            "totalMs": total_ms,
            "standaloneMs": total_ms - streaming_ms,
            "streamingMs": streaming_ms,
            "sessions": sessions,
        }

    def get_apps(self, platform: str = "all", category: str = "all") -> list[dict[str, Any]]:
        where_sql, params = self._build_filter_sql(platform, category)
        with self._lock, self._connect() as conn:
            session_rows = conn.execute(
                f"""
                SELECT package_name,
                       MAX(app_name) AS app_name,
                       MAX(category) AS category,
                       SUM(duration_ms) AS exact_ms,
                       SUM(CASE WHEN platform = 'quest' THEN duration_ms ELSE 0 END) AS quest_ms,
                       SUM(CASE WHEN platform = 'pico' THEN duration_ms ELSE 0 END) AS pico_ms,
                       SUM(CASE WHEN platform = 'pcvr' THEN duration_ms ELSE 0 END) AS pcvr_ms,
                       COUNT(*) AS session_count,
                       MIN(local_date) AS first_date,
                       MAX(local_date) AS last_date
                FROM play_sessions
                WHERE {where_sql}
                GROUP BY package_name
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
                       SUM(CASE WHEN platform = 'pcvr' THEN duration_ms ELSE 0 END) AS pcvr_ms
                FROM legacy_baselines
                WHERE {where_sql}
                GROUP BY package_name
                """,
                params,
            ).fetchall()

        merged: dict[str, dict[str, Any]] = {}
        for r in session_rows:
            pkg = r["package_name"]
            exact_ms = int(r["exact_ms"] or 0)
            merged[pkg] = {
                "packageName": pkg,
                "appName": r["app_name"],
                "category": r["category"],
                "exactMs": exact_ms,
                "legacyMs": 0,
                "totalMs": exact_ms,
                "questMs": int(r["quest_ms"] or 0),
                "picoMs": int(r["pico_ms"] or 0),
                "pcvrMs": int(r["pcvr_ms"] or 0),
                "sessionCount": int(r["session_count"] or 0),
                "firstDate": r["first_date"] or "",
                "lastDate": r["last_date"] or "",
            }

        for r in baseline_rows:
            pkg = r["package_name"]
            legacy_ms = int(r["legacy_ms"] or 0)
            if pkg in merged:
                cur = merged[pkg]
                cur["legacyMs"] += legacy_ms
                cur["totalMs"] += legacy_ms
                cur["questMs"] += int(r["quest_ms"] or 0)
                cur["picoMs"] += int(r["pico_ms"] or 0)
                cur["pcvrMs"] += int(r["pcvr_ms"] or 0)
            else:
                merged[pkg] = {
                    "packageName": pkg,
                    "appName": r["app_name"],
                    "category": r["category"],
                    "exactMs": 0,
                    "legacyMs": legacy_ms,
                    "totalMs": legacy_ms,
                    "questMs": int(r["quest_ms"] or 0),
                    "picoMs": int(r["pico_ms"] or 0),
                    "pcvrMs": int(r["pcvr_ms"] or 0),
                    "sessionCount": 0,
                    "firstDate": "",
                    "lastDate": "历史存量",
                }

        return sorted(merged.values(), key=lambda x: x["totalMs"], reverse=True)

    def seed_demo_data(self, days: int = 182) -> dict[str, Any]:
        rng = random.Random(20261204)
        today_str = ms_to_local_date(now_ms(), self.tz_offset_minutes)
        today = dt.date.fromisoformat(today_str)
        tz = dt.timezone(dt.timedelta(minutes=self.tz_offset_minutes))

        apps = [
            ("com.beatgames.beatsaber", "Beat Saber", "standalone", ["quest", "pico"], ""),
            ("com.VirtualDesktop.Android", "Virtual Desktop", "streaming", ["quest", "pico"], "Virtual Desktop"),
            ("com.picovr.streamingassistant", "PICO 互联", "streaming", ["pico"], "PICO Connect"),
            ("com.valvesoftware.steamlinkvr", "Steam Link", "streaming", ["quest"], "Steam Link"),
            ("com.vrchat.oculus.quest", "VRChat", "standalone", ["quest", "pico"], ""),
            ("com.oculus.xrstreamingclient", "Meta Quest Air Link", "streaming", ["quest"], "Air Link"),
            ("com.eleven.tabletennis", "Eleven Table Tennis", "standalone", ["quest", "pico"], ""),
            ("com.fasttravelgames.vampire", "Vampire: Justice", "standalone", ["quest"], ""),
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
                pkg, name, cat, plats, stream_client = (
                    apps[k] if offset == 0 else rng.choice(apps)
                )
                plat = plats[0] if len(plats) == 1 else ("quest" if rng.random() < 0.62 else "pico")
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
            }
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
            }
        )
        return {
            "seeded": r1["accepted"] + r2["accepted"],
            "seededBaselines": r1["acceptedBaselines"],
            "serverTimeMs": r2["serverTimeMs"],
        }

    def clear_demo_data(self) -> dict[str, Any]:
        with self._lock, self._connect() as conn:
            cur = conn.execute("DELETE FROM play_sessions WHERE session_id LIKE 'demo:%'")
            bcur = conn.execute("DELETE FROM legacy_baselines WHERE baseline_id LIKE 'demo:%'")
            conn.execute("DELETE FROM devices WHERE device_id LIKE 'demo-%'")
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


class VRTimeHTTPServer(ThreadingHTTPServer):
    allow_reuse_address = True

    def __init__(
        self,
        server_address: tuple[str, int],
        store: VRTimeStore,
        sync_token: str,
        emulator: EmulatorBridge | None = None,
    ) -> None:
        self.store = store
        self.sync_token = sync_token
        self.emulator = emulator or EmulatorBridge(enabled=False)
        super().__init__(server_address, VRTimeRequestHandler)


class VRTimeRequestHandler(BaseHTTPRequestHandler):
    server: VRTimeHTTPServer

    def log_message(self, format: str, *args: Any) -> None:
        if os.environ.get("VRTIME_QUIET_LOGS") == "1":
            return
        sys.stderr.write(f"[VR Time] {self.address_string()} - {format % args}\n")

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

    def _is_authorized(self) -> bool:
        expected = self.server.sync_token
        if not expected:
            return True
        auth = self.headers.get("Authorization", "")
        if auth.startswith("Bearer "):
            provided = auth[len("Bearer ") :].strip()
            return hmac.compare_digest(provided, expected)
        return False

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
                {"status": "ok", "app": "VR Time", "version": APP_VERSION, "serverTimeMs": now_ms()},
            )
            return

        if not path.startswith("/api/v1/"):
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
            return

        if not self._is_authorized():
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "Invalid or missing sync key"})
            return

        try:
            if path == "/api/v1/sync/pull":
                since = int((qs.get("since") or ["0"])[0])
                exclude = (qs.get("exclude_device") or [""])[0]
                self._send_json(HTTPStatus.OK, self.server.store.pull_sync(since, exclude))
            elif path == "/api/v1/baselines":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    {"baselines": self.server.store.list_baselines(platform=platform, category=category)},
                )
            elif path == "/api/v1/export":
                fmt = (qs.get("format") or ["json"])[0]
                data, content_type, filename = self.server.store.export_sessions(fmt)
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
                    self.server.store.get_overview(platform=platform, category=category, days=days),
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
                    self.server.store.get_day_sessions(date_str, platform=platform, category=category),
                )
            elif path == "/api/v1/stats/apps":
                platform = (qs.get("platform") or ["all"])[0]
                category = (qs.get("category") or ["all"])[0]
                self._send_json(
                    HTTPStatus.OK,
                    {"apps": self.server.store.get_apps(platform=platform, category=category)},
                )
            elif path == "/api/v1/devices":
                self._send_json(HTTPStatus.OK, {"devices": self.server.store.list_devices()})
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

        if not self._is_authorized():
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "Invalid or missing sync key"})
            return

        try:
            body = self._read_json_body()
            if path == "/api/v1/sync/push":
                result = self.server.store.push_sync(body)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/import":
                # Convenient endpoint for uploading a VR Time v2 JSON backup / PC recovery bundle
                import_payload = {
                    "device": body.get("device") or {
                        "deviceId": "web-import",
                        "deviceName": "历史导入",
                        "platform": "pcvr",
                        "appVersion": APP_VERSION,
                    },
                    "sessions": body.get("sessions") or [],
                    "baselines": body.get("baselines") or [],
                }
                result = self.server.store.push_sync(import_payload)
                self._send_json(HTTPStatus.OK, result)
            elif path == "/api/v1/demo/seed":
                days = int(body.get("days") or 182)
                result = self.server.store.seed_demo_data(days=days)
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

        if not self._is_authorized():
            self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "Invalid or missing sync key"})
            return

        if path == "/api/v1/demo/clear":
            self._send_json(HTTPStatus.OK, self.server.store.clear_demo_data())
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
            "[WARN] Using default VRTIME_SYNC_TOKEN='vrtime-demo-key'. "
            "Please set a strong secret before exposing publicly!",
            file=sys.stderr,
        )

    store = VRTimeStore(db_path=db_path, tz_offset_minutes=tz_offset)
    enable_emu = os.environ.get("VRTIME_ENABLE_EMULATOR", "0") == "1"
    emulator = EmulatorBridge(enabled=enable_emu)
    httpd = VRTimeHTTPServer((host, port), store=store, sync_token=sync_token, emulator=emulator)
    print(f"[VR Time] Server v{APP_VERSION} listening on http://{host}:{port}")
    if enable_emu:
        print(f"[VR Time] Live Android Emulator view enabled at http://127.0.0.1:{port}/emulator")
    print(f"[VR Time] SQLite database: {db_path}")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\n[VR Time] Shutting down cleanly...")
    finally:
        httpd.server_close()


if __name__ == "__main__":
    main()
