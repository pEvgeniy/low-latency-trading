"""Rebuild medians/totals from the 32 independently forked CSV files (stdlib only)."""
import csv
import statistics
import sys
from pathlib import Path

raw = Path(sys.argv[1])
if not (raw / "SUCCESS.txt").exists():
    raise SystemExit("Incomplete suite: SUCCESS.txt missing")
files = sorted(raw.glob("*.csv"))
if len(files) != 32:
    raise SystemExit(f"Expected 32 CSVs, got {len(files)}")
groups = {}
for file in files:
    with file.open(newline="", encoding="utf-8") as stream:
        rows = list(csv.DictReader(stream))
    assert len(rows) == 15, file
    assert sum(r["phase"] == "warmup" for r in rows) == 5, file
    measured = [r for r in rows if r["phase"] == "measurement"]
    assert len(measured) == 10, file
    for row in rows:
        assert int(row["accepted"]) + int(row["rejected"]) == int(row["messages"]), file
        assert row["accepted"] == row["consumed"], file
        assert all(int(row[key]) == 0 for key in ("lost", "duplicates", "orderingViolations")), file
        if row["policy"] != "REJECT":
            assert int(row["rejected"]) == 0, file
        else:
            assert row["rejected"] == row["full"], file
    first = measured[0]
    key = first["load"], int(first["producers"]), first["policy"], first["pass"]
    assert key not in groups, key
    groups[key] = measured


def median(rows, key):
    return statistics.median(float(row[key]) for row in rows)


def total(rows, key):
    return sum(int(row[key]) for row in rows)


def us(value):
    return "n/a" if value < 0 else f"{value / 1_000:.3f}"


def latency(rows, prefix):
    return " / ".join(us(median(rows, prefix + suffix + "Nanos")) for suffix in ("P50", "P99", "P999"))


summary = []
lines = ["# LLT-009.1 — локальные результаты", "",
         "Сгенерировано `analyze.py` из 32 CSV. 5 warmup + 10 measurement trials на JVM;",
         "warmup исключены из таблиц. Throughput/CPU — медианы trials из THROUGHPUT pass;",
         "FULL/PENDING/rejected — суммы 10 trials этого pass. Latency — медианы",
         "соответствующих per-trial percentiles из отдельного LATENCY pass; единицы мкс.",
         "Это не pooled percentiles и не confidence intervals. CPU — сумма CPU time всех producers",
         "и отдельно CPU consumer; значения в мс на trial. Occupancy — максимум наблюдений",
         "диагностического pass, включая reservations, не число готовых payloads.", ""]
for load in ("CLOSED", "SCHEDULED"):
    for producers in (1, 4):
        lines += [f"## {load}, {producers}P + 1C, capacity 1024", "",
                  "| Policy | Throughput msg/s median [min–max] | FULL total | Rejected total | PENDING total | Producer CPU ms | Consumer CPU ms | Max occupancy observed |",
                  "|---|---:|---:|---:|---:|---:|---:|---:|"]
        for policy in ("SPIN", "YIELD", "PARK", "REJECT"):
            throughput = groups[load, producers, policy, "THROUGHPUT"]
            diagnostic = groups[load, producers, policy, "LATENCY"]
            rate = median(throughput, "throughputMsgPerSecond")
            rates = [float(r["throughputMsgPerSecond"]) for r in throughput]
            occupancy = max(int(r["maxOccupancyObserved"]) for r in diagnostic)
            lines.append(f"| {policy} | {rate:,.0f} [{min(rates):,.0f}–{max(rates):,.0f}] | "
                         f"{total(throughput, 'full'):,} | {total(throughput, 'rejected'):,} | "
                         f"{total(throughput, 'pending'):,} | {median(throughput, 'producerCpuNanos') / 1e6:.3f} | "
                         f"{median(throughput, 'consumerCpuNanos') / 1e6:.3f} | {occupancy} |")
            summary.append(dict(load=load, producers=producers, policy=policy, throughputMedian=rate,
                                fullTotal=total(throughput, "full"), rejectedTotal=total(throughput, "rejected"),
                                pendingTotal=total(throughput, "pending"), maxOccupancyObserved=occupancy,
                                producerCpuMs=median(throughput, "producerCpuNanos") / 1e6,
                                consumerCpuMs=median(throughput, "consumerCpuNanos") / 1e6,
                                waitP99Us=median(diagnostic, "waitP99Nanos") / 1e3,
                                e2eP99Us=median(diagnostic, "e2eP99Nanos") / 1e3,
                                lagP99Us=median(throughput, "lagP99Nanos") / 1e3,
                                generatedRate=median(throughput, "generationMsgPerSecond")))
        lines += ["", "| Policy | Successful send p50 / p99 / p99.9 µs | E2E p50 / p99 / p99.9 µs | Rejection p50 / p99 / p99.9 µs | Accepted latency samples total |",
                  "|---|---:|---:|---:|---:|"]
        for policy in ("SPIN", "YIELD", "PARK", "REJECT"):
            rows = groups[load, producers, policy, "LATENCY"]
            lines.append(f"| {policy} | {latency(rows, 'wait')} | {latency(rows, 'e2e')} | "
                         f"{latency(rows, 'rejection')} | {total(rows, 'waitSamples'):,} |")
        if load == "SCHEDULED":
            lines += ["", "Target: **1,000,000 generated messages/s aggregate**, fixed absolute schedule.", "",
                      "| Policy / pass | Actual generation msg/s | Lag p50 / p99 / p99.9 µs | Max lag ms | Events late by > one producer period |",
                      "|---|---:|---:|---:|---:|"]
            for policy in ("SPIN", "YIELD", "PARK", "REJECT"):
                for measure_pass in ("THROUGHPUT", "LATENCY"):
                    rows = groups[load, producers, policy, measure_pass]
                    lines.append(f"| {policy} / {measure_pass} | {median(rows, 'generationMsgPerSecond'):,.0f} | "
                                 f"{latency(rows, 'lag')} | {max(int(r['lagMaxNanos']) for r in rows) / 1e6:.3f} | "
                                 f"{total(rows, 'lagOverPeriod'):,} / {total(rows, 'messages'):,} |")
        lines.append("")

lines += ["## Correctness", "", "Во всех 480 trials (160 warmup + 320 measurement):",
          "accepted == consumed, lost accepted = 0, duplicates = 0, ordering violations = 0;",
          "rejected IDs не извлекались. Retry policies не отвергли ни одного сообщения.",
          "Отдельный deterministic REJECT test: accepted 1024, rejected 1024, drained 1024.", ""]
(raw.parent / "results.md").write_text("\n".join(lines), encoding="utf-8")
with (raw.parent / "summary.csv").open("w", encoding="utf-8", newline="") as stream:
    writer = csv.DictWriter(stream, fieldnames=summary[0].keys())
    writer.writeheader()
    writer.writerows(summary)
print(f"Validated {len(files)} CSV files, 480 trials; wrote results.md and summary.csv")
