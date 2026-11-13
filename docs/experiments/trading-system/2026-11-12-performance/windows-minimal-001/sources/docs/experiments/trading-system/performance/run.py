"""Sequential fresh-JVM trials. Run tests/build beforehand, never during measurement."""
import argparse
import csv
import hashlib
import itertools
import json
import os
from pathlib import Path
import platform
import statistics
import subprocess
import time


def properties(path):
    return dict(line.strip().split("=", 1) for line in path.read_text().splitlines()
                if line.strip() and not line.startswith("#") and "=" in line)


def summarize(output):
    rows = []
    for path in sorted(output.glob("*/summary.properties")):
        row = properties(path)
        row["run"] = path.parent.name
        seconds = int(row["elapsedNanos"]) / 1e9
        for counter in ("consumed", "ordersSent", "ordersCompleted", "externalCommands"):
            row[counter + "PerSecond"] = int(row[counter]) / seconds
        row["matchingCommandsPerSecond"] = (int(row["ordersCompleted"]) + int(row["externalCommands"])) / seconds
        row["tradingOwnerBytesPerSourceEvent"] = int(row["tradingOwnerAllocatedBytes"]) / int(row["offered"])
        server = path.with_name("authority.bin.metrics") if row["mode"] == "AERON_IPC" else path.with_name("exchange.metrics")
        peer = properties(server) if server.exists() else {}
        row["matchingOwnerAllocatedBytes"] = peer.get("allocatedBytes", 0)
        row["businessOwnerBytesPerSourceEvent"] = (int(row["tradingOwnerAllocatedBytes"]) + int(row["matchingOwnerAllocatedBytes"])) / int(row["offered"])
        row["fullAttemptsBothDirections"] = int(row["fullAttempts"]) + (int(peer.get("responseFull", 0)) if row["mode"] == "AERON_IPC" else 0)
        row["exchangeGcCount"] = peer.get("gcCount", "same JVM" if row["mode"] != "AERON_IPC" else "unavailable")
        row["exchangeGcMillis"] = peer.get("gcMillis", "same JVM" if row["mode"] != "AERON_IPC" else "unavailable")
        with path.with_name("latencies.csv").open() as f:
            for latency in csv.DictReader(f):
                for field in ("count", "p50_us", "p99_us", "p999_us", "max_us"):
                    row[latency["metric"] + "_" + field] = latency[field]
        rows.append(row)
    if not rows:
        return
    keys = list(dict.fromkeys(k for row in rows for k in row))
    with (output / "summary.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, keys)
        writer.writeheader()
        writer.writerows(rows)
    report = ["# LLT-024.2: measured finite traces", "",
              "Median [min..max] across fresh JVMs; rates include drain. Latency units: microseconds.",
              "p99.9 has only N/1000 tail observations. Short traces do not establish steady state.", "",
              "| Workload/profile/rate/probes | Mode | Trials | Consumed/s | Orders sent/s | Decision p99 | RTT p99 | Full p99.9 | Business owners B/source event | Rejected/not-sent/dropped |",
              "|---|---|---:|---:|---:|---:|---:|---:|---:|---:|"]
    groups = {}
    for row in rows:
        groups.setdefault(tuple(row[k] for k in ("workload", "profile", "rate", "probes", "mode")), []).append(row)
    def cell(values, key):
        nums = [float(v[key]) for v in values]
        if key.endswith("_us") and all(float(v[key.rsplit("_", 2)[0] + "_count"]) == 0 for v in values):
            return "n/a"
        return f"{statistics.median(nums):.2f} [{min(nums):.2f}..{max(nums):.2f}]"
    for key, values in sorted(groups.items()):
        report.append("| " + "/".join(key[:4]) + " | " + key[4] + f" | {len(values)} | " + " | ".join(
            cell(values, k) for k in ("consumedPerSecond", "ordersSentPerSecond", "decision_p99_us", "tradeRoundTrip_p99_us",
                                      "fullCycle_p999_us", "businessOwnerBytesPerSourceEvent"))
                      + " | " + str(sum(int(v["rejected"]) + int(v["notSent"]) + int(v["droppedExternal"]) for v in values)) + " |")
    (output / "tables.md").write_text("\n".join(report) + "\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--count", type=int, default=2048)
    parser.add_argument("--warmup", type=int, default=256)
    parser.add_argument("--trials", type=int, default=5)
    parser.add_argument("--modes", default="DIRECT,SPSC,AERON_IPC")
    parser.add_argument("--workloads", default="W1,W2,W3")
    parser.add_argument("--rates", default="10000,50000,100000,0")
    parser.add_argument("--profiles", default="CAPACITY,OPERATIONAL")
    parser.add_argument("--probes", default="true,false")
    parser.add_argument("--capacity", type=int, default=1024)
    parser.add_argument("--policy", choices=["FIFO", "PRO_RATA"], default="FIFO")
    parser.add_argument("--diagnostic", action="store_true")
    parser.add_argument("--exchange-delay-nanos", type=int, default=0)
    parser.add_argument("--summarize", action="store_true")
    args = parser.parse_args()
    if args.summarize:
        summarize(args.output)
        return
    if args.count < 1 or args.trials < 1:
        parser.error("positive count and trials required")
    root = Path(__file__).resolve().parents[4]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    java = (root / "trading-system/build/performance-java.txt").read_text().strip()
    classpath = (root / "trading-system/build/performance-classpath.txt").read_text().strip()
    environment = {"platform": platform.platform(), "cpu": platform.processor(), "logical_cpus": os.cpu_count(),
                   "args": vars(args) | {"output": str(output)}, "affinity": "unbound; no affinity changes",
                   "warmup": "same JVMs and growing state; unpaced warmup prefix then full drain", "gc": "default G1; 256m initial/768m maximum heap"}
    if hasattr(os, "sched_getaffinity"):
        environment["allowed_cpus"] = sorted(os.sched_getaffinity(0))
    for command, name in (([java, "-version"], "java-version.txt"), (["lscpu"], "lscpu.txt"),
                          (["git", "rev-parse", "HEAD"], "git-head.txt"), (["git", "status", "--short"], "git-status.txt")):
        try:
            result = subprocess.run(command, cwd=root, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=10)
            (output / name).write_text(result.stdout)
        except (OSError, subprocess.TimeoutExpired) as e:
            environment[name] = str(e)
    sources = [p for p in (root / "trading-system").rglob("*") if p.is_file() and "build" not in p.relative_to(root / "trading-system").parts]
    sources += [Path(__file__), root / "build.gradle.kts", root / "settings.gradle.kts"]
    hashes = {}
    for source in sources:
        relative = source.relative_to(root)
        hashes[str(relative)] = hashlib.sha256(source.read_bytes()).hexdigest()
        target = output / "sources" / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(source.read_bytes())
    (output / "source-sha256.json").write_text(json.dumps(hashes, indent=2))
    (output / "environment.json").write_text(json.dumps(environment, indent=2, default=str))
    combinations = list(itertools.product(args.workloads.split(","), args.rates.split(","), args.profiles.split(","), args.probes.split(",")))
    for trial in range(args.trials):
        modes = args.modes.split(",")
        if trial % 2:
            modes.reverse()
        for workload, rate, profile, probes in combinations:
            for mode in modes:
                name = f"{workload}-{rate}-{profile}-{probes}-{mode}-{trial}"
                run = output / name
                run.mkdir()
                command = [java, "-Xms256m", "-Xmx768m", "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                           f"-Dllt.exchangeDelayNanos={args.exchange_delay_nanos}"]
                if args.diagnostic:
                    command += ["-Dllt.diagnostic=true", f"-XX:StartFlightRecording=filename={run / 'profile.jfr'},settings=profile,dumponexit=true",
                                f"-Xlog:gc*:file={run / 'gc.log'}:time,uptime,level,tags"]
                command += ["-cp", classpath, "org.hft.simulation.TradingBenchmarkMain", mode, workload, profile, rate,
                            str(args.count), str(args.warmup), str(args.capacity), "2402", probes, str(run), args.policy]
                (run / "command.json").write_text(json.dumps(command, indent=2))
                print(name, flush=True)
                begin = time.monotonic()
                with (run / "stdout.log").open("w") as log:
                    result = subprocess.run(command, cwd=root, stdout=log, stderr=subprocess.STDOUT, timeout=240)
                (run / "exit.json").write_text(json.dumps({"exit_code": result.returncode, "wall_seconds": time.monotonic() - begin}))
                if result.returncode:
                    raise RuntimeError(f"Failed {name}: {run / 'stdout.log'}")
                summarize(output)
    summarize(output)


if __name__ == "__main__":
    main()
