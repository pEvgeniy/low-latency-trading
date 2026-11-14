"""Small paired experiment: W2/DIRECT, 512 measured + 64 warmup events, three pairs.
Run :trading-system:build :trading-system:preparePerformance first; no concurrent loads.
"""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import shutil
import statistics
import subprocess


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text().splitlines()
                if line and not line.startswith("#") and "=" in line)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[4]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    java = (root / "trading-system/build/performance-java.txt").read_text().strip()
    cp = (root / "trading-system/build/performance-classpath.txt").read_text().strip()
    sources = [p for p in (root / "trading-system/src").rglob("*.java")]
    sources += [root / "trading-system/build.gradle.kts", Path(__file__)]
    hashes = {}
    for source in sources:
        relative = source.relative_to(root)
        destination = output / "sources" / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, destination)
        hashes[relative.as_posix()] = hashlib.sha256(source.read_bytes()).hexdigest()
    (output / "source-sha256.json").write_text(json.dumps(hashes, indent=2))
    rows = []
    for pair in range(3):
        variants = ["full-status", "scalar"] if pair % 2 == 0 else ["scalar", "full-status"]
        for variant in variants:
            run = output / "raw" / f"pair-{pair}-{variant}"
            run.mkdir(parents=True)
            command = [java, "-Xms256m", "-Xmx768m", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                       "-Dllt.snapshotTelemetry=" + str(variant == "full-status").lower(),
                       "-cp", cp, "org.hft.simulation.TradingBenchmarkMain", "DIRECT", "W2", "CAPACITY",
                       "0", "512", "64", "1024", "2402", "true", str(run), "FIFO"]
            (run / "command.json").write_text(json.dumps(command, indent=2))
            with (run / "stdout.log").open("w") as log:
                result = subprocess.run(command, cwd=root, stdout=log, stderr=subprocess.STDOUT, timeout=60)
            (run / "exit.json").write_text(json.dumps({"exit_code": result.returncode}))
            if result.returncode:
                raise RuntimeError(f"Invalid trial: {run}")
            p = properties(run / "summary.properties")
            assert p["telemetry"] == variant
            assert p["correctness"] == "PASS" and p["outstanding"] == "0" and p["gatewayQueuedAtEnd"] == "0"
            assert p["ordersSent"] == p["ordersCompleted"] == p["fills"] == "512"
            assert p["rejected"] == p["notSent"] == p["droppedExternal"] == "0"
            row = dict(pair=pair, variant=variant, checksum=p["checksum"],
                       bytes_per_event=int(p["tradingOwnerAllocatedBytes"]) / 512,
                       events_per_second=512e9 / int(p["elapsedNanos"]),
                       elapsed_nanos=int(p["elapsedNanos"]), gc_count=int(p["gcCount"]))
            rows.append(row)
            print(json.dumps(row), flush=True)
    assert len({r["checksum"] for r in rows}) == 1, "Accepted state differs"
    with (output / "summary.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0])); writer.writeheader(); writer.writerows(rows)
    comparison = []
    for pair in range(3):
        by_variant = {r["variant"]: r for r in rows if r["pair"] == pair}
        a, b = by_variant["full-status"], by_variant["scalar"]
        comparison.append(dict(pair=pair, bytes_saved_per_event=a["bytes_per_event"] - b["bytes_per_event"],
                               percent_bytes_saved=100 * (a["bytes_per_event"] - b["bytes_per_event"]) / a["bytes_per_event"]))
    (output / "pairs.json").write_text(json.dumps(comparison, indent=2))
    print("paired allocation results:", json.dumps(comparison))
    for variant in ("full-status", "scalar"):
        group = [r for r in rows if r["variant"] == variant]
        print(variant, "median B/event", statistics.median(r["bytes_per_event"] for r in group),
              "median events/s", statistics.median(r["events_per_second"] for r in group))


if __name__ == "__main__":
    main()
