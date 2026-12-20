"""Make a separate SQLite snapshot for a personal VRTime server, without local grants."""
import argparse
import os
import sqlite3
from contextlib import closing
from pathlib import Path


HISTORY = ("users", "devices", "play_sessions", "legacy_baselines", "game_aliases", "sync_clock")
PRIVACY = ("hidden_game_packages",)
LOCAL = ("auth_tokens", "pairing_codes", "profile_shares", "server_settings")


def prepare(source: Path, destination: Path) -> dict[str, int]:
    """Read a consistent snapshot (including WAL), never modifying the original."""
    if destination.exists():
        raise FileExistsError(destination)
    with closing(sqlite3.connect(":memory:")) as copy:
        uri = source.resolve().as_uri() + "?mode=ro"
        with closing(sqlite3.connect(uri, uri=True)) as db:
            db.backup(copy)
        tables = {row[0] for row in copy.execute(
            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'"
        )}
        # Older databases predate per-game visibility. Never drop an existing
        # privacy list when a migrated player later enables a new share link.
        if not set(HISTORY + LOCAL) <= tables <= set(HISTORY + LOCAL + PRIVACY):
            raise ValueError("数据库表与 VRTime 1.5 不匹配，请先核对版本和迁移范围")
        with copy:
            for table in LOCAL:
                copy.execute(f"DELETE FROM {table}")
        if copy.execute("PRAGMA integrity_check").fetchall() != [("ok",)] or copy.execute(
            "PRAGMA foreign_key_check"
        ).fetchone():
            raise ValueError("迁移副本未通过 SQLite 完整性检查")
        counts = {t: copy.execute(f"SELECT count(*) FROM {t}").fetchone()[0]
                  for t in HISTORY + PRIVACY if t in tables}

        # Only write the compacted database. Deleted tokens must not survive on free pages.
        fd = os.open(destination, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        os.close(fd)
        try:
            copy.execute("VACUUM INTO ?", (str(destination),))
        except BaseException:
            destination.unlink(missing_ok=True)
            raise
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="生成只含账号和游玩历史的 VRTime 1.5 数据库副本")
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path, help="未使用的新文件路径，请放在私有目录中")
    args = parser.parse_args()
    print(prepare(args.source, args.destination))
