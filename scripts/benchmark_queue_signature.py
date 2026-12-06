#!/usr/bin/env python3
"""Manual synthetic benchmark; measures lookup cost, not transfer speed."""
import hashlib
import json
import sqlite3
import statistics
import time

rows = 10_000
queries = 50
with sqlite3.connect(":memory:") as db:
    db.execute("CREATE TABLE native_downloads(id TEXT PRIMARY KEY, data TEXT NOT NULL, signature TEXT)")
    db.executemany("INSERT INTO native_downloads VALUES (?, ?, ?)", (
        (str(i), json.dumps({"id":str(i), "state":"COMPLETE", "signature":(key := hashlib.sha256(str(i).encode()).hexdigest())}), key)
        for i in range(rows)))
    db.execute("CREATE INDEX native_download_signature ON native_downloads(signature)")
    search_keys = [hashlib.sha256(str(i).encode()).hexdigest() for i in range(rows-queries//2, rows+queries//2)]
    def old(key):
        for (raw,) in db.execute("SELECT data FROM native_downloads"):
            item = json.loads(raw)
            if item["signature"] == key:
                return item["id"]
        return None
    def new(key):
        found = db.execute("SELECT id, data FROM native_downloads WHERE signature=? ORDER BY rowid", (key,)).fetchone()
        return found[0] if found else None
    expected = [old(key) for key in search_keys]
    assert expected == [new(key) for key in search_keys]
    for name, method in (("scan",old),("index",new)):
        measures=[]
        for _ in range(3):
            start=time.perf_counter()
            assert expected == [method(key) for key in search_keys]
            measures.append((time.perf_counter()-start)*1000)
        print(f"{name}: {rows} rows, {queries} lookups, median {statistics.median(measures):.2f} ms")
    print(db.execute("EXPLAIN QUERY PLAN SELECT data FROM native_downloads WHERE signature=?", (search_keys[0],)).fetchall())
