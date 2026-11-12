"""Windows/x64: 4 pipelines x 2 rates x 2 instrumentation modes x 5 fresh JVMs."""
import argparse
import csv
import hashlib
import importlib.util
import itertools
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
from datetime import datetime, timezone


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--count", type=int, default=100_000)
    parser.add_argument("--forks", type=int, default=5)
    parser.add_argument("--warmups", type=int, default=2)
    args = parser.parse_args()
    if args.count <= 0 or args.count % 8 or args.forks < 5 or args.warmups < 2:
        parser.error("count must be a positive multiple of 8, forks>=5, warmups>=2")
    root = Path(__file__).resolve().parents[3]
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    spec = importlib.util.spec_from_file_location("topology", root / "docs/experiments/spsc-ring-buffer/validation/run_validation.py")
    sys.dont_write_bytecode = True
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    topology = module.topology()
    allowed = topology["process_mask"]
    eligible = [core for core in topology["cores"] if len(core["logical_cpus"]) == 2
                and core["mask"] & allowed == core["mask"]]
    selected = None
    for group in itertools.combinations(eligible, 3):
        combined_mask = group[0]["mask"] | group[1]["mask"] | group[2]["mask"]
        if len({core["efficiency_class"] for core in group}) == 1 and any(
                package["mask"] & combined_mask == combined_mask for package in topology["packages"]):
            selected = [core["logical_cpus"][0] for core in group]
            break
    if selected is None:
        raise RuntimeError("Need three allowed SMT-capable physical cores of one efficiency class/package")
    topology["benchmark_cpus"] = dict(zip(["sender", "receiver", "book"], selected))
    write_json(output / "topology.json", topology)
    java = (root / "trading-labs/build/book-pipeline-java.txt").read_text().strip()
    classpath = (root / "trading-labs/build/book-pipeline-classpath.txt").read_text().strip()
    java_base = [java, "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED", "-cp", classpath]
    version = subprocess.check_output([java, "--version"], text=True)
    (output / "java-version.txt").write_text(version, encoding="utf-8")
    (output / "git-head.txt").write_bytes(subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root))
    (output / "git-status.txt").write_bytes(subprocess.check_output(["git", "status", "--short"], cwd=root))
    (output / "working-tree.diff").write_bytes(subprocess.check_output(["git", "diff"], cwd=root))
    sources = list((root / "trading-labs/transport/book-pipeline").rglob("*.java"))
    sources += list((root / "trading-labs/transport/book-pipeline").rglob("*.xml"))
    sources += list((root / "trading-labs/src/main/java/org/hft/experiments/orderbook").rglob("*.java"))
    sources += [root / "trading-labs/src/main/java/org/hft/concurrent/SpscRingBuffer.java",
                root / "trading-labs/transport/aeron/src/lab/java/org/hft/experiments/aeron/WorkerAffinity.java",
                root / "trading-labs/gradle/sbe.gradle.kts", root / "trading-labs/build.gradle.kts",
                Path(__file__).resolve(), Path(__file__).with_name("summarize.py"),
                root / "docs/experiments/spsc-ring-buffer/validation/run_validation.py"]
    hashes = {}
    for source in sources:
        relative = source.relative_to(root)
        destination = output / "sources" / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, destination)
        hashes[str(relative)] = hashlib.sha256(source.read_bytes()).hexdigest()
    write_json(output / "source-sha256.json", hashes)
    runtime_hashes = {}
    for entry in classpath.split(os.pathsep):
        path = Path(entry)
        files = [path] if path.is_file() else path.rglob("*.class")
        for file in files:
            runtime_hashes[str(file)] = hashlib.sha256(file.read_bytes()).hexdigest()
    write_json(output / "runtime-sha256.json", runtime_hashes)
    verification = output / "verification"
    verification.mkdir()
    for folder in ["testBookPipeline", "testBookPipelineMetrics"]:
        shutil.copytree(root / "trading-labs/build/test-results" / folder, verification / folder)
    shutil.copy2(root / "trading-labs/build/reports/sbe/dependencies.txt", verification / "dependencies.txt")
    command = java_base + ["org.hft.experiments.pipeline.BookPipelineDemo"]
    write_json(verification / "demo.command.json", command)
    with (verification / "demo.stdout.txt").open("w", encoding="utf-8") as stdout, \
            (verification / "demo.stderr.txt").open("w", encoding="utf-8") as stderr:
        subprocess.run(command, cwd=root, stdout=stdout, stderr=stderr, timeout=45, check=True)
    write_json(output / "environment.json", {
        "date_utc": datetime.now(timezone.utc).isoformat(), "platform": platform.platform(),
        "processor": os.environ.get("PROCESSOR_IDENTIFIER"), "logical_processors": os.cpu_count(),
        "parameters": {key: str(value) if isinstance(value, Path) else value for key, value in vars(args).items()},
        "affinity": topology["benchmark_cpus"], "driver": "embedded default threading mode, unpinned",
        "warmup": "fresh driver/workers per warmup and measurement; warmups unpaced; no explicit GC",
        "jvm_flags": java_base[1:2], "workload": "DeterministicFeed, growing residual book, same 100K frames in every configuration",
        "clock": "System.nanoTime in one JVM; t0 sidecar published release/acquire before first offer",
        "statistics": "exact nearest-rank quantiles, arrays sorted after workers exit; five JVMs reported separately",
    })
    configurations = list(itertools.product(["IPC", "UDP"], ["SINGLE_THREAD", "SPSC"], [100_000, 0], ["E2E", "SEGMENTS"]))
    rows = []
    for fork in range(1, args.forks + 1):
        offset = ((fork - 1) * 3) % len(configurations)
        order = configurations[offset:] + configurations[:offset]
        if fork % 2 == 0:
            order.reverse()
        for transport, mode, rate, instrumentation in order:
            tag = f"{fork}-{transport}-{mode}-{rate}-{instrumentation}"
            command = java_base + ["org.hft.experiments.aeron.BookPipelineBenchmark", transport, mode, instrumentation,
                                   str(rate), str(args.count), *map(str, selected), str(args.warmups)]
            write_json(output / f"{tag}.command.json", command)
            with (output / f"{tag}.csv").open("w", encoding="utf-8", newline="") as stdout, \
                    (output / f"{tag}.stderr.txt").open("w", encoding="utf-8") as stderr:
                subprocess.run(command, cwd=root, stdout=stdout, stderr=stderr, timeout=45, check=True)
            selected_rows = list(csv.DictReader((output / f"{tag}.csv").read_text(encoding="utf-8").splitlines()))
            expected_segments = {"e2e", "scheduled_e2e"}
            if instrumentation == "SEGMENTS":
                expected_segments |= {"transport", "decode_adapter", "receiver_dispatch", "validation", "book"}
                if mode == "SPSC":
                    expected_segments |= {"handoff_wait", "queue_hop"}
            if {row["segment"] for row in selected_rows} != expected_segments or len(selected_rows) != len(expected_segments):
                raise RuntimeError(f"Incorrect segment set: {tag}")
            for row in selected_rows:
                if any(int(row[key]) != args.count for key in ["sent", "received", "applied", "samples", "count"]) \
                        or int(row["missing_frames"]) != 0 or int(row["unapplied"]) != 0:
                    raise RuntimeError(f"Incomplete or invalid replay: {tag}")
                row["fork"] = fork
                rows.append(row)
            print(f"Completed {tag}", flush=True)
    checksums = {row["checksum"] for row in rows}
    if len(checksums) != 1:
        raise RuntimeError("Different final states across measurements")
    with (output / "results.csv").open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    subprocess.run([sys.executable, str(Path(__file__).with_name("summarize.py")), str(output)], check=True)
    write_json(output / "completed.json", {"jvms": args.forks * len(configurations), "checksum": checksums.pop(),
                                           "measured_messages": args.count * args.forks * len(configurations)})


if __name__ == "__main__":
    main()
