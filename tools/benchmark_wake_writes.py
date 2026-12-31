#!/usr/bin/env python3
# Copyright 2026 Blocker
# SPDX-License-Identifier: Apache-2.0
"""Compare WAL growth for two attribution tables only, using synthetic data.

This models the DAO's old and new SQL operations. SQLite on the host is not
Android Room. WAL length does not measure storage traffic or NAND writes.
Run with Python 3 from any directory. No Android device is required.
"""

import json
import random
import sqlite3
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SCHEMA = ROOT / "core/database/schemas/com.merxury.blocker.core.database.wake.WakeHistoryDatabase/4.json"
TABLES = ("WakeRelation", "WakeContinuation")
ROWS = 20_000
CHUNK = 499


def fixture(percent):
    rng = random.Random(261231)
    ids = [f"{rng.getrandbits(256):064x}" for _ in range(ROWS * 3)]
    before = [(ids[i], ids[i + ROWS], "MATCHING_CALLER") for i in range(ROWS)]
    dirty = set(rng.sample(range(ROWS), ROWS * percent // 100))
    after = [(key, ids[i + 2 * ROWS] if i in dirty else pid, proof)
             for i, (key, pid, proof) in enumerate(before)]
    chains = [(ids[i], ids[i - 1]) for i in range(1, ROWS, 5)]
    updated = [(ids[i], ids[i - 1]) for i in range(1, ROWS, 5) if i not in dirty]
    return ids[:ROWS], (before, chains), (after, updated)


def put(db, table, rows):
    if rows:
        marks = ",".join("?" * len(rows[0]))
        db.executemany(f"INSERT OR REPLACE INTO {table} VALUES ({marks})", rows)


def rewrite(db, ids, after, delta):
    prior = [{}, {}]
    for offset in range(0, len(ids), CHUNK):
        batch = ids[offset:offset + CHUNK]
        slots = ",".join("?" * len(batch))
        for index, condition in enumerate([
            f"requestId IN ({slots})",
            f"incoming IN ({slots}) OR outgoing IN ({slots})",
        ]):
            operation = "SELECT *" if delta else "DELETE"
            result = db.execute(f"{operation} FROM {TABLES[index]} WHERE {condition}", batch * (index + 1))
            for row in result:
                prior[index][row[0]] = row

    for table, rows, old, key in zip(TABLES, after, prior, ("requestId", "outgoing")):
        if delta:
            if table == "WakeRelation":
                payloads = [(pid, proof, req) for req, pid, proof in rows
                            if req in old and old[req] != (req, pid, proof)]
                db.executemany("UPDATE WakeRelation SET processId=?, evidence=? WHERE requestId=?", payloads)
                rows = [row for row in rows if old.pop(row[0], None) is None]
            else:
                rows = [row for row in rows if old.pop(row[0], None) != row]
            db.executemany(f"DELETE FROM {table} WHERE {key} = ?", [(x,) for x in old])
        put(db, table, rows)


def measure(entities, data, delta):
    ids, before, after = data
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "fixture.db"
        db = sqlite3.connect(path)
        try:
            db.execute("PRAGMA page_size=4096")
            assert db.execute("PRAGMA journal_mode=WAL").fetchone()[0] == "wal"
            db.execute("PRAGMA wal_autocheckpoint=0")
            for entity in entities:
                name = entity["tableName"]
                if name in TABLES:
                    for part in [entity] + entity.get("indices", []):
                        db.execute(part["createSql"].replace("${TABLE_NAME}", name))
            for table, rows in zip(TABLES, before):
                put(db, table, rows)
            db.commit()
            assert db.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()[0] == 0
            initial = db.total_changes
            db.execute("BEGIN IMMEDIATE")
            rewrite(db, ids, after, delta)
            db.commit()
            for table, wanted in zip(TABLES, after):
                assert sorted(db.execute(f"SELECT * FROM {table}")) == sorted(wanted)
            return db.total_changes - initial, Path(str(path) + "-wal").stat().st_size
        finally:
            db.close()


if __name__ == "__main__":
    schema = json.loads(SCHEMA.read_text())["database"]
    assert schema["version"] == 4
    print("SQLite", sqlite3.sqlite_version, "with", ROWS, "links and", ROWS // 5, "continuations")
    print("changed_pct old_changes old_wal_bytes new_changes new_wal_bytes")
    for percentage in [0, 1, 10, 100]:
        sample = fixture(percentage)
        old = measure(schema["entities"], sample, False)
        new = measure(schema["entities"], sample, True)
        if percentage == 0:
            assert new == (0, 0)
        print(percentage, *old, *new)
