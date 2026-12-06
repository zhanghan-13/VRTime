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
import json
import os
import re
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path
from typing import Any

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
    "1286880": "Red Matter 2",
    "749960": "Red Matter",
    "1063580": "After the Fall",
    "1387640": "Green Hell VR",
    "1541250": "Hubris",
    "908520": "fpsVR",
    "382110": "Virtual Desktop Classic",
}

SRUM_VR_EXECUTABLES: dict[str, tuple[str, str]] = {
    "vrserver.exe": ("steam:250820", "SteamVR 串流"),
    "vrmonitor.exe": ("steam:250820", "SteamVR 串流"),
    "virtualdesktop.streamer.exe": ("com.VirtualDesktop.Android", "Virtual Desktop 串流"),
    "pico connect.exe": ("com.pico.connect", "PICO 互联串流"),
    "picoconnect.exe": ("com.pico.connect", "PICO 互联串流"),
    "streamingassistant.exe": ("com.picovr.streamingassistant", "PICO 串流助手"),
    "oculusclient.exe": ("com.oculus.xrstreamingclient", "Meta Quest Link"),
    "vrchat.exe": ("steam:438100", "VRChat (PCVR)"),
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


def discover_steam_vdfs(explicit_path: str | None = None) -> list[Path]:
    if explicit_path:
        p = Path(explicit_path)
        if p.is_file():
            return [p]
        if p.is_dir():
            return sorted(p.rglob("localconfig.vdf"))
        return []
    candidates = [
        Path(r"C:\Program Files (x86)\Steam\userdata"),
        Path(r"C:\Program Files\Steam\userdata"),
        Path(r"D:\Steam\userdata"),
        Path(r"E:\Steam\userdata"),
        Path.home() / ".local" / "share" / "Steam" / "userdata",
    ]
    found: list[Path] = []
    for base in candidates:
        if base.exists():
            found.extend(sorted(base.glob("*/config/localconfig.vdf")))
    return found


def recover_steam_local(
    vdf_paths: list[Path],
    extra_appids: set[str] | None = None,
    include_all: bool = False,
) -> list[dict[str, Any]]:
    allowed = set(KNOWN_STEAMVR_APPS.keys()) | (extra_appids or set())
    merged: dict[str, int] = {}
    for p in vdf_paths:
        try:
            text = p.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        parsed = parse_vdf_apps_playtime(text)
        for appid, info in parsed.items():
            mins = info.get("playtime_min", 0)
            if mins <= 0:
                continue
            if not include_all and appid not in allowed:
                continue
            merged[appid] = max(merged.get(appid, 0), mins)

    baselines: list[dict[str, Any]] = []
    now = int(time.time() * 1000)
    for appid, mins in sorted(merged.items(), key=lambda kv: kv[1], reverse=True):
        name = KNOWN_STEAMVR_APPS.get(appid, f"Steam App {appid}")
        baselines.append(
            {
                "baselineId": f"steam_import:pcvr:steam:{appid}",
                "platform": "pcvr",
                "packageName": f"steam:{appid}",
                "appName": name,
                "category": "streaming",
                "durationMs": mins * 60_000,
                "source": "steam_import",
                "note": f"Steam 本地记录导入 ({mins / 60.0:.1f}h)",
                "updatedAtMs": now,
            }
        )
    return baselines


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
    with urllib.request.urlopen(url, timeout=15) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    games = data.get("response", {}).get("games") or []
    allowed = set(KNOWN_STEAMVR_APPS.keys()) | (extra_appids or set())
    baselines: list[dict[str, Any]] = []
    now = int(time.time() * 1000)

    for g in games:
        appid = str(g.get("appid") or "")
        mins = int(g.get("playtime_forever") or 0)
        if not appid or mins <= 0:
            continue
        name = str(g.get("name") or KNOWN_STEAMVR_APPS.get(appid) or f"Steam {appid}")
        is_vr_name = " vr" in f" {name.lower()}" or name.lower().endswith("vr")
        if not include_all and appid not in allowed and not is_vr_name:
            continue
        baselines.append(
            {
                "baselineId": f"steam_import:pcvr:steam:{appid}",
                "platform": "pcvr",
                "packageName": f"steam:{appid}",
                "appName": name,
                "category": "streaming",
                "durationMs": mins * 60_000,
                "source": "steam_import",
                "note": f"Steam Web API 导入 ({mins / 60.0:.1f}h)",
                "updatedAtMs": now,
            }
        )
    return baselines


# ---------------------------------------------------------------------------
# 2. VRChat local logs -> Exact daily sessions!
# ---------------------------------------------------------------------------

VRCHAT_TS_RE = re.compile(r"^(\d{4}\.\d{2}\.\d{2})\s+(\d{2}:\d{2}:\d{2})")


def recover_vrchat_logs(log_dir: Path | None = None) -> list[dict[str, Any]]:
    if log_dir is None:
        local_low = Path.home() / "AppData" / "LocalLow" / "VRChat" / "VRChat"
        log_dir = local_low
    if not log_dir.exists():
        return []

    sessions: list[dict[str, Any]] = []
    for path in sorted(log_dir.glob("output_log_*.txt")):
        first_dt: dt.datetime | None = None
        last_dt: dt.datetime | None = None
        try:
            with path.open("r", encoding="utf-8", errors="ignore") as f:
                for line in f:
                    m = VRCHAT_TS_RE.match(line)
                    if not m:
                        continue
                    ts = dt.datetime.strptime(f"{m.group(1)} {m.group(2)}", "%Y.%m.%d %H:%M:%S")
                    if first_dt is None:
                        first_dt = ts
                    last_dt = ts
        except OSError:
            continue

        if first_dt and last_dt:
            start_ms = to_ms(first_dt)
            end_ms = to_ms(last_dt)
            dur_ms = end_ms - start_ms
            if dur_ms >= 60_000:
                sessions.append(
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
                    }
                )
    return sessions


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

        sessions.append(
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
            }
        )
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
        dur_ms = (dur_sec if dur_sec >= 60 else 900) * 1000
        clean_name = re.sub(r"^You played\s+", "", title, flags=re.IGNORECASE).strip() or "Meta Quest App"
        pkg = "meta.archive." + re.sub(r"[^a-z0-9]+", "_", clean_name.lower()).strip("_")
        sid = f"meta-dyi:{pkg}:{start_ms}"
        if sid in seen:
            continue
        seen.add(sid)
        is_stream = any(k in clean_name.lower() for k in ("virtual desktop", "steam link", "air link", "alvr"))
        sessions.append(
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
        )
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
            sessions.append(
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
            )
    return sessions


# ---------------------------------------------------------------------------
# CLI & Push Helper
# ---------------------------------------------------------------------------

def push_bundle(push_url: str, sync_key: str, bundle: dict[str, Any]) -> dict[str, Any]:
    url = push_url.rstrip("/") + "/api/v1/import"
    raw = json.dumps(bundle, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=raw,
        method="POST",
        headers={
            "Authorization": f"Bearer {sync_key}",
            "Content-Type": "application/json; charset=utf-8",
        },
    )
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def main() -> None:
    parser = argparse.ArgumentParser(
        description="VRTime 历史存量与逐天游玩记录抢救工具 (输出标准 VRTime v2 JSON)"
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
    parser.add_argument("--sync-key", default="vrtime-demo-key", help="Bearer Token 或旧版同步口令（未指定 --account 时使用）")

    args = parser.parse_args()
    extra_appids = {s.strip() for s in (args.steam_appids or "").split(",") if s.strip()}

    sessions: list[dict[str, Any]] = []
    baselines: list[dict[str, Any]] = []

    if args.steam_local:
        vdfs = discover_steam_vdfs(None if args.steam_local == "AUTO" else args.steam_local)
        found = recover_steam_local(vdfs, extra_appids=extra_appids, include_all=args.all_steam)
        print(f"[Steam 本地] 扫描 {len(vdfs)} 个 VDF -> 抢救 {len(found)} 款游戏历史存量")
        baselines.extend(found)

    if args.steam_id and args.steam_api_key:
        found = recover_steam_web_api(args.steam_id, args.steam_api_key, extra_appids=extra_appids, include_all=args.all_steam)
        print(f"[Steam Web API] 抢救 {len(found)} 款游戏历史存量")
        baselines.extend(found)

    if args.vrchat_logs:
        vrc_dir = None if args.vrchat_logs == "AUTO" else Path(args.vrchat_logs)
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

    bundle = {
        "app": "VRTime",
        "schemaVersion": 2,
        "exportedAtMs": int(time.time() * 1000),
        "sessionCount": len(sessions),
        "baselineCount": len(baselines),
        "sessions": sessions,
        "baselines": baselines,
    }

    out_path = Path(args.output)
    out_path.write_text(json.dumps(bundle, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"[完成] 已保存 {len(sessions)} 条精确会话 + {len(baselines)} 条历史存量 -> {out_path.resolve()}")

    if args.push_url:
        token = args.sync_key
        if args.account and args.password:
            login_url = args.push_url.rstrip("/") + "/api/v1/auth/login"
            login_req = urllib.request.Request(
                login_url,
                data=json.dumps(
                    {"account": args.account, "password": args.password, "clientType": "cli"},
                    ensure_ascii=False,
                ).encode("utf-8"),
                method="POST",
                headers={"Content-Type": "application/json; charset=utf-8"},
            )
            with urllib.request.urlopen(login_req, timeout=15) as resp:
                auth_data = json.loads(resp.read().decode("utf-8"))
                token = auth_data["token"]
                print(f"[账号登录成功] {auth_data['user']['username']}")
        res = push_bundle(args.push_url, token, bundle)
        print(f"[云端推送成功] 服务端已入库: {res}")


if __name__ == "__main__":
    main()
