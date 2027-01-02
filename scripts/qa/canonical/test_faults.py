"""Exercise the fault controller against a disposable SQLite transport on Linux CI.

This is a test double for the controller. Only native probes count at release.
"""

import json
import os
import signal
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from faults import faults
from parity import GateError, contract, load


def commit(path, page, fault):
    db = sqlite3.connect(path)
    db.execute("BEGIN IMMEDIATE")
    for row in page["records"]:
        db.execute("INSERT OR REPLACE INTO staging VALUES(?,?,?)",
                   (row["kind"], row["id"], json.dumps(row)))
    if page["changes_cursor"]:
        db.execute("DELETE FROM live")
        db.execute("INSERT INTO live SELECT payload FROM staging")
        db.execute("UPDATE state SET revision=?", (page["revision"],))
    cursor = page["next_cursor"] or page["changes_cursor"]
    db.execute("UPDATE state SET cursor=?, commits=commits+1", (cursor,))
    if fault == "before_commit":
        os.kill(os.getpid(), signal.SIGKILL)
    db.commit()
    if fault == "after_commit":
        os.kill(os.getpid(), signal.SIGKILL)
    db.close()


class LocalProbe:
    def __init__(self, path):
        self.path = path
        self.requests = []

    def __call__(self, action, **kwargs):
        db = sqlite3.connect(self.path)
        try:
            return self.run(db, action, **kwargs)
        finally:
            db.close()

    def run(self, db, action, **kwargs):
        if action == "reset":
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE state(cursor, commits, revision);
                INSERT INTO state VALUES(NULL, 0, NULL);
                CREATE TABLE staging(kind, id, payload, PRIMARY KEY(kind,id));
                CREATE TABLE live(payload);
                CREATE TABLE pending(id);
            """)
            return
        cursor, commits, revision = db.execute("SELECT * FROM state").fetchone()
        pending = [r[0] for r in db.execute("SELECT id FROM pending ORDER BY id")]
        if action == "pull":
            self.requests.append(cursor)
            if kwargs["fault"] == "disconnect":
                return {"disconnected": True}
            process = subprocess.run([sys.executable, __file__, str(self.path), kwargs["fault"]],
                                     input=contract.encode(kwargs["response"]), check=False)
            return {"signal": -process.returncode}
        if action == "add_offline":
            db.execute("INSERT INTO pending VALUES(?)", (kwargs["id"],))
            db.commit()
            return
        if action == "reopen_offline":
            rows = [load(r[0]) for r in db.execute("SELECT payload FROM live")]
            records = [r for r in rows if r["data"] is not None]
            published = None
            if revision:
                today = next(r["data"] for r in records if r["kind"] == "today")
                published = dict(version=1, reporting_time_zone="America/Chicago", revision=revision,
                                 reporting_date=today["date"], records=records)
            return dict(requests=self.requests.copy(), cursor=cursor, commits=commits,
                        pending=pending, overlay=pending, published=published)
        if action == "reconnect":
            self.requests.append(cursor)
            snapshot = load((contract.ROOT / "expected.json").read_text())["changes"]
            workouts = []
            for key in pending:
                workout = next(r for r in load(contract.encode(snapshot["records"])) if r["kind"] == "workout")
                workout["id"] = key
                workout["data"]["sources"] = [dict(ecosystem="hearth_fit", origin_record_id=key,
                                                    device_id="qa", revision=1)]
                workouts.append(workout)
            commit(self.path, dict(revision=13, next_cursor=None, changes_cursor="next",
                                   records=workouts), None)
            db.execute("DELETE FROM pending")
            db.commit()
            return dict(uploaded=pending, vault=dict(version=1, reporting_time_zone="America/Chicago",
                        reporting_date="2026-11-02", records=snapshot["records"] + workouts, revision=13),
                        **self("reopen_offline"))
        raise AssertionError("unexpected action")


class CrashSchedule(unittest.TestCase):
    def test_restart_at_every_page_boundary(self):
        for seed in (241, 242):
            with tempfile.TemporaryDirectory() as directory:
                probe = LocalProbe(Path(directory) / "replica.db")
                self.assertEqual(faults(probe, seed), 4)

    def test_replay_or_stale_generation_is_fatal(self):
        for key, value in [("requests", [None, None]), ("commits", 1), ("cursor", "advanced"),
                           ("published", {}), ("overlay", ["phantom"])]:
            with tempfile.TemporaryDirectory() as directory:
                probe = LocalProbe(Path(directory) / "replica.db")

                def broken(action, **kwargs):
                    state = probe(action, **kwargs)
                    if action == "reopen_offline":
                        state[key] = value
                    return state

                with self.subTest(key=key), self.assertRaises(GateError):
                    faults(broken)


if __name__ == "__main__":
    commit(sys.argv[1], load(sys.stdin.read()), sys.argv[2])
