"""Online SQLite backup. Keep only verified snapshots, never rotate manual copies."""
import os
import sqlite3
import sys
import tempfile
from datetime import datetime, timezone
from pathlib import Path


def backup(source, directory):
    os.umask(0o077)
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    name = datetime.now(timezone.utc).strftime("vault-%Y%m%dT%H%M%S%fZ.db")
    fd, path = tempfile.mkstemp(dir=directory)
    os.close(fd)
    tmp = Path(path)
    try:
        from contextlib import closing
        with closing(sqlite3.connect(source.resolve().as_uri() + "?mode=ro", uri=True)) as db:
            with closing(sqlite3.connect(tmp)) as copy:
                db.backup(copy)
                if copy.execute("PRAGMA integrity_check").fetchall() != [("ok",)] or copy.execute("PRAGMA foreign_key_check").fetchone():
                    raise RuntimeError("Backup integrity check failed")
                for table in ("accounts", "documents", "sessions", "document_metadata"):
                    copy.execute("SELECT 1 FROM " + table + " LIMIT 1")
        tmp.replace(directory / name)
        for old in sorted(directory.glob("vault-????????T????????????Z.db"))[:-14]:
            old.unlink()
        print("Verified", name)
    finally:
        tmp.unlink(missing_ok=True)


if __name__ == "__main__":
    backup(Path(sys.argv[1]), Path(sys.argv[2]))
