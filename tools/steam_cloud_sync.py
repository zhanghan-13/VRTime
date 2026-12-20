"""Windows companion for a remote VRTime account. See windows_cloud_sync.ps1."""

from __future__ import annotations

import hashlib
import http.client
import json
import os
import sys
import time
import urllib.error
from pathlib import Path
from urllib.parse import urlsplit

from vrtime_recover import (
    _atomic_write, check_import_result, discover_steam_roots, pcvr_source_signature,
    push_bundle, recover_steam_gameprocess_logs,
)


def save(path: Path, data: dict) -> None:
    _atomic_write(path, json.dumps(data, ensure_ascii=False).encode("utf-8"))


def sync_once(config: dict, folder: Path, roots: list[Path], waiting: list[str] | None = None) -> int:
    server = config["server"]
    since = config["sinceMs"]
    if (urlsplit(server).scheme != "https" or not config["userId"] or not config["token"]
            or type(since) is not int or since <= 0):
        raise ValueError("请重新配置 VRTime 云同步")
    # Token renewal keeps the queue. A different server or user never inherits it.
    scope = json.dumps([server, config["userId"], since]).encode()
    path = folder / (hashlib.sha256(scope).hexdigest() + ".json")
    state = json.loads(path.read_bytes()) if path.exists() else {"through": {}, "pending": {}}
    through, pending = state["through"], state["pending"]
    run_ends: dict[str, int] = {}
    sessions = recover_steam_gameprocess_logs(
        roots, include_live=False, started_after_ms=since, run_ends_out=run_ends,
        pending_games_out=waiting if waiting is not None else [],
    )
    # Compare against the previous scan for the whole batch. All days of one
    # game share a Steam exit time, even when that game ended during standby.
    for row in sessions:
        sid = row["sessionId"]
        if run_ends[sid] > through.get(row["packageName"], 0):
            pending[sid] = row
    if not pending:
        return 0
    for row in sessions:
        pkg = row["packageName"]
        through[pkg] = max(through.get(pkg, 0), run_ends[row["sessionId"]])
    # Commit the scan position and unsent rows together before any network I/O.
    # A retry can then use the original durations even if Steam rotated its logs.
    save(path, state)
    rows = list(pending.values())
    result = push_bundle(server, config["token"], {"sessions": rows})
    check_import_result(result, len(rows))
    pending.clear()
    save(path, state)
    return result.get("accepted", 0)


def watch(config: dict, folder: Path, stopped) -> None:
    previous = None
    while not stopped(0):
        try:
            roots = discover_steam_roots()
            signature = pcvr_source_signature(roots)
            waiting: list[str] = []
            count = sync_once(config, folder, roots, waiting) if signature != previous else 0
            status = {"state": "watching" if roots else "steam-not-found", "accepted": count}
            # A standby interval can cross 15 minutes without another log write.
            previous = None if waiting else signature
        except (OSError, ValueError, http.client.HTTPException) as exc:
            previous = None
            expired = isinstance(exc, urllib.error.HTTPError) and exc.code in (401, 403)
            if isinstance(exc, urllib.error.HTTPError):
                exc.close()
            status = {"state": "login-required" if expired else "retrying", "error": type(exc).__name__}
        save(folder / "status.json", {**status, "checkedAtMs": int(time.time() * 1000)})
        if stopped(30_000):
            return


def main() -> None:
    import _winapi

    # Task Scheduler stops the PowerShell launcher, not necessarily its child.
    # Wait on that actual process handle so we exit even if its PID gets reused.
    parent = _winapi.OpenProcess(_winapi.SYNCHRONIZE, False, os.getppid())
    try:
        config = json.loads(sys.stdin.readline())
        folder = Path(os.environ["LOCALAPPDATA"]) / "VRTime" / "SteamCloud"
        folder.mkdir(parents=True, exist_ok=True)
        watch(config, folder, lambda ms: _winapi.WaitForSingleObject(parent, ms) != _winapi.WAIT_TIMEOUT)
    finally:
        _winapi.CloseHandle(parent)


if __name__ == "__main__":
    main()
