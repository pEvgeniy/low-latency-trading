"""Summarize independent JVM runs, without pooling percentiles from different runs."""
import csv
import json
import statistics
import sys
from pathlib import Path

root = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).parent / "run-001")
with (root / "results.csv").open(encoding="utf-8-sig", newline="") as stream:
    rows = list(csv.DictReader(stream))
summary = []
for rate in (10000, 100000):
    for mode in ("NIO", "NETTY"):
        group = [r for r in rows if int(r["rate"]) == rate and r["mode"] == mode]
        if not group:
            raise ValueError(f"Missing group {rate}/{mode}")
        item = {"rate": rate, "mode": mode, "forks": len(group)}
        for key in group[0]:
            if key in ("rate", "mode", "fork"):
                continue
            values = [float(r[key]) for r in group]
            item[key] = {"median": statistics.median(values), "min": min(values), "max": max(values)}
        summary.append(item)
(root / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
print("rate mode p50_us p99_us p999_us max_us receiver_cpu_ms process_cpu_pct alloc_B_per_rx missing")
for r in summary:
    med = lambda key: r[key]["median"]
    print(r["rate"], r["mode"], *(round(med(k) / 1000, 3) for k in
          ("p50_ns", "p99_ns", "p999_ns", "max_ns")),
          round(med("receiver_cpu_ns") / 1e6, 3), round(med("process_cpu_percent"), 3),
          round(med("alloc_bytes_per_received"), 3), r["missing"]["max"])
