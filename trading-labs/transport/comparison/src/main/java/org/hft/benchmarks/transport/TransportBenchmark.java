package org.hft.benchmarks.transport;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Sequential process supervisor. A failed run retains evidence but has no COMPLETE marker. */
public final class TransportBenchmark {
    static final long SEED = 20261030;
    record Fork(String experiment, TransportAdapter.Kind kind, int producers, int batch, int fork) {
        String id() { return experiment + "-" + kind + "-" + producers + "p-b" + batch + "-f" + fork; }
    }

    static List<Fork> plan() {
        List<Fork> main = new ArrayList<>(), batching = new ArrayList<>();
        for (var kind : TransportAdapter.Kind.values()) for (int p : new int[]{1, 2, 4, 8})
            for (int f = 1; f <= 2; f++) main.add(new Fork("main", kind, p, 1, f));
        Collections.shuffle(main, new Random(SEED));
        for (int batch : new int[]{1, 32}) for (int f = 1; f <= 2; f++)
            batching.add(new Fork("batching", TransportAdapter.Kind.AGRONA, 4, batch, f));
        Collections.shuffle(batching, new Random(SEED));
        main.addAll(batching);
        return main;
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("preflight")) { BenchmarkCoordinator.preflight(); return; }
        if (args.length != 2 || !args[0].equals("run")) throw new IllegalArgumentException("run OUTPUT | preflight");
        Path output = Path.of(args[1]).toAbsolutePath().normalize();
        Files.createDirectories(output.getParent());
        Files.createDirectory(output); // Atomic refusal to overwrite any existing run.
        Path raw = Files.createDirectory(output.resolve("raw"));
        try {
            List<Fork> plan = plan();
            String environment = TransportForkMain.environment() + "seed=" + SEED + "\ncommit="
                    + command("git", "rev-parse", "HEAD") + "\nworking.tree.before.run=\n"
                    + command("git", "status", "--porcelain=v1", "--untracked-files=all")
                    + "\ncpu=" + command("powershell.exe", "-NoProfile", "-Command",
                    "(Get-CimInstance Win32_Processor).Name") + "\norder=\n"
                    + String.join("\n", plan.stream().map(Fork::id).toList()) + "\n";
            Files.writeString(raw.resolve("environment.txt"), environment, StandardOpenOption.CREATE_NEW);
            snapshot(raw);
            BenchmarkCoordinator.preflight();
            Files.writeString(raw.resolve("preflight.txt"), "PASS capacity and 100000 messages at 1P/4P per transport; Agrona batch32 100000\n");
            String java = Path.of(System.getProperty("java.home"), "bin", "java.exe").toString();
            for (int i = 0; i < plan.size(); i++) {
                Fork fork = plan.get(i);
                Path dir = Files.createDirectory(raw.resolve(fork.id()));
                List<String> invocation = List.of(java,
                        "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED",
                        "--add-opens=java.base/java.util.zip=ALL-UNNAMED",
                        "-cp", System.getProperty("java.class.path"), TransportForkMain.class.getName(),
                        dir.toString(), fork.experiment, fork.kind.name(), Integer.toString(fork.producers),
                        Integer.toString(fork.batch), Integer.toString(fork.fork));
                Files.write(dir.resolve("command.txt"), invocation, StandardOpenOption.CREATE_NEW);
                System.out.println("START " + (i + 1) + "/36 " + fork.id());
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
            CsvReporter.combine(raw, plan.stream().map(Fork::id).toList());
            SummaryReporter.write(output);
            Files.writeString(output.resolve("COMPLETE"), "32 main JVM / 480 trials; 4 batching JVM / 60 trials; all valid\n",
                    StandardOpenOption.CREATE_NEW);
            System.out.println("COMPLETE " + output);
        } catch (Throwable failure) {
            Files.writeString(output.resolve("FAILED.txt"), failure.toString(), StandardOpenOption.CREATE_NEW);
            throw failure;
        }
    }

    static String command(String... command) throws Exception {
        // git status can exceed pipe capacity after archiving a run. Do not wait for
        // process exit while its unread stdout pipe prevents that exit.
        Path capture = Files.createTempFile("transport-metadata-", ".txt");
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(capture.toFile()).start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) throw new IOException("metadata timeout");
            String value = Files.readString(capture).trim();
            if (process.exitValue() != 0) throw new IOException("metadata failure " + Arrays.toString(command) + ": " + value);
            return value;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            Files.deleteIfExists(capture);
        }
    }

    static void snapshot(Path raw) throws Exception {
        Path sources = Files.createDirectory(raw.resolve("sources"));
        List<Path> paths = new ArrayList<>(List.of(Path.of("trading-labs/build.gradle.kts"), Path.of("trading-market-data/build.gradle.kts"),
                Path.of("build.gradle.kts"), Path.of("settings.gradle.kts"), Path.of("gradle/wrapper/gradle-wrapper.properties"),
                Path.of("trading-market-data/src/main/java/org/hft/concurrent/MpscRingBuffer.java")));
        try (var files = Files.walk(Path.of("trading-labs/transport/comparison/src/main"))) {
            paths.addAll(files.filter(Files::isRegularFile).toList());
        }
        try (var files = Files.walk(Path.of("trading-labs/gradle"))) {
            paths.addAll(files.filter(Files::isRegularFile).toList());
        }
        paths.sort(Comparator.comparing(Path::toString));
        List<String> sums = new ArrayList<>();
        for (Path path : paths) {
            Path target = sources.resolve(path);
            Files.createDirectories(target.getParent());
            Files.copy(path, target);
            sums.add(hash(path) + "  " + path.toString().replace('\\', '/'));
        }
        Files.write(sources.resolve("SHA256SUMS.txt"), sums, StandardOpenOption.CREATE_NEW);
        List<String> jars = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            Path path = Path.of(entry);
            if (entry.endsWith(".jar")) jars.add(hash(path) + "  " + path);
        }
        Files.write(raw.resolve("classpath-SHA256SUMS.txt"), jars, StandardOpenOption.CREATE_NEW);
    }

    static String hash(Path path) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)));
    }
}
