#!/usr/bin/env python3
"""Turns a JMH JSON result of DecompressBenchmark into a GB/s table (uncompressed output per second).
Usage: table.py results.json corpora-dir"""
import json, os, sys

ORDER = ["snappy-java", "snappy-java-gcc", "snappy-java-clang", "native-clang", "aircompressor", "java-plain",
         "java-vector", "java-vector-roomy"]
CORPORA = ["midjourney", "taxi", "urls", "html", "geo"]

def size(corpora, name):
    total = 0
    with open(os.path.join(corpora, name, "manifest.txt")) as f:
        for line in f:
            fields = line.split()
            if len(fields) >= 5:
                total += int(fields[4])
    return total

results, corpora = sys.argv[1], sys.argv[2]
cells, width = {}, None
for r in json.load(open(results)):
    p = r["params"]
    width = p.get("vectorWidth", width)
    bytes = size(corpora, p["corpus"])
    score, error = r["primaryMetric"]["score"], r["primaryMetric"]["scoreError"]
    error = error if isinstance(error, (int, float)) and error == error else None
    cells[(p["corpus"], p["decompressor"])] = (score * bytes / 1e9, None if error is None else error * bytes / 1e9)
decs = [d for d in ORDER if any(k[1] == d for k in cells)]
names = [c for c in CORPORA if any(k[0] == c for k in cells)] + sorted({k[0] for k in cells} - set(CORPORA))
print(f"GB/s of uncompressed output, single thread (vector width {width}):\n")
print("| corpus | " + " | ".join(decs) + " |")
print("|---" * (len(decs) + 1) + "|")
for c in names:
    row = []
    for d in decs:
        v = cells.get((c, d))
        base = cells.get((c, "snappy-java"))
        delta = "" if v is None or base is None or d == "snappy-java" else f" ({(v[0] / base[0] - 1) * 100:+.1f}%)"
        row.append("" if v is None else (f"{v[0]:.2f}" if v[1] is None else f"{v[0]:.2f} ± {v[1]:.2f}") + delta)
    print(f"| {c} | " + " | ".join(row) + " |")
