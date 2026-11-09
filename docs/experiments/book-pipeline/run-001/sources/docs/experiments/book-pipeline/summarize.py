"""Describe independent JVMs without pooling percentiles or adding segment percentiles."""
import csv
from pathlib import Path
import statistics
import sys


def summarize(output):
    rows = list(csv.DictReader((output / "results.csv").open(encoding="utf-8")))
    groups = {}
    for row in rows:
        key = tuple(row[field] for field in ["instrumentation", "transport", "mode", "rate", "segment"])
        groups.setdefault(key, []).append(row)
    summary = []
    for key, values in sorted(groups.items()):
        if len(values) < 5 or len({row["fork"] for row in values}) != len(values):
            raise RuntimeError(f"Need five distinct JVMs: {key}")
        row = dict(zip(["instrumentation", "transport", "mode", "rate", "segment"], key))
        row["forks"] = len(values)
        for field in ["p50_ns", "p99_ns", "p999_ns", "max_ns", "throughput_msg_s", "failed_offers", "publication_backpressure"]:
            numbers = [float(value[field]) for value in values]
            row[field + "_median"] = statistics.median(numbers)
            row[field + "_min"] = min(numbers)
            row[field + "_max"] = max(numbers)
        row["worker_bytes_per_event"] = statistics.median(
            sum(int(value[field]) for field in ["sender_bytes", "receiver_bytes", "book_bytes"]) / int(value["count"])
            for value in values)
        for worker in ["sender", "receiver", "book"]:
            row[worker + "_cpu_pct"] = statistics.median(
                100 * int(value[worker + "_cpu_ns"]) / int(value[worker + "_wall_ns"])
                if int(value[worker + "_wall_ns"]) else 0 for value in values)
        summary.append(row)
    with (output / "summary.csv").open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=list(summary[0]))
        writer.writeheader(); writer.writerows(summary)
    text = ["# LLT-018.1 — локальная сводка", "",
            "Медианы показателей пяти JVM; диапазон p99 — min..max между JVM. Все времена в μs.",
            "Это не pooled percentiles и не доверительные интервалы. Segment percentiles не складываются.", "",
            "## Минимально инструментированный E2E", "",
            "| Transport | Book | Rate | msg/s | p50 | p99 (range) | p99.9 | max (worst JVM) | B/event workers | CPU sender/receiver/book % |",
            "|---|---|---:|---:|---:|---:|---:|---:|---:|---|" ]
    for row in summary:
        if row["instrumentation"] == "E2E" and row["segment"] == "e2e":
            text.append(f"| {row['transport']} | {row['mode']} | {row['rate']} | {row['throughput_msg_s_median']:.0f} | "
                        f"{row['p50_ns_median']/1000:.3f} | {row['p99_ns_median']/1000:.3f} "
                        f"({row['p99_ns_min']/1000:.3f}..{row['p99_ns_max']/1000:.3f}) | "
                        f"{row['p999_ns_median']/1000:.3f} | {row['max_ns_max']/1000:.3f} | "
                        f"{row['worker_bytes_per_event']:.1f} | {row['sender_cpu_pct']:.1f}/{row['receiver_cpu_pct']:.1f}/{row['book_cpu_pct']:.1f} |")
    text += ["", "## Diagnostic segments", "", "| Transport | Book | Rate | Segment | p50 μs | p99 μs | p99.9 μs |",
             "|---|---|---:|---|---:|---:|---:|"]
    for row in summary:
        if row["instrumentation"] == "SEGMENTS":
            text.append(f"| {row['transport']} | {row['mode']} | {row['rate']} | {row['segment']} | "
                        f"{row['p50_ns_median']/1000:.3f} | {row['p99_ns_median']/1000:.3f} | {row['p999_ns_median']/1000:.3f} |")
    (output / "summary.md").write_text("\n".join(text) + "\n", encoding="utf-8")


if __name__ == "__main__":
    summarize(Path(sys.argv[1]))
