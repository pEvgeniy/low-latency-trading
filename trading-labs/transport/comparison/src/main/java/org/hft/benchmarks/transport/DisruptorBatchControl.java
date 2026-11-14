package org.hft.benchmarks.transport;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Changes only the batch limit in the existing transport trial; original run stays archived. */
public final class DisruptorBatchControl {
    record Fork(int batch, int fork) {
        String id() { return "disruptor-b" + batch + "-f" + fork; }
    }

    static List<Fork> plan() {
        List<Fork> plan = new ArrayList<>();
        for (int batch : new int[]{1, 32, 1024}) for (int fork = 1; fork <= 2; fork++) plan.add(new Fork(batch, fork));
        Collections.shuffle(plan, new Random(TransportBenchmark.SEED));
        return plan;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("OUTPUT_DIRECTORY");
        Path output = Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectories(output.getParent());
        Files.createDirectory(output);
        Path raw = Files.createDirectory(output.resolve("raw"));
        try {
            List<Fork> plan = plan();
            Files.writeString(raw.resolve("environment.txt"), TransportForkMain.environment()
                    + "seed=" + TransportBenchmark.SEED + "\ncommit=" + TransportBenchmark.command("git", "rev-parse", "HEAD")
                    + "\nworking.tree.before.run=\n" + TransportBenchmark.command("git", "status", "--porcelain=v1", "--untracked-files=all")
                    + "\ncpu=" + TransportBenchmark.command("powershell.exe", "-NoProfile", "-Command", "(Get-CimInstance Win32_Processor).Name")
                    + "\norder=\n" + String.join("\n", plan.stream().map(Fork::id).toList()) + "\n",
                    StandardOpenOption.CREATE_NEW);
            TransportBenchmark.snapshot(raw);
            BenchmarkCoordinator coordinator = new BenchmarkCoordinator();
            for (int batch : new int[]{1, 32, 1024}) {
                coordinator.run(TransportAdapter.Kind.DISRUPTOR_MULTI, 4, 100_000, batch);
                System.out.println("PREFLIGHT PASS Disruptor 4P batch=" + batch);
            }
            Files.writeString(raw.resolve("preflight.txt"), "PASS: 4P/1C, 100000 messages per batch=1/32/1024\n");
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            for (int i = 0; i < plan.size(); i++) {
                Fork fork = plan.get(i);
                Path dir = Files.createDirectory(raw.resolve(fork.id()));
                List<String> invocation = List.of(java,
                        "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                        "--add-opens=java.base/java.util.zip=ALL-UNNAMED",
                        "-cp", System.getProperty("java.class.path"), TransportForkMain.class.getName(),
                        dir.toString(), "disruptor-control", "DISRUPTOR_MULTI", "4", Integer.toString(fork.batch), Integer.toString(fork.fork));
                Files.write(dir.resolve("command.txt"), invocation, StandardOpenOption.CREATE_NEW);
                System.out.println("START " + (i + 1) + "/6 " + fork.id());
                Process process = new ProcessBuilder(invocation).redirectErrorStream(true)
                        .redirectOutput(dir.resolve("fork.log").toFile()).start();
                try {
                    if (!process.waitFor(45, TimeUnit.MINUTES)) throw new IOException("fork timeout " + fork.id());
                    if (process.exitValue() != 0 || !Files.exists(dir.resolve("COMPLETE")))
                        throw new IOException("fork failed " + fork.id() + "; see fork.log");
                } finally {
                    if (process.isAlive()) {
                        process.destroyForcibly();
                        if (!process.waitFor(10, TimeUnit.SECONDS)) throw new IOException("fork kill timeout");
                    }
                }
                System.out.println("PASS " + fork.id() + " (15 trials)");
            }
            for (String name : List.of("trials.csv", "allocations.csv", "gc.csv")) {
                List<String> combined = new ArrayList<>();
                for (Fork fork : plan) {
                    List<String> lines = Files.readAllLines(raw.resolve(fork.id()).resolve(name));
                    int expected = name.equals("allocations.csv") ? 76 : 16;
                    if (lines.size() != expected) throw new IOException("incomplete " + fork.id() + "/" + name);
                    if (combined.isEmpty()) combined.add(lines.getFirst());
                    combined.addAll(lines.subList(1, lines.size()));
                }
                Files.write(raw.resolve(name), combined, StandardOpenOption.CREATE_NEW);
            }
            report(output);
            Files.writeString(output.resolve("COMPLETE"), "6 JVM / 90 valid trials / 900000000 messages\n", StandardOpenOption.CREATE_NEW);
            System.out.println("COMPLETE " + output);
        } catch (Throwable failure) {
            Files.writeString(output.resolve("FAILED.txt"), failure.toString(), StandardOpenOption.CREATE_NEW);
            throw failure;
        }
    }

    static void report(Path output) throws IOException {
        List<SummaryReporter.Row> rows = SummaryReporter.read(output.resolve("raw/trials.csv"));
        if (rows.size() != 60) throw new IOException("missing measurements");
        Map<String, Double> consumerCpu = new HashMap<>();
        for (String line : Files.readAllLines(output.resolve("raw/allocations.csv")).subList(1, 451)) {
            String[] c = line.split(",");
            if (c[7].equals("consumer") && c[6].equals("measurement"))
                consumerCpu.put(c[3] + ":" + c[4] + ":" + c[5], SummaryReporter.number(c[9]) / 10_000_000);
        }
        StringBuilder text = new StringBuilder("Disruptor 4.0.0 — maxBatchSize control, 4P/1C\n\n"
                + "6 sequential JVM, 90 trials (30 warmup + 60 measurement), 10000000 messages/trial.\n"
                + "Median across 20 measurement trials per limit. CPU: ms per 1M messages, worker sums.\n\n"
                + "| maxBatchSize | Median M/s | Min–max M/s | Fork1 / fork2 median M/s | CPU total ms/1M | CPU consumer ms/1M | CPU producers ms/1M | FULL/msg | B/msg |\n"
                + "|---:|---:|---|---|---:|---:|---:|---:|---:|\n");
        for (int batch : new int[]{1, 32, 1024}) {
            var group = rows.stream().filter(r -> r.batch() == batch).toList();
            if (group.size() != 20) throw new IOException("incomplete batch=" + batch);
            List<Double> consumers = consumerCpu.entrySet().stream().filter(e -> e.getKey().startsWith(batch + ":"))
                    .map(Map.Entry::getValue).sorted().toList();
            if (consumers.size() != 20) throw new IOException("missing consumer CPU");
            double consumerMedian = (consumers.get(9) + consumers.get(10)) / 2;
            // Producer CPU must be normalized per trial before taking its median.
            List<Double> producerCpu = new ArrayList<>();
            for (String line : Files.readAllLines(output.resolve("raw/trials.csv")).subList(1, 91)) {
                String[] c = line.split(",");
                if (Integer.parseInt(c[3]) == batch && c[6].equals("measurement"))
                    producerCpu.add(SummaryReporter.number(c[16]) / 10_000_000 - consumerCpu.get(c[3] + ":" + c[4] + ":" + c[5]));
            }
            producerCpu.sort(Double::compare);
            text.append("| ").append(batch).append(" | ").append(SummaryReporter.fmt(SummaryReporter.median(group, r -> r.throughput() / 1e6)))
                    .append(" | ").append(SummaryReporter.fmt(group.stream().mapToDouble(r -> r.throughput() / 1e6).min().orElseThrow()))
                    .append("–").append(SummaryReporter.fmt(group.stream().mapToDouble(r -> r.throughput() / 1e6).max().orElseThrow()))
                    .append(" | ").append(SummaryReporter.fmt(SummaryReporter.median(group.stream().filter(r -> r.fork() == 1).toList(), r -> r.throughput() / 1e6)))
                    .append(" / ").append(SummaryReporter.fmt(SummaryReporter.median(group.stream().filter(r -> r.fork() == 2).toList(), r -> r.throughput() / 1e6)))
                    .append(" | ").append(SummaryReporter.fmt(SummaryReporter.median(group, r -> r.cpu() / r.consumed())))
                    .append(" | ").append(SummaryReporter.fmt(consumerMedian))
                    .append(" | ").append(SummaryReporter.fmt((producerCpu.get(9) + producerCpu.get(10)) / 2))
                    .append(" | ").append(SummaryReporter.fmt(SummaryReporter.median(group, r -> r.full() / r.consumed())))
                    .append(" | ").append(SummaryReporter.fmt(SummaryReporter.median(group, r -> r.bytes() / r.consumed()))).append(" |\n");
        }
        Files.writeString(output.resolve("results.txt"), text, StandardOpenOption.CREATE_NEW);
    }
}
