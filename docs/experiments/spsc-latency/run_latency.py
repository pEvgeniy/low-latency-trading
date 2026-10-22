"""LLT-005.3: identical sampled-latency workload for 3 placements x 2 loads."""
import argparse
import csv
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys


def write_csv(path, rows):
    with path.open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jdk", type=Path, default=Path(os.environ.get("JAVA_HOME", "")))
    parser.add_argument("--messages", type=int, default=10_000_000)
    parser.add_argument("--warmups", type=int, default=5)
    parser.add_argument("--measurements", type=int, default=10)
    parser.add_argument("--batch-gap-nanos", type=int, default=800)
    parser.add_argument("--timeout", type=int, default=180)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.messages <= 0 or args.messages % 8 or args.warmups < 5 or args.measurements < 10:
        parser.error("messages must be a positive multiple of 8, warmups>=5 and measurements>=10")
    if not 0 < args.batch_gap_nanos <= 1_000_000_000 or args.timeout <= 0:
        parser.error("Invalid gap or timeout")
    root = Path(__file__).resolve().parents[3]
    output = (args.output or root / "trading-orderbook/build/reports/spsc-latency").resolve()
    if output.exists() and any(output.iterdir()):
        raise RuntimeError("Choose a new, empty output directory")
    output.mkdir(parents=True, exist_ok=True)
    spec = importlib.util.spec_from_file_location("spsc_topology", root / "docs/experiments/spsc-ring-buffer/validation/run_validation.py")
    sys.dont_write_bytecode = True
    topo_module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(topo_module)
    topology = topo_module.topology()
    (output / "topology.json").write_text(json.dumps(topology, indent=2), encoding="utf-8")
    classes = root / "trading-orderbook/build/classes/java"
    classpath = os.pathsep.join(str(classes / name) for name in ["latencySpsc", "spscLatency", "spscAffinity"])
    manifest = {"parameters": {k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                "queue_sha256": hashlib.sha256((classes / "latencySpsc/org/hft/concurrent/SpscRingBuffer.class").read_bytes()).hexdigest(),
                "benchmark_sha256": hashlib.sha256((classes / "spscLatency/org/hft/experiments/spsc/SpscLatencyBenchmark.class").read_bytes()).hexdigest(),
                "git_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip(),
                "sampling": "every eighth message, 8/16/...; timestamp before first offer, receive clock after poll",
                "padding": "@Contended enabled in every configuration"}
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    measurements, all_phases, summaries = [], [], []
    for index, placement in enumerate(["different_cores", "smt_siblings", "unpinned"]):
        cpus = topology["placements"][placement]
        for load in (["high", "low"] if index % 2 == 0 else ["low", "high"]):
            folder = output / f"{placement}-{load}"
            folder.mkdir()
            command = [str(args.jdk / "bin/java.exe"), "--enable-preview", "--enable-native-access=ALL-UNNAMED",
                       "--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED", "-XX:-RestrictContended",
                       "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"]
            if cpus:
                command += [f"-Dspsc.producerCpu={cpus[0]}", f"-Dspsc.consumerCpu={cpus[1]}"]
            command += ["-cp", classpath, "org.hft.experiments.spsc.SpscLatencyBenchmark", str(args.messages),
                        str(args.warmups), str(args.measurements), load, str(args.batch_gap_nanos), str(folder)]
            print(f"Starting {placement}/{load}: {args.warmups} warmups + {args.measurements} measurements", flush=True)
            with (folder / "worker.log").open("w", encoding="utf-8") as log:
                completed = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, timeout=args.timeout, cwd=root)
            if completed.returncode or not (folder / "completed.txt").exists():
                raise RuntimeError(f"Worker failed or incomplete: {folder / 'worker.log'}")
            with (folder / "trials.csv").open(newline="", encoding="utf-8") as f:
                rows = list(csv.DictReader(f))
            expected = {"correctness": 1, "warmup": args.warmups, "measurement": args.measurements}
            if {phase: sum(row["phase"] == phase for row in rows) for phase in expected} != expected:
                raise RuntimeError("Wrong number of phases")
            selected = []
            for row in rows:
                if int(row["messages"]) != args.messages or int(row["samples"]) != args.messages // 8 or int(row["invalid"]) != 0:
                    raise RuntimeError("Count/payload/sample invariant failed")
                values = [int(row[name]) for name in ["p50", "p90", "p99", "p999", "p9999", "max"]]
                if values != sorted(values) or values[0] < 0:
                    raise RuntimeError("Invalid quantiles")
                enriched = {"placement": placement, "load": load, **row}
                all_phases.append(enriched)
                if row["phase"] == "measurement":
                    if int(row["producerBytes"]) != 0 or int(row["consumerBytes"]) != 0:
                        raise RuntimeError("Transfer allocated")
                    measurements.append(enriched)
                    selected.append(enriched)
            if cpus:
                logs = (folder / "worker.log").read_text(encoding="utf-8")
                for role, cpu in zip(["producer", "consumer"], cpus):
                    if logs.count(f"Affinity {role}: requested={cpu}, observed={cpu}") != sum(expected.values()):
                        raise RuntimeError("Missing verified affinity for a trial")
            summary = {"placement": placement, "load": load, "runs": len(selected),
                       "messagesPerRun": args.messages, "samplesPerRun": args.messages // 8}
            for name in ["p50", "p90", "p99", "p999", "p9999", "max", "durationNanos", "fullRetries", "emptyPolls"]:
                values = [int(row[name]) for row in selected]
                summary[name + "Median"] = statistics.median(values)
                summary[name + "Min"] = min(values)
                summary[name + "Max"] = max(values)
            summary["gcCollectionsTotal"] = sum(int(row["gcCollections"]) for row in selected)
            summaries.append(summary)
            write_csv(output / "measurements.csv", measurements)
            write_csv(output / "all_phases.csv", all_phases)
            print(f"Completed {placement}/{load}: p50={summary['p50Median']:.0f}, p99={summary['p99Median']:.0f}, "
                  f"p99.9={summary['p999Median']:.0f}, worst max={summary['maxMax']:.0f} ns", flush=True)
    write_csv(output / "summary.csv", summaries)
    print(json.dumps(summaries, indent=2), flush=True)


if __name__ == "__main__":
    main()
