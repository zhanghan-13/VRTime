#!/usr/bin/env python3
"""
VRTime · 历史存量与逐天记录抢救工具 (Zero-dependency Python 3)

尽最大努力从多渠道抢救历史 VR 游玩记录并导出为 VRTime v2 JSON（或直接推送到云端）：
1. Steam 本地 localconfig.vdf / Steam Web API -> SteamVR 终身累计存量基线
2. VRChat 本地日志 (output_log_*.txt)        -> 历史逐天精确游玩会话（可点亮热力图）
3. Virtual Desktop / PICO Connect PC 端日志   -> 历史串流逐天会话
4. Apple Health export.xml (PICO 运动中心同步) -> 历史逐天 PICO 游玩/运动会话
5. Meta "Download Your Information" 归档包    -> Meta Quest 历史活动记录
6. Windows SRUM (SRUDB.dat -> SrumECmd CSV)  -> 近 60 天精确到小时的 PCVR 串流逐天记录
"""

from __future__ import annotations

import argparse
import csv
import datetime as dt
import hashlib
import hmac
import http.client
import json
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any, Iterator, NamedTuple

# 常见 SteamVR / PCVR 游戏 AppID 映射（可通过 --steam-appids 追加自定义 AppID）
KNOWN_STEAMVR_APPS: dict[str, str] = {
    "250820": "SteamVR",
    "546560": "Half-Life: Alyx",
    "438100": "VRChat",
    "620980": "Beat Saber",
    "611670": "The Elder Scrolls V: Skyrim VR",
    "611660": "Fallout 4 VR",
    "555160": "Pavlov VR",
    "629730": "Blade & Sorcery",
    "823500": "BONEWORKS",
    "1592190": "BONELAB",
    "1540210": "Arizona Sunshine 2",
    "2081470": "Red Matter 2",
    "1286880": "Red Matter 2",
    "749960": "Red Matter",
    "1012790": "Into the Radius VR",
    "2307350": "Into the Radius 2",
    "667970": "VTOL VR",
    "617830": "SUPERHOT VR",
    "1079800": "Pistol Whip",
    "885000": "Synth Riders",
    "1408230": "Walkabout Mini Golf VR",
    "488310": "Eleven Table Tennis",
    "1533390": "Gorilla Tag",
    "450390": "The Lab",
    "739630": "Phasmophobia",
    "275850": "No Man's Sky",
    "264710": "Subnautica",
    "244210": "Assetto Corsa",
    "1250410": "Microsoft Flight Simulator",
    "223750": "DCS World",
    "916840": "The Walking Dead: Saints & Sinners",
    "1947500": "The Walking Dead: Saints & Sinners Ch.2",
    "1105670": "The Last Clockwinder",
    "938210": "Moss",
    "2059670": "Moss: Book II",
    "1222730": "STAR WARS: Squadrons",
    "359320": "Elite Dangerous",
    "1049800": "Vertigo Remastered",
    "843390": "Vertigo 2",
    "1421250": "Tiny Town VR",
    "658920": "Half-Life 2: VR Mod",
    "1363430": "Propaganda / Breachers",
    "1922010": "Breachers",
    "1957780": "Ghosts of Tabor",
    "1465070": "Ragnarock",
    "964150": "Contractor$",
    "496240": "Onward",
    "973230": "We Are One",
    "1063580": "After the Fall",
    "1387640": "Green Hell VR",
    "1541250": "Hubris",
    "908520": "fpsVR",
    "382110": "Virtual Desktop Classic",
}

# Do not infer VR from vrchat.exe. It also runs the desktop client.
SRUM_VR_EXECUTABLES: dict[str, tuple[str, str]] = {
    "vrserver.exe": ("steam:250820", "SteamVR 串流"),
    "vrmonitor.exe": ("steam:250820", "SteamVR 串流"),
    "virtualdesktop.streamer.exe": ("com.VirtualDesktop.Android", "Virtual Desktop 串流"),
    "pico connect.exe": ("com.pico.connect", "PICO 互联串流"),
    "picoconnect.exe": ("com.pico.connect", "PICO 互联串流"),
    "streamingassistant.exe": ("com.picovr.streamingassistant", "PICO 串流助手"),
    "oculusclient.exe": ("com.oculus.xrstreamingclient", "Meta Quest Link"),
    "hlvr.exe": ("steam:546560", "Half-Life: Alyx (PCVR)"),
    "beat saber.exe": ("steam:620980", "Beat Saber (PCVR)"),
    "skyrimvr.exe": ("steam:611670", "Skyrim VR (PCVR)"),
    "bladeandsorcery.exe": ("steam:629730", "Blade & Sorcery (PCVR)"),
    "bonelab_steam_windows64.exe": ("steam:1592190", "BONELAB (PCVR)"),
    "vtolvr.exe": ("steam:667970", "VTOL VR (PCVR)"),
}

DEFAULT_TZ = dt.timezone(dt.timedelta(hours=8))


def to_ms(d: dt.datetime) -> int:
    if d.tzinfo is None:
        d = d.replace(tzinfo=DEFAULT_TZ)
    return int(d.timestamp() * 1000)


def local_date_from_ms(ts_ms: int, tz: dt.timezone = DEFAULT_TZ) -> str:
    return dt.datetime.fromtimestamp(ts_ms / 1000.0, tz=tz).strftime("%Y-%m-%d")


# ---------------------------------------------------------------------------
# 1. Steam localconfig.vdf & Steam Web API -> SteamVR lifetime baselines
# ---------------------------------------------------------------------------

def parse_vdf_apps_playtime(vdf_text: str) -> dict[str, dict[str, int]]:
    """
    Lightweight, zero-dependency parser for Steam localconfig.vdf `apps` section.
    Extracts {appid: {"playtime_min": int, "last_played": int}}.
    """
    results: dict[str, dict[str, int]] = {}
    token_re = re.compile(r'"((?:\\.|[^"\\])*)"|(\{)|(\})')
    stack: list[str] = []
    pending_key: str | None = None
    in_apps_depth: int | None = None
    current_appid: str | None = None

    for match in token_re.finditer(vdf_text):
        str_val, open_brace, close_brace = match.groups()
        if open_brace:
            key = pending_key or ""
            pending_key = None
            stack.append(key)
            if key.lower() == "apps" and any(s.lower() == "steam" for s in stack):
                in_apps_depth = len(stack)
            elif in_apps_depth is not None and len(stack) == in_apps_depth + 1 and key.isdigit():
                current_appid = key
                results.setdefault(current_appid, {"playtime_min": 0, "last_played": 0})
        elif close_brace:
            if in_apps_depth is not None:
                if len(stack) == in_apps_depth + 1:
                    current_appid = None
                elif len(stack) == in_apps_depth:
                    in_apps_depth = None
            if stack:
                stack.pop()
            pending_key = None
        elif str_val is not None:
            if pending_key is None:
                pending_key = str_val
            else:
                if current_appid is not None and len(stack) == (in_apps_depth or -99) + 1:
                    k_low = pending_key.lower()
                    if k_low == "playtime" and str_val.isdigit():
                        results[current_appid]["playtime_min"] = max(
                            results[current_appid]["playtime_min"], int(str_val)
                        )
                    elif k_low == "lastplayed" and str_val.isdigit():
                        results[current_appid]["last_played"] = max(
                            results[current_appid]["last_played"], int(str_val)
                        )
                pending_key = None

    return results


def discover_steam_roots(explicit_path: str | None = None) -> list[Path]:
    """Locate Steam installation root(s) via explicit path, Windows Registry, and standard folders."""
    roots: list[Path] = []
    seen: set[str] = set()

    def add_root(p: Path) -> None:
        try:
            resolved = p.resolve()
        except OSError:
            resolved = p
        key = str(resolved).lower()
        if key not in seen and resolved.exists() and resolved.is_dir():
            seen.add(key)
            roots.append(resolved)

    if explicit_path:
        p = Path(explicit_path)
        if p.is_file():
            # Allow passing localconfig.vdf or gameprocess_log.txt directly
            for anc in p.parents:
                if (anc / "steamapps").exists() or (anc / "logs").exists():
                    add_root(anc)
                    break
        elif p.is_dir():
            add_root(p)
        return roots

    if sys.platform == "win32":
        try:
            import winreg

            for hive, sub, key_name in (
                (winreg.HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath"),
            ):
                try:
                    with winreg.OpenKey(hive, sub) as k:
                        val, _ = winreg.QueryValueEx(k, key_name)
                        if val:
                            add_root(Path(str(val)))
                except OSError:
                    pass
        except ImportError:
            pass

    for cand in (
        Path(r"C:\Program Files (x86)\Steam"),
        Path(r"C:\Program Files\Steam"),
        Path(r"D:\Program Files (x86)\Steam"),
        Path(r"D:\Program Files\Steam"),
        Path(r"D:\Steam"),
        Path(r"E:\Steam"),
        Path.home() / ".local" / "share" / "Steam",
        Path.home() / "Library" / "Application Support" / "Steam",
    ):
        add_root(cand)
    return roots


def discover_steam_vr_catalog(steam_roots: list[Path]) -> tuple[dict[str, str], set[str]]:
    """
    Inspect Steam library manifests, SteamVR `steamapps.vrmanifest`, and `vrappconfig`
    to discover exact game names and confirmed VR AppIDs without hardcoding.
    Returns (appid_to_name, confirmed_vr_appids).
    """
    names: dict[str, str] = dict(KNOWN_STEAMVR_APPS)
    confirmed_vr: set[str] = set()

    lib_roots: list[Path] = []
    seen_libs: set[str] = set()
    for root in steam_roots:
        for cand in [root]:
            key = str(cand).lower()
            if key not in seen_libs:
                seen_libs.add(key)
                lib_roots.append(cand)
        lib_vdf = root / "steamapps" / "libraryfolders.vdf"
        if lib_vdf.exists():
            try:
                txt = lib_vdf.read_text(encoding="utf-8", errors="ignore")
                for m in re.finditer(r'"path"\s+"([^"]+)"', txt):
                    lp = Path(m.group(1).replace("\\\\", "\\"))
                    key = str(lp).lower()
                    if key not in seen_libs and lp.exists():
                        seen_libs.add(key)
                        lib_roots.append(lp)
            except OSError:
                pass

    for lib in lib_roots:
        sa = lib / "steamapps"
        if not sa.exists():
            continue
        for acf in sa.glob("appmanifest_*.acf"):
            try:
                txt = acf.read_text(encoding="utf-8", errors="ignore")
            except OSError:
                continue
            m_id = re.search(r'"appid"\s+"(\d+)"', txt)
            m_name = re.search(r'"name"\s+"([^"]+)"', txt)
            if m_id and m_name:
                names[m_id.group(1)] = m_name.group(1).strip()

    for root in steam_roots:
        cfg = root / "config"
        vrmanifest = cfg / "steamapps.vrmanifest"
        if vrmanifest.exists():
            try:
                data = json.loads(vrmanifest.read_text(encoding="utf-8", errors="ignore"))
                for app in data.get("applications") or []:
                    key = str(app.get("app_key") or "")
                    m = re.search(r"steam\.app\.(\d+)", key)
                    if not m:
                        continue
                    aid = m.group(1)
                    confirmed_vr.add(aid)
                    nm = (
                        app.get("strings", {}).get("en_us", {}).get("name")
                        or app.get("strings", {}).get("zh_cn", {}).get("name")
                        or ""
                    ).strip()
                    if nm and aid not in names:
                        names[aid] = nm
            except Exception:
                pass

        vrapp_dir = cfg / "vrappconfig"
        if vrapp_dir.exists():
            for p in vrapp_dir.glob("steam.app.*.vrappconfig"):
                m = re.search(r"steam\.app\.(\d+)\.vrappconfig", p.name)
                if m:
                    confirmed_vr.add(m.group(1))

    return names, confirmed_vr


def discover_steam_vdfs(explicit_path: str | None = None) -> list[Path]:
    if explicit_path:
        p = Path(explicit_path)
        if p.is_file():
            return [p]
        if p.is_dir():
            return sorted(p.rglob("localconfig.vdf"))
        return []
    found: list[Path] = []
    seen: set[str] = set()
    for root in discover_steam_roots():
        ud = root / "userdata"
        if ud.exists():
            for p in sorted(ud.glob("*/config/localconfig.vdf")):
                k = str(p).lower()
                if k not in seen:
                    seen.add(k)
                    found.append(p)
    return found


def _vrchat_log_dir() -> Path:
    return Path.home() / "AppData" / "LocalLow" / "VRChat" / "VRChat"


def pcvr_source_signature(
    steam_roots: list[Path], vrchat_dir: Path | None = None, extra_paths: list[Path] | None = None,
) -> tuple[tuple[str, int, int], ...]:
    """Watch every source that can change independently of a Steam game launch."""
    paths = set((vrchat_dir or _vrchat_log_dir()).glob("output_log_*.txt"))
    paths.update(extra_paths or ())
    for root in steam_roots:
        paths.add(root / "localconfig.vdf")
        paths.update((root / "userdata").glob("*/config/localconfig.vdf"))
        paths.add(root / "config" / "steamapps.vrmanifest")
        paths.update((root / "config" / "vrappconfig").glob("steam.app.*.vrappconfig"))
        for name in ("gameprocess_log.txt", "gameprocess_log.previous.txt", "vrmonitor.txt", "vrmonitor.previous.txt"):
            paths.add(root / "logs" / name)
    signature = []
    for path in sorted(paths):
        try:
            stat = path.stat()
        except FileNotFoundError:  # A log may rotate while scanning.
            continue
        signature.append((str(path), stat.st_mtime_ns, stat.st_size))
    return tuple(signature)


def _steam_snapshot(appid: str, name: str, mins: int, cutoff_ms: int, source: str) -> dict[str, Any]:
    return {
        "baselineId": f"steam_import:pcvr:steam:{appid}",
        "platform": "pcvr",
        "packageName": f"steam:{appid}",
        "appName": name,
        "category": "streaming",
        "cumulativeMs": mins * 60_000,
        "coveredFromMs": 0,
        "coveredUntilMs": cutoff_ms,
        "durationMs": mins * 60_000,
        "source": "steam_import",
        "note": f"{source}（累计 {mins / 60.0:.1f}h）",
        "updatedAtMs": int(time.time() * 1000),
    }


def _reconcile_steam_baselines(
    snapshots: list[dict[str, Any]], sessions: list[dict[str, Any]],
    excluded: dict[str, list[tuple[int, int]]] | None = None,
) -> list[dict[str, Any]]:
    # Local and Web API data are two estimates of the same lifetime counter.
    by_package: dict[str, dict[str, Any]] = {}
    for item in snapshots:
        pkg = item["packageName"]
        # Local VDF, Web API and older pending exports all include desktop
        # minutes in this counter. Subtracting VR sessions cannot separate them.
        if pkg == "steam:438100":
            continue
        reported = item.get("steamReportedMs", item["cumulativeMs"])
        prev = by_package.get(pkg)
        if prev is None or (reported, item["coveredUntilMs"]) > (
            prev["steamReportedMs"], prev["coveredUntilMs"]
        ):
            by_package[pkg] = {**item, "steamReportedMs": reported, "durationMs": item["cumulativeMs"]}

    # The server and headset reconcile against cumulativeMs. Deduct known
    # standby from the reference first or it would return as undated play.
    for pkg, item in by_package.items():
        if excluded and pkg in excluded:
            until = item["coveredUntilMs"]
            idle = sum(max(0, min(end, until) - max(start, item["coveredFromMs"]))
                       for start, end in set(excluded[pkg]))
            item["cumulativeMs"] = item["durationMs"] = max(0, item["steamReportedMs"] - idle)

    # v2 readers only understand durationMs. Keep the cumulative snapshot even
    # at zero remainder so the server can reconcile older, already stored logs.
    seen: set[str] = set()
    for s in sessions:
        b = by_package.get(s.get("packageName"))
        if b is None or s.get("deleted") or s.get("platform", "pcvr") != "pcvr":
            continue
        sid = s.get("sessionId")
        if sid:
            if sid in seen:
                continue
            seen.add(sid)
        start = int(s.get("startTimeMs", 0))
        duration = max(0, int(s.get("durationMs") or 0))
        end = int(s.get("endTimeMs", start + duration))
        covered = max(0, min(end, b["coveredUntilMs"]) - start)
        b["durationMs"] = max(0, b["durationMs"] - min(covered, duration))
    return sorted((b for b in by_package.values() if b["cumulativeMs"] > 0),
                  key=lambda b: b["cumulativeMs"], reverse=True)


def recover_steam_local(
    vdf_paths: list[Path],
    extra_appids: set[str] | None = None,
    include_all: bool = False,
    recovered_sessions: list[dict[str, Any]] | None = None,
    app_names: dict[str, str] | None = None,
    excluded: dict[str, list[tuple[int, int]]] | None = None,
) -> list[dict[str, Any]]:
    allowed = (set(KNOWN_STEAMVR_APPS.keys()) - {"250820"}) | (extra_appids or set())
    snapshots = []
    names = app_names or KNOWN_STEAMVR_APPS
    for p in vdf_paths:
        try:
            cutoff = min(p.stat().st_mtime_ns // 1_000_000, int(time.time() * 1000))
            text = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        parsed = parse_vdf_apps_playtime(text)
        for appid, info in parsed.items():
            if appid == "250820":
                continue
            mins = info.get("playtime_min", 0)
            if mins <= 0:
                continue
            if not include_all and appid not in allowed:
                continue
            name = names.get(appid, KNOWN_STEAMVR_APPS.get(appid, f"Steam App {appid}"))
            snapshots.append(_steam_snapshot(appid, name, mins, cutoff, "Steam 本地记录导入"))
    return _reconcile_steam_baselines(snapshots, recovered_sessions or [], excluded)


# ---------------------------------------------------------------------------
# 1b. SteamVR gameprocess_log.txt + vrmonitor.txt -> Exact per-day PCVR games!
# ---------------------------------------------------------------------------

GAMEPROC_TS_RE = re.compile(r"^\[(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2})\]\s+(.*)$")
GAMEPROC_ADD_RE = re.compile(r"AppID (\d+) adding PID (\d+) as a tracked process")
GAMEPROC_UNTRACK_RE = re.compile(r"AppID (\d+) no longer tracking PID (\d+)")
GAMEPROC_VR_RE = re.compile(r"AppID (\d+) start in VR mode with '([^']*)' '([^']*)'")
GAMEPROC_REM_RE = re.compile(r"Remove (\d+) from running list")
VRCHAT_NO_VR_RE = re.compile(r"""(?:^|[\s"'])--no-vr(?=$|[\s"'])""", re.I)

VRMON_TS_RE = re.compile(
    r"^[A-Z][a-z]{2} ([A-Z][a-z]{2} \d{2} \d{4} \d{2}:\d{2}:\d{2})(?:\.(\d+))?\s+\[.*?\]\s+-\s+(.*)$"
)

MAX_LIVE_PCVR_MS = 12 * 3_600_000
STANDBY_GRACE_MS = 15 * 60_000
MIN_PCVR_MS = 30_000


def _steam_log_lines(logs_dir: Path, stem: str) -> Iterator[str]:
    for suffix in (".previous.txt", ".txt"):
        try:
            with (logs_dir / (stem + suffix)).open(encoding="utf-8", errors="ignore") as log:
                yield from log
        except OSError:
            continue


def _vr_log_ms(match: re.Match, tz: dt.timezone) -> int:
    stamp = dt.datetime.strptime(match[1], "%b %d %Y %H:%M:%S").replace(tzinfo=tz)
    return int(stamp.timestamp() * 1000) + int(((match[2] or "") + "000")[:3])


def _is_pid_running(pid: int) -> bool:
    """Zero-dependency OS process liveness check (Windows ctypes / POSIX os.kill)."""
    if pid <= 0:
        return False
    if sys.platform == "win32":
        try:
            import ctypes

            SYNCHRONIZE = 0x00100000
            PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
            STILL_ACTIVE = 259
            kernel32 = ctypes.windll.kernel32
            handle = kernel32.OpenProcess(SYNCHRONIZE | PROCESS_QUERY_LIMITED_INFORMATION, False, int(pid))
            if not handle:
                return False
            try:
                exit_code = ctypes.c_ulong(0)
                if kernel32.GetExitCodeProcess(handle, ctypes.byref(exit_code)):
                    return exit_code.value == STILL_ACTIVE
                return False
            finally:
                kernel32.CloseHandle(handle)
        except Exception:
            return False
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def parse_vrmonitor_standby_intervals(
    logs_dir: Path,
    tz: dt.timezone = DEFAULT_TZ,
    close_open_at_ms: int | None = None,
    open_start_out: list[int] | None = None,
) -> list[tuple[int, int]]:
    """
    Parse SteamVR `vrmonitor.previous.txt` & `vrmonitor.txt` to extract headset standby
    intervals before applying the grace period. An open interval ends at
    `close_open_at_ms` for this scan only. A real wake at that instant is final.
    """
    intervals: list[tuple[int, int]] = []
    standby_start: int | None = None
    for fname in ("vrmonitor.previous.txt", "vrmonitor.txt"):
        fp = logs_dir / fname
        if not fp.exists():
            continue
        try:
            lines = fp.read_text(encoding="utf-8", errors="ignore").splitlines()
        except OSError:
            continue
        for ln in lines:
            m = VRMON_TS_RE.match(ln.strip())
            if not m:
                continue
            body = m.group(3)
            if "SteamVRSystemState_" not in body:
                continue
            try:
                ts_ms = _vr_log_ms(m, tz)
            except ValueError:
                continue
            if "to 'SteamVRSystemState_Standby'" in body:
                if standby_start is None:
                    standby_start = ts_ms
            elif "from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Ready'" in body or (
                "from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_Shutdown" in body
            ) or "from 'SteamVRSystemState_Standby' to 'SteamVRSystemState_NotReady'" in body:
                if standby_start is not None and ts_ms > standby_start:
                    intervals.append((standby_start, ts_ms))
                standby_start = None
    if standby_start is not None and close_open_at_ms is not None and close_open_at_ms > standby_start:
        intervals.append((standby_start, close_open_at_ms))
        if open_start_out is not None:
            open_start_out.append(standby_start)
    intervals.sort()
    merged: list[tuple[int, int]] = []
    for s, e in intervals:
        if merged and s <= merged[-1][1]:
            merged[-1] = (merged[-1][0], max(merged[-1][1], e))
        else:
            merged.append((s, e))
    return merged


def _subtract_intervals(
    start_ms: int, end_ms: int, exclusions: list[tuple[int, int]]
) -> list[tuple[int, int]]:
    """Return active sub-intervals of [start_ms, end_ms] after removing standby exclusions."""
    if end_ms <= start_ms:
        return []
    if not exclusions:
        return [(start_ms, end_ms)]
    active: list[tuple[int, int]] = []
    cur = start_ms
    for ex_s, ex_e in exclusions:
        if ex_e <= cur:
            continue
        if ex_s >= end_ms:
            break
        if ex_s > cur:
            active.append((cur, min(ex_s, end_ms)))
        cur = max(cur, ex_e)
        if cur >= end_ms:
            break
    if cur < end_ms:
        active.append((cur, end_ms))
    return active


def _friendly_hmd_descriptor(vendor: str, model: str) -> tuple[str, str]:
    """Map SteamVR vendor/model strings to (deviceName, streamingClient)."""
    combo = f"{vendor} {model}".strip().lower()
    if "pico" in combo:
        if "4s" in combo or "921" in combo or "ultra" in combo:
            return "PCVR · PICO 4 Ultra", "PICO 互联 / SteamVR"
        return "PCVR · PICO", "PICO 互联 / SteamVR"
    if "virtualdesktop" in combo or "vd" == vendor.lower():
        return "PCVR · Virtual Desktop", "Virtual Desktop / SteamVR"
    if "quest 3s" in combo or "panther" in combo:
        return "PCVR · Meta Quest 3S", "Meta Link / SteamVR"
    if "quest 3" in combo or "eureka" in combo:
        return "PCVR · Meta Quest 3", "Meta Link / SteamVR"
    if "oculus" in combo or "meta" in combo or "quest" in combo:
        return "PCVR · Meta Quest", "Meta Link / SteamVR"
    if model.strip():
        return f"PCVR · {model.strip()}", "SteamVR 串流"
    return "PCVR (SteamVR)", "SteamVR 串流"


def _split_active_segments_by_day(
    segments: list[tuple[int, int]], tz: dt.tzinfo = DEFAULT_TZ
) -> list[tuple[int, int, int, str]]:
    """Split active intervals across midnight -> list of (startMs, endMs, activeMs, localDate)."""
    by_date: dict[str, list[tuple[int, int]]] = {}
    for seg_s, seg_e in segments:
        cur = seg_s
        while cur < seg_e:
            cur_dt = dt.datetime.fromtimestamp(cur / 1000.0, tz=tz)
            next_day = dt.datetime(
                cur_dt.year, cur_dt.month, cur_dt.day, tzinfo=tz
            ) + dt.timedelta(days=1)
            next_mid_ms = int(next_day.timestamp() * 1000)
            chunk_e = min(seg_e, next_mid_ms)
            d_str = cur_dt.strftime("%Y-%m-%d")
            by_date.setdefault(d_str, []).append((cur, chunk_e))
            cur = chunk_e
    out: list[tuple[int, int, int, str]] = []
    for d_str, chunks in sorted(by_date.items()):
        s_ms = min(c[0] for c in chunks)
        e_ms = max(c[1] for c in chunks)
        act_ms = sum(max(0, c[1] - c[0]) for c in chunks)
        out.append((s_ms, e_ms, act_ms, d_str))
    return out


def _session_part(item: dict[str, Any], start: int, end: int, date: str) -> dict[str, Any]:
    """Import sources encode the start timestamp as the final part of the id."""
    return {
        **item,
        "sessionId": f"{item['sessionId'].rsplit(':', 1)[0]}:{start}",
        "startTimeMs": start,
        "endTimeMs": end,
        "durationMs": end - start,
        "localDate": date,
    }


def _split_imported_session(
    item: dict[str, Any], tz: dt.tzinfo = DEFAULT_TZ
) -> list[dict[str, Any]]:
    span = (item["startTimeMs"], item["endTimeMs"])
    return [_session_part(item, s, e, day) for s, e, _, day in _split_active_segments_by_day([span], tz)]


def _deduplicate_sessions(
    sessions: list[dict[str, Any]], excluded: dict[str, list[tuple[int, int]]] | None = None,
) -> list[dict[str, Any]]:
    """Keep SteamVR first, then uncovered VRChat logs, then SRUM estimates."""
    transport_pkgs = {p for p, _ in SRUM_VR_EXECUTABLES.values() if not p.startswith("steam:")} | {"steam:250820"}

    def priority(s: dict[str, Any]) -> tuple[int, int]:
        if s["sessionId"].startswith("srum:"):
            rank = 3 if s["packageName"] in transport_pkgs else 2
        else:
            rank = 1 if s["sessionId"].startswith("pc-vrchat:") else 0
        return rank, -s["durationMs"]

    # Secondary logs can extend beyond the first/last active instant. Do
    # not fill a known standby gap with a VRChat or Windows estimate.
    idle = [span for spans in (excluded or {}).values() for span in spans]
    seen: set[str] = set()
    by_game: dict[tuple[str, str], list[tuple[int, int]]] = {}
    by_day: dict[str, list[tuple[int, int]]] = {}
    result = []
    for item in sorted(sessions, key=priority):
        if item["sessionId"] in seen:
            continue
        seen.add(item["sessionId"])
        if item["platform"] != "pcvr":
            result.append(item)
            continue
        day, pkg = item["localDate"], item["packageName"]
        game_spans = by_game.setdefault((day, pkg), [])
        day_spans = by_day.setdefault(day, [])
        start, end = item["startTimeMs"], item["endTimeMs"]
        # A streaming client is a fallback only for periods with no game data.
        covered = day_spans if pkg in transport_pkgs else game_spans
        if item["sessionId"].startswith("steamvr:"):
            # SteamVR duration already excludes standby and restart gaps.
            result.append(item)
        else:
            for s, e in _subtract_intervals(start, end, sorted(covered + idle)):
                result.append(_session_part(item, s, e, day))
        game_spans.append((start, end))
        day_spans.append((start, end))
    return sorted(result, key=lambda s: s["startTimeMs"])


class _GameRun(NamedTuple):
    spans: list[tuple[int, int]]
    vendor: str
    model: str


def recover_steam_gameprocess_logs(
    steam_roots: list[Path],
    extra_appids: set[str] | None = None,
    tz: dt.timezone = DEFAULT_TZ,
    min_duration_ms: int = MIN_PCVR_MS,
    include_live: bool = True,
    live_now_ms: int | None = None,
    pid_checker: Any = None,
    live_games_out: list[str] | None = None,
    pending_games_out: list[str] | None = None,
    *,
    started_after_ms: int = 0,
    run_ends_out: dict[str, int] | None = None,
    excluded_out: dict[str, list[tuple[int, int]]] | None = None,
) -> list[dict[str, Any]]:
    """
    Recover exact per-day, per-game PCVR streaming sessions from Steam's
    `logs/gameprocess_log.txt` (often retaining 4~6+ months of exact launches!),
    cross-checked against SteamVR `steamapps.vrmanifest` / `vrappconfig` to prevent
    2D games from leaking in, with automatic headset standby deduction from `vrmonitor.txt`.
    When `include_live=True`, also captures any currently-running VR game in real time so
    auto-sync works *while* streaming.
    """
    names_map, confirmed_vr = discover_steam_vr_catalog(steam_roots)
    allowed_vr = confirmed_vr | (set(KNOWN_STEAMVR_APPS.keys()) - {"250820"}) | (extra_appids or set())
    now_ts_ms = live_now_ms if live_now_ms is not None else int(time.time() * 1000)
    is_alive = pid_checker if pid_checker is not None else _is_pid_running

    sessions: list[dict[str, Any]] = []

    for root in steam_roots:
        logs_dir = root / "logs"
        if not logs_dir.exists():
            continue
        active: dict[str, dict[str, Any]] = {}
        completed: list[tuple[str, int, int, str, str]] = []

        for ln in _steam_log_lines(logs_dir, "gameprocess_log"):
            m = GAMEPROC_TS_RE.match(ln.strip())
            if not m:
                continue
            try:
                ts_dt = dt.datetime.strptime(m.group(1), "%Y-%m-%d %H:%M:%S").replace(tzinfo=tz)
                ts_ms = int(ts_dt.timestamp() * 1000)
            except ValueError:
                continue
            body = m.group(2)

            m_add = GAMEPROC_ADD_RE.search(body)
            if m_add:
                aid, pid = m_add.group(1), int(m_add.group(2))
                if aid != "250820":
                    if aid not in active:
                        active[aid] = {"start_ms": ts_ms, "is_vr": False, "vendor": "", "model": "", "pids": {pid}}
                    else:
                        active[aid]["pids"].add(pid)
                    if aid == "438100" and VRCHAT_NO_VR_RE.search(body):
                        active[aid]["desktop"] = True
                        active[aid]["is_vr"] = False
                continue

            m_untrack = GAMEPROC_UNTRACK_RE.search(body)
            if m_untrack:
                aid, pid = m_untrack.group(1), int(m_untrack.group(2))
                if aid in active:
                    active[aid]["pids"].discard(pid)
                continue

            m_vr = GAMEPROC_VR_RE.search(body)
            if m_vr:
                aid, vend, mod = m_vr.group(1), m_vr.group(2), m_vr.group(3)
                if aid != "250820" and not active.get(aid, {}).get("desktop"):
                    if aid not in active:
                        active[aid] = {"start_ms": ts_ms, "is_vr": True, "vendor": vend, "model": mod, "pids": set()}
                    else:
                        active[aid]["is_vr"] = True
                        if vend:
                            active[aid]["vendor"] = vend
                        if mod:
                            active[aid]["model"] = mod
                continue

            m_rem = GAMEPROC_REM_RE.search(body)
            if m_rem:
                aid = m_rem.group(1)
                info = active.pop(aid, None)
                if not info:
                    continue
                if info["is_vr"] and aid in allowed_vr and ts_ms > info["start_ms"]:
                    completed.append((aid, info["start_ms"], ts_ms, info["vendor"], info["model"]))

        # Capture genuinely live, still-running PCVR games while streaming!
        if include_live and active:
            for aid, info in active.items():
                if not info["is_vr"] or aid not in allowed_vr:
                    continue
                elapsed = now_ts_ms - info["start_ms"]
                if not (0 <= elapsed <= MAX_LIVE_PCVR_MS):
                    continue
                pids = info.get("pids") or set()
                if pids and any(is_alive(p) for p in pids):
                    if elapsed < min_duration_ms:
                        if pending_games_out is not None:
                            pending_games_out.append(aid)
                        continue
                    completed.append((aid, info["start_ms"], now_ts_ms, info["vendor"], info["model"]))
                    if live_games_out is not None:
                        live_games_out.append(names_map.get(aid, KNOWN_STEAMVR_APPS.get(aid, f"Steam App {aid}")))

        _append_vr_runs(
            sessions, logs_dir, completed, names_map, namespace="steam", tz=tz, now_ts_ms=now_ts_ms,
            started_after_ms=started_after_ms, min_duration_ms=min_duration_ms, run_ends_out=run_ends_out,
            pending_games_out=pending_games_out, excluded_out=excluded_out,
        )

    sessions.sort(key=lambda x: x["startTimeMs"])
    return sessions


def _runtime_headsets(logs_dir: Path) -> list[tuple[int, str, str]]:
    """SteamVR itself can identify the headset even without a Steam game ID."""
    events = []
    for line in _steam_log_lines(logs_dir, "gameprocess_log"):
        if "250820" not in line:
            continue
        stamp = GAMEPROC_TS_RE.match(line.strip())
        if not stamp:
            continue
        launch = GAMEPROC_VR_RE.search(stamp[2])
        removal = GAMEPROC_REM_RE.search(stamp[2])
        if launch and launch[1] == "250820":
            headset = launch[2], launch[3]
        elif removal and removal[1] == "250820":
            headset = "", ""
        else:
            continue
        try:
            when = to_ms(dt.datetime.strptime(stamp[1], "%Y-%m-%d %H:%M:%S"))
        except ValueError:
            continue
        events.append((when, *headset))
    return sorted(events, key=lambda event: event[0])


def _connection_headset(events: list[tuple[int, str, str]], start: int, end: int) -> tuple[str, str]:
    # The first VR-mode declaration can follow the compositor connection.
    # Don't carry a headset across runtime exits or guess between models.
    models = set()
    for when, vendor, model in reversed(events):
        if when > end:
            continue
        if not (vendor or model) or when < start - MAX_LIVE_PCVR_MS:
            break
        models.add((vendor, model))
        if when <= start:
            break
    return models.pop() if len(models) == 1 else ("", "")


def recover_openvr_game(
    steam_roots: list[Path], executable: str, app_name: str, *,
    started_after_ms: int, run_ends_out: dict[str, int], pending_games_out: list[str],
    live_now_ms: int | None = None,
) -> list[dict[str, Any]]:
    """Recover only completed compositor connections for one explicitly selected executable."""
    if (not isinstance(executable, str) or not executable.isprintable()
            or len("openvr:" + executable.lower()) > 255
            or not re.fullmatch(r'[^\\/:*?"<>|]+\.exe', executable, re.I)):
        raise ValueError("请指定单个 .exe 文件名")
    if not isinstance(app_name, str) or not app_name.strip():
        raise ValueError("请指定游戏名称")
    exe = executable.lower()
    connected = re.compile(r'External connection from "?(?:.*[\\/])?' + re.escape(exe) + r'"? (\d+)$', re.I)
    disconnected = re.compile(r"Process " + re.escape(exe[:-4]) + r" \((\d+)\) disconnected\b", re.I)
    now = live_now_ms if live_now_ms is not None else int(time.time() * 1000)
    sessions: list[dict[str, Any]] = []
    for root in steam_roots:
        logs_dir = root / "logs"
        events = []
        for line in _steam_log_lines(logs_dir, "vrcompositor"):
            stamp = VRMON_TS_RE.match(line.strip())
            if not stamp:
                continue
            opened = connected.match(stamp[3])
            event = opened or disconnected.match(stamp[3])
            if not event:
                continue
            try:
                when = _vr_log_ms(stamp, DEFAULT_TZ)
            except ValueError:
                continue
            if started_after_ms <= when <= now:
                events.append((when, event[1], bool(opened)))
        if not events:
            continue
        headsets = _runtime_headsets(logs_dir)
        active: dict[str, int] = {}
        completed = []
        # Rotated logs may overlap or contain opposite ends of one connection.
        for when, pid, opening in sorted(events, key=lambda event: event[0]):
            if opening:
                active[pid] = when
                continue
            start = active.pop(pid, None)
            # Discard startup probes before merging nearby restarts.
            if start is not None and when - start >= MIN_PCVR_MS:
                completed.append((exe, start, when, *_connection_headset(headsets, start, when)))
        _append_vr_runs(
            sessions, logs_dir, completed, {exe: app_name.strip()}, namespace="openvr",
            tz=DEFAULT_TZ, now_ts_ms=now, started_after_ms=started_after_ms, min_duration_ms=MIN_PCVR_MS,
            run_ends_out=run_ends_out, pending_games_out=pending_games_out,
        )
    return sorted(sessions, key=lambda s: s["startTimeMs"])


def _append_vr_runs(
    sessions: list[dict[str, Any]],
    logs_dir: Path,
    completed: list[tuple[str, int, int, str, str]],
    names_map: dict[str, str],
    *,
    namespace: str,
    tz: dt.timezone,
    now_ts_ms: int,
    started_after_ms: int,
    min_duration_ms: int,
    run_ends_out: dict[str, int] | None,
    pending_games_out: list[str] | None,
    excluded_out: dict[str, list[tuple[int, int]]] | None = None,
) -> None:
    """Apply the same standby, restart, enrolment and midnight rules to both launch sources."""
    if not completed:
        return
    seen_ids = {s["sessionId"] for s in sessions}
    open_start: list[int] = []
    breaks = parse_vrmonitor_standby_intervals(
        logs_dir, tz=tz, close_open_at_ms=now_ts_ms, open_start_out=open_start,
    )
    # Classify each continuous break before intersecting it with a run or midnight.
    standby_intervals = [(a, b) for a, b in breaks if b - a > STANDBY_GRACE_MS]
    undecided = bool(open_start) and now_ts_ms - open_start[0] <= STANDBY_GRACE_MS

    # Coalesce rapid restarts / crash-relaunch of the same VR game within 5 minutes
    completed.sort(key=lambda x: x[1])
    grouped_by_app: dict[str, list[_GameRun]] = {}
    for aid, s_ms, e_ms, vend, mod in completed:
        # Apply enrolment before joining rapid restarts or splitting at midnight.
        if s_ms < started_after_ms:
            continue
        runs = grouped_by_app.setdefault(aid, [])
        previous = runs[-1] if runs else None
        if not previous or s_ms - previous.spans[-1][1] > 5 * 60_000:
            runs.append(_GameRun([(s_ms, e_ms)], vend, mod))
            continue
        # Rotation can repeat launches. Merge overlapping ranges and keep
        # genuine gaps separate, even though a rapid restart is one run.
        last_start, last_end = previous.spans[-1]
        if s_ms <= last_end:
            previous.spans[-1] = (last_start, max(last_end, e_ms))
        else:
            previous.spans.append((s_ms, e_ms))
        runs[-1] = _GameRun(previous.spans, previous.vendor or vend, previous.model or mod)

    for aid, runs in grouped_by_app.items():
        app_name = names_map.get(aid, f"Steam App {aid}")
        pkg = f"{namespace}:{aid}"
        for intervals, vend, mod in runs:
            # A short open break could still become a long one. Watchers must
            # not commit a provisional day or advance the exit-time checkpoint.
            if undecided and pending_games_out is not None and intervals[-1][1] > open_start[0]:
                pending_games_out.append(aid)
                continue
            if excluded_out is not None:
                for s, e in intervals:
                    for a, b in standby_intervals:
                        if a < e and b > s:
                            excluded_out.setdefault(pkg, []).append((max(a, s), min(b, e)))
            active_segs = [
                active_part
                for s_ms, e_ms in intervals
                for active_part in _subtract_intervals(s_ms, e_ms, standby_intervals)
            ]
            if not active_segs:
                continue
            device_name, stream_client = _friendly_hmd_descriptor(vend, mod)
            if sum(e - s for s, e in active_segs) < min_duration_ms:
                continue
            for p_start, p_end, act_ms, d_str in _split_active_segments_by_day(active_segs, tz=tz):
                sid = f"steamvr:{pkg}:{p_start}"
                if sid in seen_ids:
                    continue
                seen_ids.add(sid)
                if run_ends_out is not None:
                    # Stable even when SteamVR rotates its shorter standby logs.
                    run_ends_out[sid] = intervals[-1][1]
                sessions.append(
                    {
                        "sessionId": sid,
                        "deviceId": "pc-steamvr",
                        "deviceName": device_name,
                        "platform": "pcvr",
                        "packageName": pkg,
                        "appName": app_name,
                        "category": "streaming",
                        "startTimeMs": p_start,
                        "endTimeMs": p_end,
                        "durationMs": act_ms,
                        "localDate": d_str,
                        "streamingClient": stream_client,
                    }
                )


def recover_all_local_pcvr(
    explicit_steam_path: str | None = None,
    extra_appids: set[str] | None = None,
    include_all_steam: bool = False,
    include_live: bool = True,
    vrchat_dir: Path | None = None,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]], dict[str, Any]]:
    """
    One-shot local PCVR recovery:
    1. Exact per-day PCVR game sessions from Steam `gameprocess_log.txt` (+ `vrmonitor.txt` standby deduction + live ongoing VR games)
    2. VRChat local `output_log_*.txt` sessions (for older days before Steam log rotation)
    3. Steam `localconfig.vdf` lifetime baselines (with exact recovered hours subtracted to prevent double counting)
    """
    roots = discover_steam_roots(explicit_steam_path)
    app_names, confirmed_vr = discover_steam_vr_catalog(roots)
    all_extra = (extra_appids or set()) | confirmed_vr

    live_games: list[str] = []
    pending_games: list[str] = []
    excluded: dict[str, list[tuple[int, int]]] = {}
    steam_sessions = recover_steam_gameprocess_logs(
        roots,
        extra_appids=all_extra,
        include_live=include_live,
        live_games_out=live_games,
        pending_games_out=pending_games,
        excluded_out=excluded,
    )
    extra = [] if "438100" in pending_games else recover_vrchat_logs(vrchat_dir)
    all_sessions = _deduplicate_sessions(steam_sessions + extra, excluded)
    vdfs = discover_steam_vdfs(explicit_steam_path)
    baselines = recover_steam_local(
        vdfs,
        extra_appids=all_extra,
        include_all=include_all_steam,
        recovered_sessions=all_sessions,
        app_names=app_names,
        excluded=excluded,
    )
    pending_packages = sorted({f"steam:{aid}" for aid in pending_games})
    baselines = [b for b in baselines if b["packageName"] not in pending_packages]
    meta = {
        "steamRoots": [str(r) for r in roots],
        "steamSessionCount": len(steam_sessions),
        "vrchatExtraSessionCount": len(all_sessions) - len(steam_sessions),
        "baselineCount": len(baselines),
        "liveGames": sorted(set(live_games)),
        "hasPendingLive": bool(pending_games),
        "pendingPackages": pending_packages,
        "standbyByPackage": excluded,
    }
    return all_sessions, baselines, meta


def recover_steam_web_api(
    steam_id: str,
    api_key: str,
    extra_appids: set[str] | None = None,
    include_all: bool = False,
) -> list[dict[str, Any]]:
    url = (
        "https://api.steampowered.com/IPlayerService/GetOwnedGames/v0001/"
        f"?key={api_key}&steamid={steam_id}&include_appinfo=1&include_played_free_games=1&format=json"
    )
    cutoff = int(time.time() * 1000)
    with urllib.request.urlopen(url, timeout=15) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    games = data.get("response", {}).get("games") or []
    allowed = set(KNOWN_STEAMVR_APPS.keys()) | (extra_appids or set())
    baselines: list[dict[str, Any]] = []

    for g in games:
        appid = str(g.get("appid") or "")
        mins = int(g.get("playtime_forever") or 0)
        if not appid or appid == "250820" or mins <= 0:
            continue
        name = str(g.get("name") or KNOWN_STEAMVR_APPS.get(appid) or f"Steam {appid}")
        is_vr_name = " vr" in f" {name.lower()}" or name.lower().endswith("vr")
        if not include_all and appid not in allowed and not is_vr_name:
            continue
        baselines.append(_steam_snapshot(appid, name, mins, cutoff, "Steam Web API 导入"))
    return _reconcile_steam_baselines(baselines, [])


# ---------------------------------------------------------------------------
# 2. VRChat local logs -> Exact daily sessions!
# ---------------------------------------------------------------------------

VRCHAT_TS_RE = re.compile(
    r"^(\d{4}\.\d{2}\.\d{2})\s+(\d{2}:\d{2}:\d{2})(?:\s+(?:Debug|Info|Log|Warning)\s+-\s+)?",
    re.I,
)
VRCHAT_DESKTOP_RE = re.compile(r"""(?:Arg:\s*["']?--no-vr["']?|VR Disabled)\s*$""", re.I)
VRCHAT_HEADSET_RE = re.compile(
    r"(?:SteamVR HMD Model:\s*(?!(?:None|Unknown|Null|N/A)\s*$)\S"
    r"|(?:<b>)?\[SteamVR\](?:</b>)?\s+Initialized\.\s+Connected to\s+\S"
    r"|VR Enabled\s*$)", re.I
)


def recover_vrchat_logs(log_dir: Path | None = None) -> list[dict[str, Any]]:
    if log_dir is None:
        log_dir = _vrchat_log_dir()
    if not log_dir.exists():
        return []

    sessions: list[dict[str, Any]] = []
    for path in sorted(log_dir.glob("output_log_*.txt")):
        first_dt: dt.datetime | None = None
        last_dt: dt.datetime | None = None
        headset = False
        try:
            with path.open("r", encoding="utf-8", errors="ignore") as f:
                for line in f:
                    m = VRCHAT_TS_RE.match(line)
                    if not m:
                        continue
                    # Only inspect the actual log message, not chat or world text.
                    # Both modes mention OpenXR and even "XR Device: None".
                    message = line[m.end():].strip()
                    if VRCHAT_DESKTOP_RE.fullmatch(message):
                        headset = False
                        break
                    if VRCHAT_HEADSET_RE.match(message):
                        headset = True
                    try:
                        ts = dt.datetime.strptime(f"{m.group(1)} {m.group(2)}", "%Y.%m.%d %H:%M:%S")
                    except ValueError:
                        continue
                    if first_dt is None:
                        first_dt = ts
                    last_dt = ts
        except OSError:
            continue

        if headset and first_dt and last_dt:
            start_ms = to_ms(first_dt)
            end_ms = to_ms(last_dt)
            dur_ms = end_ms - start_ms
            if dur_ms >= 60_000:
                sessions.extend(_split_imported_session(
                    {
                        "sessionId": f"pc-vrchat:steam:438100:{start_ms}",
                        "deviceId": "pc-forensics",
                        "deviceName": "PCVR 历史日志",
                        "platform": "pcvr",
                        "packageName": "steam:438100",
                        "appName": "VRChat (PCVR)",
                        "category": "streaming",
                        "startTimeMs": start_ms,
                        "endTimeMs": end_ms,
                        "durationMs": dur_ms,
                        "localDate": local_date_from_ms(start_ms),
                        "streamingClient": "VRChat Log",
                        "vrConfirmed": True,
                    }
                ))
    return _deduplicate_sessions(sessions)


# ---------------------------------------------------------------------------
# 3. Apple Health export.xml (PICO 运动中心 / Meta Move) -> Exact daily sessions!
# ---------------------------------------------------------------------------

def recover_apple_health_xml(xml_path: Path) -> list[dict[str, Any]]:
    if not xml_path.exists():
        return []

    sessions: list[dict[str, Any]] = []
    vr_source_keywords = ("pico", "oculus", "meta", "horizon", "quest")
    for _, elem in ET.iterparse(str(xml_path), events=("end",)):
        if elem.tag != "Workout":
            continue
        source_name = (elem.attrib.get("sourceName") or "").strip()
        source_low = source_name.lower()
        if not any(k in source_low for k in vr_source_keywords):
            elem.clear()
            continue

        start_raw = elem.attrib.get("startDate") or ""
        end_raw = elem.attrib.get("endDate") or ""
        try:
            start_dt = dt.datetime.strptime(start_raw, "%Y-%m-%d %H:%M:%S %z")
            end_dt = dt.datetime.strptime(end_raw, "%Y-%m-%d %H:%M:%S %z")
        except ValueError:
            elem.clear()
            continue

        start_ms = int(start_dt.timestamp() * 1000)
        end_ms = int(end_dt.timestamp() * 1000)
        dur_ms = max(0, end_ms - start_ms)
        if dur_ms < 60_000:
            elem.clear()
            continue

        is_pico = "pico" in source_low
        plat = "pico" if is_pico else "quest"
        pkg = "com.picovr.fitness.history" if is_pico else "com.oculus.move.history"
        app_name = "PICO 运动中心记录" if is_pico else "Meta Move 历史记录"

        sessions.extend(_split_imported_session(
            {
                "sessionId": f"apple-health:{plat}:{start_ms}",
                "deviceId": f"health-import-{plat}",
                "deviceName": "PICO 历史(健康导入)" if is_pico else "Quest 历史(健康导入)",
                "platform": plat,
                "packageName": pkg,
                "appName": app_name,
                "category": "standalone",
                "startTimeMs": start_ms,
                "endTimeMs": end_ms,
                "durationMs": dur_ms,
                "localDate": start_dt.strftime("%Y-%m-%d"),
                "streamingClient": "",
            },
            start_dt.tzinfo or DEFAULT_TZ,
        ))
        elem.clear()

    return sessions


# ---------------------------------------------------------------------------
# 4. Meta "Download Your Information" JSON archive -> Quest historical sessions
# ---------------------------------------------------------------------------

def _extract_meta_events(obj: Any, out: list[tuple[int, str, int]]) -> None:
    if isinstance(obj, list):
        for item in obj:
            _extract_meta_events(item, out)
    elif isinstance(obj, dict):
        ts = obj.get("timestamp")
        title = str(obj.get("title") or obj.get("name") or obj.get("app_name") or "").strip()
        dur_sec = obj.get("duration") or obj.get("duration_seconds") or obj.get("playtime_seconds") or 0
        if isinstance(ts, (int, float)) and ts > 1_400_000_000:
            ts_int = int(ts) if ts < 10_000_000_000 else int(ts // 1000)
            dur_int = int(dur_sec) if isinstance(dur_sec, (int, float)) else 0
            if not title and isinstance(obj.get("data"), list):
                for d in obj["data"]:
                    if isinstance(d, dict) and d.get("text"):
                        title = str(d["text"])
                        break
            if title and any(
                k in title.lower()
                for k in ("played", "launched", "quest", "vr", "beat saber", "virtual desktop", "vrchat", "app")
            ):
                out.append((ts_int, title[:100], dur_int))
        for v in obj.values():
            if isinstance(v, (dict, list)):
                _extract_meta_events(v, out)


def recover_meta_archive(archive_path: Path) -> list[dict[str, Any]]:
    raw_events: list[tuple[int, str, int]] = []
    if archive_path.is_file() and archive_path.suffix.lower() == ".zip":
        with zipfile.ZipFile(archive_path, "r") as zf:
            for name in zf.namelist():
                if not name.lower().endswith(".json"):
                    continue
                if not any(k in name.lower() for k in ("app", "game", "oculus", "horizon", "vr", "activity")):
                    continue
                try:
                    data = json.loads(zf.read(name).decode("utf-8", errors="ignore"))
                    _extract_meta_events(data, raw_events)
                except Exception:
                    continue
    elif archive_path.is_dir():
        for p in archive_path.rglob("*.json"):
            try:
                data = json.loads(p.read_text(encoding="utf-8", errors="ignore"))
                _extract_meta_events(data, raw_events)
            except Exception:
                continue

    sessions: list[dict[str, Any]] = []
    seen: set[str] = set()
    for ts_sec, title, dur_sec in sorted(raw_events, key=lambda x: x[0]):
        start_ms = ts_sec * 1000
        # 若 Meta 仅记录了启动时间戳未附带时长，则默认按 15 分钟估算点亮热力图（保留标注）
        dur_ms = (dur_sec if dur_sec > 0 else 900) * 1000
        clean_name = re.sub(r"^You played\s+", "", title, flags=re.IGNORECASE).strip() or "Meta Quest App"
        pkg = "meta.archive." + re.sub(r"[^a-z0-9]+", "_", clean_name.lower()).strip("_")
        sid = f"meta-dyi:{pkg}:{start_ms}"
        if sid in seen:
            continue
        seen.add(sid)
        is_stream = any(k in clean_name.lower() for k in ("virtual desktop", "steam link", "air link", "alvr"))
        sessions.extend(_split_imported_session(
            {
                "sessionId": sid,
                "deviceId": "meta-archive-import",
                "deviceName": "Meta Quest (官方归档)",
                "platform": "quest",
                "packageName": pkg,
                "appName": clean_name,
                "category": "streaming" if is_stream else "standalone",
                "startTimeMs": start_ms,
                "endTimeMs": start_ms + dur_ms,
                "durationMs": dur_ms,
                "localDate": local_date_from_ms(start_ms),
                "streamingClient": clean_name if is_stream else "",
            }
        ))
    return sessions


# ---------------------------------------------------------------------------
# 5. Windows SRUM CSV (SrumECmd AppResourceUseInfo) -> 60-day hourly PCVR sessions!
# ---------------------------------------------------------------------------

def recover_srum_csv(csv_path: Path) -> list[dict[str, Any]]:
    if not csv_path.exists():
        return []

    sessions: list[dict[str, Any]] = []
    with csv_path.open("r", encoding="utf-8-sig", errors="ignore", newline="") as f:
        reader = csv.DictReader(f)
        for row in reader:
            exe_raw = (row.get("ExeInfo") or row.get("AppId") or row.get("Executable") or "").strip()
            exe_name = Path(exe_raw.replace("\\", "/")).name.lower()
            matched = SRUM_VR_EXECUTABLES.get(exe_name)
            if not matched:
                continue

            ts_raw = (row.get("Timestamp") or row.get("TimeStamp") or "").strip()
            fg_raw = (
                row.get("FaceTime")
                or row.get("ForegroundDuration")
                or row.get("ForegroundCycleTime")
                or "0"
            ).strip()
            try:
                # SrumECmd Timestamp is ISO-like "2026-11-10 21:00:00"
                ts_clean = ts_raw.replace("T", " ").split(".")[0].rstrip("Z")
                ts_dt = dt.datetime.strptime(ts_clean, "%Y-%m-%d %H:%M:%S")
                # FaceTime in SRUM is in 100-nanosecond ticks or seconds; normalize cleanly
                fg_val = float(fg_raw)
                if fg_val > 10_000_000:  # 100ns ticks
                    dur_ms = int(fg_val / 10_000.0)
                elif fg_val > 3600:  # milliseconds
                    dur_ms = int(fg_val)
                else:  # seconds
                    dur_ms = int(fg_val * 1000.0)
            except ValueError:
                continue

            dur_ms = min(dur_ms, 3_600_000)  # cap at 1h per hourly SRUM bucket
            if dur_ms < 60_000:
                continue

            pkg, app_name = matched
            end_ms = to_ms(ts_dt)
            start_ms = end_ms - dur_ms
            sessions.extend(_split_imported_session(
                {
                    "sessionId": f"srum:{pkg}:{start_ms}",
                    "deviceId": "pc-srum-60d",
                    "deviceName": "Windows PC (SRUM 60天)",
                    "platform": "pcvr",
                    "packageName": pkg,
                    "appName": app_name,
                    "category": "streaming",
                    "startTimeMs": start_ms,
                    "endTimeMs": end_ms,
                    "durationMs": dur_ms,
                    "localDate": local_date_from_ms(start_ms),
                    "streamingClient": "Windows SRUM",
                }
            ))
    return _deduplicate_sessions(sessions)


# ---------------------------------------------------------------------------
# CLI & Push Helper
# ---------------------------------------------------------------------------

def _atomic_write(path: Path, data: bytes) -> None:
    # Keep the temporary file on the same filesystem as the destination.
    stream = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    temp = Path(stream.name)
    try:
        with stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


def push_bundle(push_url: str, sync_key: str, bundle: dict[str, Any]) -> dict[str, Any]:
    url = push_url.rstrip("/") + "/api/v1/import"
    # Only a live upload can correct existing PCVR sessions downwards. An
    # exported JSON file is a backup and must not carry this source marker.
    if any(row.get("platform") == "pcvr" for key in ("sessions", "baselines") for row in bundle.get(key, [])):
        bundle = {**bundle, "device": {"deviceId": "pc-steamvr", "deviceName": "PCVR (SteamVR)", "platform": "pcvr"}}
    raw = json.dumps(bundle, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=raw,
        method="POST",
        headers={"Content-Type": "application/json; charset=utf-8"},
    )
    req.add_unredirected_header("Authorization", f"Bearer {sync_key}")
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def check_import_result(res: dict[str, Any], expected: int) -> None:
    if not isinstance(res, dict):
        raise ValueError("服务端未返回导入结果")
    counts = [res.get(key, 0) for key in ("accepted", "acceptedBaselines", "conflicts", "rejected")]
    if any(type(count) is not int or count < 0 for count in counts):
        raise ValueError("服务端返回的导入计数无效")
    accepted, accepted_baselines, conflicts, rejected = counts
    # Conflicts represent older snapshots or explicitly deleted rows.
    if rejected or accepted + accepted_baselines + conflicts != expected:
        raise ValueError(f"服务端未完整确认导入，拒收 {rejected} 条记录")


def login_and_get_token(push_url: str, account: str, password: str) -> str:
    login_url = push_url.rstrip("/") + "/api/v1/auth/login"
    login_req = urllib.request.Request(
        login_url,
        data=json.dumps(
            {"account": account, "password": password, "clientType": "cli"},
            ensure_ascii=False,
        ).encode("utf-8"),
        method="POST",
        headers={"Content-Type": "application/json; charset=utf-8"},
    )
    with urllib.request.urlopen(login_req, timeout=15) as resp:
        auth_data = json.loads(resp.read().decode("utf-8"))
        print(f"[账号登录成功] {auth_data['user']['username']}")
        return auth_data["token"]


def main() -> None:
    parser = argparse.ArgumentParser(
        description="VRTime PCVR 真实游戏采集与历史逐天记录抢救工具 (输出标准 VRTime v2 JSON)"
    )
    parser.add_argument(
        "--steam-vr-auto",
        nargs="?",
        const="AUTO",
        help="一键全量扫描本机 SteamVR 逐天精确游戏日志 + 待机扣除 + 存量基线（推荐！）",
    )
    parser.add_argument(
        "--watch",
        nargs="?",
        type=int,
        const=30,
        help="后台持续监听 SteamVR 串流游戏日志（默认每 30 秒检查一次并自动推送到云端）",
    )
    parser.add_argument("--steam-local", nargs="?", const="AUTO", help="扫描本机 Steam localconfig.vdf（可选指定目录或文件）")
    parser.add_argument("--steam-id", help="SteamID64（配合 --steam-api-key 从 Steam Web API 拉取）")
    parser.add_argument("--steam-api-key", help="Steam Web API Key")
    parser.add_argument("--steam-appids", help="额外纳入统计的 Steam AppID，逗号分隔")
    parser.add_argument("--all-steam", action="store_true", help="导入全部有游玩记录的 Steam 游戏而非仅 VR 白名单")
    parser.add_argument("--vrchat-logs", nargs="?", const="AUTO", help="扫描 VRChat 本地日志抢救逐天会话")
    parser.add_argument("--apple-health", help="解析 iOS 苹果健康 export.xml（含 PICO 运动中心历史）")
    parser.add_argument("--meta-archive", help="解析 Meta Download Your Information 导出的 ZIP 或目录")
    parser.add_argument("--srum-csv", help="解析 SrumECmd 导出的 AppResourceUseInfo CSV（抢救近 60 天 PCVR 串流）")
    parser.add_argument("-o", "--output", default="vrtime-recovery.json", help="输出 VRTime v2 JSON 路径")
    parser.add_argument("--push-url", help="直接推送到 VRTime 服务端地址（例如 http://127.0.0.1:8787）")
    parser.add_argument("--account", help="VRTime 账号用户名或邮箱（配合 --password 自动登录并推送）")
    parser.add_argument("--password", help="VRTime 账号密码")
    parser.add_argument("--sync-key", default="", help="Bearer Token 或显式配置的 VRTIME_SYNC_TOKEN（未指定 --account 时使用）")

    args = parser.parse_args()
    if args.push_url and (args.account is not None or args.password is not None):
        if not (args.account or "").strip() or not args.password:
            parser.error("使用账号推送时，请同时提供 --account 和 --password")
    extra_appids = {s.strip() for s in (args.steam_appids or "").split(",") if s.strip()}
    requested_path = args.steam_vr_auto or args.steam_local
    explicit = None if requested_path in (None, "AUTO") else requested_path
    vrc_dir = None if args.vrchat_logs in (None, "AUTO") else Path(args.vrchat_logs)
    pending: dict[str, Any] | None = None
    token = "" if args.account else args.sync_key
    out_path = Path(args.output)
    marker = out_path.with_name(out_path.name + ".pending")
    scope = b""
    if args.watch and args.push_url and (args.account or args.sync_key):
        identity = ["account", args.account] if args.account else ["key", args.sync_key]
        scope = json.dumps([args.push_url.rstrip("/"), identity]).encode("utf-8")

    def fingerprint(data: bytes) -> bytes:
        # Bind the exact export to this destination. Never write credentials
        # or a second copy of the session history to the retry marker.
        return hmac.new(scope, data, hashlib.sha256).hexdigest().encode("ascii")

    def run_once() -> bool:
        nonlocal pending, token
        if marker.exists():
            previous = out_path.read_bytes() if out_path.is_file() else b""
            if not scope or not previous or not hmac.compare_digest(marker.read_bytes(), fingerprint(previous)):
                parser.error("待传记录与当前服务器、账号或文件内容不符，已停止。请核对原文件或更换 -o 输出路径。")
            pending = json.loads(previous)
        sessions: list[dict[str, Any]] = []
        baselines: list[dict[str, Any]] = []
        poll_live = False
        excluded = {}
        waiting = []

        if args.steam_vr_auto or args.watch:
            s_found, b_found, meta = recover_all_local_pcvr(
                explicit_steam_path=explicit,
                extra_appids=extra_appids,
                include_all_steam=args.all_steam,
                vrchat_dir=vrc_dir,
            )
            poll_live = bool(meta["liveGames"] or meta["hasPendingLive"])
            excluded = meta.get("standbyByPackage", {})
            waiting = meta.get("pendingPackages", [])
            print(
                f"[SteamVR 真实游戏] 精确逐天会话 {meta['steamSessionCount']} 条"
                f"（+ VRChat 日志 {meta['vrchatExtraSessionCount']} 条），累计快照 {meta['baselineCount']} 项"
            )
            sessions.extend(s_found)
            baselines.extend(b_found)
        elif args.steam_local:
            vdfs = discover_steam_vdfs(explicit)
            found = recover_steam_local(vdfs, extra_appids=extra_appids, include_all=args.all_steam)
            print(f"[Steam 本地] 扫描 {len(vdfs)} 个 VDF -> 抢救 {len(found)} 款游戏历史存量")
            baselines.extend(found)

        if args.steam_id and args.steam_api_key:
            found = recover_steam_web_api(args.steam_id, args.steam_api_key, extra_appids=extra_appids, include_all=args.all_steam)
            print(f"[Steam Web API] 抢救 {len(found)} 款游戏历史存量")
            baselines.extend(b for b in found if b["packageName"] not in waiting)

        if args.vrchat_logs and not (args.steam_vr_auto or args.watch):
            found = recover_vrchat_logs(vrc_dir)
            print(f"[VRChat 日志] 抢救 {len(found)} 条逐天精确会话")
            sessions.extend(found)

        if args.apple_health:
            found = recover_apple_health_xml(Path(args.apple_health))
            print(f"[Apple Health / PICO 运动中心] 抢救 {len(found)} 条逐天精确会话")
            sessions.extend(found)

        if args.meta_archive:
            found = recover_meta_archive(Path(args.meta_archive))
            print(f"[Meta 官方归档] 抢救 {len(found)} 条历史活动记录")
            sessions.extend(found)

        if args.srum_csv:
            found = recover_srum_csv(Path(args.srum_csv))
            print(f"[Windows SRUM 60天] 抢救 {len(found)} 条逐小时/逐天串流记录")
            sessions.extend(found)

        # A log may rotate between a failed upload and our next attempt.
        # Keep missing rows, but prefer freshly collected corrections by ID.
        if pending is not None:
            for rows, key, id_key in ((sessions, "sessions", "sessionId"), (baselines, "baselines", "baselineId")):
                fresh = {row[id_key] for row in rows}
                for row in pending[key]:
                    if row[id_key] in fresh:
                        continue
                    # Pre-fix VRChat log/SRUM rows may be desktop sessions.
                    if (key == "sessions" and row["packageName"] == "steam:438100"
                            and not row[id_key].startswith("steamvr:") and not row.get("vrConfirmed")):
                        continue
                    rows.append(row)

        # All import modes must reconcile against the final set of exact records.
        sessions = _deduplicate_sessions(sessions, excluded)
        baselines = _reconcile_steam_baselines(baselines, sessions, excluded)
        bundle = {
            "app": "VRTime",
            "schemaVersion": 2,
            "exportedAtMs": int(time.time() * 1000),
            "sessionCount": len(sessions),
            "baselineCount": len(baselines),
            "sessions": sessions,
            "baselines": baselines,
        }

        raw = json.dumps(bundle, ensure_ascii=False, indent=2).encode("utf-8")
        _atomic_write(out_path, raw)
        if scope:
            _atomic_write(marker, fingerprint(raw))
        print(f"[完成] 已保存 {len(sessions)} 条精确会话 + {len(baselines)} 条历史存量 -> {out_path.resolve()}")

        if args.push_url:
            pending = bundle
            if not token and args.account:
                token = login_and_get_token(args.push_url, args.account, args.password)
            res = push_bundle(args.push_url, token, bundle)
            check_import_result(res, len(sessions) + len(baselines))
            if scope and hmac.compare_digest(marker.read_bytes(), fingerprint(raw)):
                marker.unlink()
            pending = None
            print(f"[云端推送成功] 服务端已入库: {res}")
        return poll_live

    if args.watch:
        interval = max(10, int(args.watch))
        print(f"[PCVR 守护模式] 已启动，每 {interval}s 检查 SteamVR 游戏日志变更并自动同步（Ctrl+C 退出）")
        last_sig = None
        poll_live = False
        try:
            while True:
                try:
                    extra_paths = [Path(p) for p in (args.apple_health, args.srum_csv) if p]
                    if explicit:
                        extra_paths.extend(discover_steam_vdfs(explicit))
                    if args.meta_archive:
                        archive = Path(args.meta_archive)
                        output = Path(args.output).resolve()
                        files = archive.rglob("*.json") if archive.is_dir() else [archive]
                        extra_paths.extend(path for path in files if path.resolve() != output)
                    sig = pcvr_source_signature(discover_steam_roots(explicit), vrc_dir, extra_paths)
                    if poll_live or sig != last_sig:
                        poll_live = run_once()
                        last_sig = sig
                except (OSError, ValueError, http.client.HTTPException, ET.ParseError, zipfile.BadZipFile) as exc:
                    if isinstance(exc, urllib.error.HTTPError):
                        if exc.code == 401 and args.account:
                            token = ""
                        exc.close()
                    print(f"[PCVR 守护模式] 采集或推送失败，将在 {interval}s 后重试: {exc}", file=sys.stderr)
                    last_sig = None
                time.sleep(interval)
        except KeyboardInterrupt:
            print("\n[PCVR 守护模式] 已安全停止。")
    else:
        run_once()


if __name__ == "__main__":
    main()
