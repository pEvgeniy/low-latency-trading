"""Windows/x64: topology-aware alternating JVM runs; does not change the queue algorithm."""
import argparse
import csv
import ctypes as C
import hashlib
import json
import os
from pathlib import Path
import statistics as stats
import struct
import subprocess
import time


def topology():
    if os.name != "nt" or C.sizeof(C.c_void_p) != 8:
        raise RuntimeError("This affinity experiment requires Windows/x64")
    k = C.WinDLL("kernel32", use_last_error=True)
    query = k.GetLogicalProcessorInformationEx
    query.argtypes = [C.c_int, C.c_void_p, C.POINTER(C.c_uint32)]
    query.restype = C.c_int
    records = {}
    for relation, label in [(0, "cores"), (3, "packages")]:
        length = C.c_uint32()
        if query(relation, None, C.byref(length)) or C.get_last_error() != 122:
            raise C.WinError(C.get_last_error())
        buf = C.create_string_buffer(length.value)
        if not query(relation, buf, C.byref(length)):
            raise C.WinError(C.get_last_error())
        raw, offset, result = buf.raw[:length.value], 0, []
        while offset < len(raw):
            kind, size = struct.unpack_from("<II", raw, offset)
            if kind != relation or size < 48 or offset + size > len(raw):
                raise RuntimeError("Unexpected processor topology record")
            group_count = struct.unpack_from("<H", raw, offset + 30)[0]
            if group_count != 1:
                raise RuntimeError("Multiple processor groups are outside this experiment")
            mask, group = struct.unpack_from("<QH", raw, offset + 32)
            if group != 0:
                raise RuntimeError("Only processor group 0 is supported")
            result.append({"id": len(result), "flags": raw[offset + 8],
                           "efficiency_class": raw[offset + 9], "mask": mask,
                           "logical_cpus": [i for i in range(64) if mask & (1 << i)]})
            offset += size
        records[label] = result
    k.GetCurrentProcess.restype = C.c_void_p
    k.GetProcessAffinityMask.argtypes = [C.c_void_p, C.POINTER(C.c_size_t), C.POINTER(C.c_size_t)]
    allowed, system = C.c_size_t(), C.c_size_t()
    if not k.GetProcessAffinityMask(k.GetCurrentProcess(), C.byref(allowed), C.byref(system)):
        raise C.WinError(C.get_last_error())
    records["process_mask"] = allowed.value
    # CACHE_RELATIONSHIP starts at byte 8; Level/Associativity/LineSize are its first four bytes.
    length = C.c_uint32()
    if query(2, None, C.byref(length)) or C.get_last_error() != 122:
        raise C.WinError(C.get_last_error())
    buf = C.create_string_buffer(length.value)
    if not query(2, buf, C.byref(length)):
        raise C.WinError(C.get_last_error())
    raw, offset, cache_lines = buf.raw[:length.value], 0, set()
    while offset < len(raw):
        kind, size = struct.unpack_from("<II", raw, offset)
        if kind != 2 or size < 12 or offset + size > len(raw):
            raise RuntimeError("Unexpected cache topology record")
        cache_lines.add(struct.unpack_from("<H", raw, offset + 10)[0])
        offset += size
    records["reported_cache_line_sizes_bytes"] = sorted(cache_lines)
    # Select two SMT-capable cores from the same package and efficiency class.
    cores = [core for core in records["cores"] if len(core["logical_cpus"]) == 2
             and core["mask"] & allowed.value == core["mask"]]
    for first in cores:
        for second in cores:
            if first["id"] == second["id"] or first["efficiency_class"] != second["efficiency_class"]:
                continue
            if any((p["mask"] & (first["mask"] | second["mask"])) == (first["mask"] | second["mask"])
                   for p in records["packages"]):
                a, sibling = first["logical_cpus"]
                b = second["logical_cpus"][0]
                records["placements"] = {"unpinned": None, "different_cores": [a, b],
                                          "smt_siblings": [a, sibling], "same_logical_cpu": [a, a]}
                return records
    raise RuntimeError("Could not identify allowed SMT siblings and distinct cores in one package")


def write_csv(path, rows):
    with path.open("w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jdk", type=Path, default=Path(os.environ.get("JAVA_HOME", "")))
    parser.add_argument("--forks", type=int, default=6)
    parser.add_argument("--warmups", type=int, default=3)
    parser.add_argument("--measurements", type=int, default=5)
    parser.add_argument("--messages", type=int, default=10_000_000)
    parser.add_argument("--same-cpu-messages", type=int, default=10_000)
    parser.add_argument("--timeout", type=int, default=180)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--topology-only", action="store_true")
    args = parser.parse_args()
    if min(args.forks, args.warmups, args.measurements, args.messages, args.same_cpu_messages, args.timeout) <= 0:
        parser.error("All counts and timeout must be positive")
    root = Path(__file__).resolve().parents[4]
    output = (args.output or root / "trading-labs/build/reports/spsc-validation").resolve()
    output.mkdir(parents=True, exist_ok=True)
    if not args.topology_only and (output / "summary.csv").exists():
        raise RuntimeError("Completed output already exists; choose a new --output directory")
    topo = topology()
    (output / "topology.json").write_text(json.dumps(topo, indent=2), encoding="utf-8")
    print(json.dumps(topo["placements"]), flush=True)
    if args.topology_only:
        return
    java = args.jdk / "bin/java.exe"
    if not java.is_file():
        raise RuntimeError("Provide a JDK 21 path with --jdk")
    baseline = root / "trading-market-data/src/main/java/org/hft/concurrent/SpscRingBuffer.java"
    generated = root / "trading-labs/build/generated/sources/contendedSpsc/org/hft/concurrent/SpscRingBuffer.java"
    original, annotated = baseline.read_text(encoding="utf-8"), generated.read_text(encoding="utf-8")
    normalized = annotated.replace("import jdk.internal.vm.annotation.Contended;\n", "")
    for owner in ["producer", "consumer"]:
        if normalized.count(f'    @Contended("{owner}")\n') != 2:
            raise RuntimeError("Unexpected annotation groups")
        normalized = normalized.replace(f'    @Contended("{owner}")\n', "")
    if normalized != original:
        raise RuntimeError("Variants differ beyond @Contended import/annotations")
    classes = root / "trading-labs/build/classes/java"
    classpath = os.pathsep.join([*(str(classes / part) for part in ["contendedSpsc", "experiments", "spscAffinity"]), str(root / "trading-market-data/build/classes/java/main")])
    bytecode = classes / "contendedSpsc/org/hft/concurrent/SpscRingBuffer.class"
    manifest = {"same_annotated_bytecode_both_variants": True,
                "class_sha256": hashlib.sha256(bytecode.read_bytes()).hexdigest(),
                "source_difference": "Only annotations/import; runtime RestrictContended +/-",
                "parameters": {k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                "git_head": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=root, text=True).strip()}
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    all_trials, all_forks, all_rows = [], [], []
    for placement_index, (placement, cpus) in enumerate(topo["placements"].items()):
        n = args.same_cpu_messages if placement == "same_logical_cpu" else args.messages
        folder = output / placement
        folder.mkdir(exist_ok=True)
        for fork in range(1, args.forks + 1):
            order = ["restricted", "enabled"] if (fork + placement_index) % 2 else ["enabled", "restricted"]
            for order_index, variant in enumerate(order, start=1):
                csv_path = folder / f"pair-{fork:02d}-{variant}.csv"
                log_path = csv_path.with_suffix(".log")
                # Same bytecode/classpath/flags, except the padding switch.
                command = [str(java), "--enable-preview", "--enable-native-access=ALL-UNNAMED",
                           "--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED",
                           "-XX:" + ("+" if variant == "restricted" else "-") + "RestrictContended"]
                if cpus:
                    command += [f"-Dspsc.producerCpu={cpus[0]}", f"-Dspsc.consumerCpu={cpus[1]}"]
                command += ["-cp", classpath, "org.hft.experiments.spsc.SpscRingBufferExperiment",
                            "--worker", "throughput", str(n), str(args.warmups), str(args.measurements), str(csv_path)]
                started = time.time()
                with log_path.open("w", encoding="utf-8") as log:
                    completed = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT,
                                               timeout=args.timeout, cwd=root)
                if completed.returncode:
                    raise RuntimeError(f"Worker failed: {log_path}")
                with csv_path.open(newline="", encoding="utf-8") as f:
                    rows = list(csv.DictReader(f))
                counts = {phase: sum(row["phase"] == phase for row in rows)
                          for phase in ["warmup", "allocation", "measurement"]}
                if counts != {"warmup": args.warmups, "allocation": 1, "measurement": args.measurements}:
                    raise RuntimeError(f"Incomplete worker: {csv_path}")
                rates = []
                for row in rows:
                    if int(row["processed"]) != n or int(row["invalid"]) != 0:
                        raise RuntimeError(f"Correctness failed: {csv_path}")
                    if row["phase"] == "allocation" and (row["producerAllocatedBytes"] != "0" or row["consumerAllocatedBytes"] != "0"):
                        raise RuntimeError(f"Allocation check unavailable/nonzero: {csv_path}")
                    enriched = {"placement": placement, "variant": variant, "fork": fork,
                                "order": order_index, "messages": n, **row}
                    all_rows.append(enriched)
                    if row["phase"] == "measurement":
                        nanos = int(row["nanos"])
                        if nanos <= 0:
                            raise RuntimeError("Non-positive measured duration")
                        rate = n * 1000 / nanos  # Million messages/s.
                        rates.append(rate)
                        all_trials.append({**enriched, "million_messages_per_second": rate})
                if cpus:
                    log_text = log_path.read_text(encoding="utf-8")
                    for role, cpu in zip(["producer", "consumer"], cpus):
                        if log_text.count(f"Affinity {role}: requested={cpu}, observed={cpu}") != sum(counts.values()):
                            raise RuntimeError(f"Missing per-trial affinity confirmation: {log_path}")
                all_forks.append({"placement": placement, "variant": variant, "fork": fork,
                                  "order": order_index, "messages_per_trial": n,
                                  "median_million_per_second": stats.median(rates),
                                  "min_million_per_second": min(rates), "max_million_per_second": max(rates),
                                  "elapsed_seconds": time.time() - started})
                write_csv(output / "trial_results.csv", all_trials)
                write_csv(output / "fork_results.csv", all_forks)
                write_csv(output / "all_phases.csv", all_rows)
                print(f"{placement} pair {fork}/{args.forks} {variant}: median {stats.median(rates):.3f} M/s", flush=True)
    summary = []
    for placement in topo["placements"]:
        for variant in ["restricted", "enabled"]:
            values = [row["median_million_per_second"] for row in all_forks
                      if row["placement"] == placement and row["variant"] == variant]
            quartiles = stats.quantiles(values, n=4, method="inclusive") if len(values) > 1 else [values[0]] * 3
            summary.append({"placement": placement, "variant": variant, "forks": len(values),
                            "min": min(values), "median": stats.median(values), "max": max(values),
                            "sample_sd": stats.stdev(values) if len(values) > 1 else 0,
                            "iqr": quartiles[2] - quartiles[0], "range": max(values) - min(values),
                            "fork_medians": ";".join(f"{v:.6f}" for v in values)})
    write_csv(output / "summary.csv", summary)
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == "__main__":
    main()
