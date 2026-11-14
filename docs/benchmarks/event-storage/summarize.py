"""Normalize JMH full-pass scores without hiding raw B/op or uncertainty."""
import csv
import io
import json
import sys
from pathlib import Path

run = Path(sys.argv[1])
results = json.loads((run / "results.json").read_text(encoding="utf-8"))
assert len(results) == 48, f"expected 48 configurations, got {len(results)}"
variants = ["object", "primitive", "heapPacked", "direct"]
workloads = ["sequentialScan", "randomAccess", "updateWorkload", "fullEventScan"]
sizes = [1024, 65536, 1048576]
by_key = {(r["benchmark"].rsplit(".", 1)[1], int(r["params"]["size"]), r["params"]["variant"]): r for r in results}
assert len(by_key) == 48
lines = [f"# Results — {run.name}", "", "Throughput: **million events/s**, mean ± JMH 99.9% error. One event is one step of a full traversal.", "", "| N | Store | Sequential | Random | Update | Full event |", "|---:|---|---:|---:|---:|---:|"]
normalized = []
for n in sizes:
    for v in variants:
        cells = []
        for w in workloads:
            r = by_key[w, n, v]
            metric = r["primaryMetric"]
            assert metric["scoreUnit"] == "ops/s"
            assert len(metric["rawData"]) == 2 and all(len(f) == 5 for f in metric["rawData"])
            score = metric["score"] * n / 1e6
            error = metric["scoreError"] * n / 1e6
            cells.append(f"{score:.2f} ± {error:.2f}")
            alloc = r["secondaryMetrics"]["gc.alloc.rate.norm"]["score"]
            normalized.append({"workload": w, "size": n, "variant": v,
                "scans_per_s": metric["score"], "events_per_s": metric["score"] * n,
                "events_per_s_error": metric["scoreError"] * n,
                "bytes_per_scan": alloc, "bytes_per_event": alloc / n})
        lines.append(f"| {n:,} | {v} | " + " | ".join(cells) + " |")
lines += ["", "## Allocations", "", "Raw GC-profiler B/op means bytes per **full scan**; B/event divides this by N. Residual harness/JVM allocations are retained.", "", "| Workload | N | Store | B/scan | B/event |", "|---|---:|---|---:|---:|"]
for row in normalized:
    lines.append(f"| {row['workload']} | {row['size']:,} | {row['variant']} | {row['bytes_per_scan']:.6g} | {row['bytes_per_event']:.6g} |")
with (run / "normalized.csv").open("w", newline="", encoding="utf-8") as f:
    writer = csv.DictWriter(f, fieldnames=list(normalized[0]))
    writer.writeheader()
    writer.writerows(normalized)
if (run / "diagnostics.txt").exists():
    records = [line for line in (run / "diagnostics.txt").read_text(encoding="utf-8").splitlines()
        if line.startswith(tuple(v + "," for v in variants))]
    rows = list(csv.reader(io.StringIO("\n".join(records))))
    assert len(rows) == 60
    assert all(int(r[4]) == 0 for r in rows), "nonzero allocation delta: inspect diagnostics"
    lines += ["", "## Estimated storage memory", "", "Heap sizes exclude shared JVM state; direct excludes cleaner/deallocator metadata and allocator/page overhead. See methodology in parent README. Random indices add 4N+16 heap bytes.", "", "| N | Store | Heap bytes (estimate) | Native payload bytes | Total MiB (estimate) |", "|---:|---|---:|---:|---:|"]
    for n in sizes:
        for v in variants:
            r = next(r for r in rows if r[0] == v and int(r[1]) == n)
            heap, native = int(r[2]), int(r[3])
            lines.append(f"| {n:,} | {v} | {heap:,} | {native:,} | {(heap + native) / 2**20:.4f} |")
    lines += ["", "ThreadMXBean: all 60 trials (5 × 4 stores × 3 sizes) allocated 0 bytes for 1M put+all-field-read operations after warmup."]
(run / "tables.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
print(f"Validated {len(results)} configurations, wrote {run / 'tables.md'} and normalized.csv")
