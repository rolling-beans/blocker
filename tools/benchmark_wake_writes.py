#!/usr/bin/env python3
# Copyright 2026 Blocker
# SPDX-License-Identifier: Apache-2.0
"""Compare attribution and eviction WAL growth with synthetic data.

This models the DAO's old and new SQL operations. SQLite on the host is not
Android Room. WAL length does not measure storage traffic or NAND writes.
Run with Python 3 from any directory. No Android device is required.
"""

import hashlib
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


def setup(db, entities, tables):
    db.execute("PRAGMA page_size=4096")
    assert db.execute("PRAGMA journal_mode=WAL").fetchone()[0] == "wal"
    db.execute("PRAGMA wal_autocheckpoint=0")
    for entity in entities:
        name = entity["tableName"]
        if name in tables:
            for part in [entity] + entity.get("indices", []):
                db.execute(part["createSql"].replace("${TABLE_NAME}", name))


def measure(entities, data, delta):
    ids, before, after = data
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "fixture.db"
        db = sqlite3.connect(path)
        try:
            setup(db, entities, TABLES)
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


def trim_queries():
    """Run the actual DAO statements on sqlite3, binding the list like Room."""
    old = """
        INSERT OR REPLACE INTO ImportedWakeId(id, observedAt)
        SELECT id, CASE WHEN wallMillis > :cutoff THEN wallMillis - 1 ELSE wallMillis END
        FROM WakeRecord
        ORDER BY wallMillis DESC, id DESC LIMIT -1 OFFSET :recordLimit
    """
    folder = ROOT / "core/database/src/main/kotlin/com/merxury/blocker/core/database/wake"
    blocks = (folder / "WakeHistoryDatabase.kt").read_text().split('"""')[1::2]
    update, insert = [q.strip() for q in blocks if q.strip().startswith(
        ("UPDATE ImportedWakeId", "INSERT OR IGNORE INTO ImportedWakeId"))]
    sources = "'SERVICES','PROVIDERS','PROCESSES','ALARMS','INTENTS'"
    return [(old,), (update, insert.replace(":snapshots", sources))]


def measure_markers(entities, snapshots, statements):
    """Measure only eviction bookkeeping, excluding insertion and deletion of raw records."""
    cutoff = 1_760_000_000_000
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory) / "markers.db"
        db = sqlite3.connect(path)
        try:
            setup(db, entities, ("WakeRecord", "ImportedWakeId"))
            events, ids = [], []
            for i in range(55_000):
                key = hashlib.sha256(str(i).encode()).hexdigest()
                stamp = cutoff + 1000 + i // 1000
                snapshot = i < snapshots
                events.append((key, "A", i, stamp, "INTENTS" if snapshot else "statsd", "event", "{}"))
                if not snapshot:
                    ids.append((key, stamp))
            ids.extend((hashlib.sha256(str(i).encode()).hexdigest(), cutoff + 2000)
                       for i in range(60_000, 160_000))
            db.executemany("INSERT INTO WakeRecord(id,boot,elapsedNanos,wallMillis,source,kind,attributes)"
                           " VALUES(?,?,?,?,?,?,?)", events)
            db.executemany("INSERT INTO ImportedWakeId VALUES(?,?)", ids)
            db.commit()
            assert db.execute("PRAGMA wal_checkpoint(TRUNCATE)").fetchone()[0] == 0
            initial = db.total_changes
            db.execute("BEGIN IMMEDIATE")
            for sql in statements:
                db.execute(sql, {"cutoff": cutoff, "recordLimit": 50_000})
            db.commit()
            # Verify every replayable event and each distinct expiry boundary.
            replay = dict(db.execute("SELECT i.id, i.observedAt FROM ImportedWakeId i "
                                     "JOIN WakeRecord r ON r.id=i.id WHERE r.source='statsd'"))
            assert replay == {key: stamp - int(i < 5000) for key, _, i, stamp, source, _, _ in events
                              if source == "statsd"}
            times = {row[0] for row in db.execute("SELECT DISTINCT observedAt FROM ImportedWakeId")}
            assert times == {cutoff + 2000} | {cutoff + i for i in range(999, 1004)} | {
                cutoff + i for i in range(1005, 1055)}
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
    print("Eviction markers for 5000 discarded rows, including replay checks")
    print("snapshot_count old_changes old_wal_bytes new_changes new_wal_bytes")
    for snapshots in (0, 2500, 5000):
        old, new = [measure_markers(schema["entities"], snapshots, sql) for sql in trim_queries()]
        print(snapshots, *old, *new)
