import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/** Read-only analysis of weighted allocation samples; no application code/dependencies needed. */
public class AllocationAnalysis {
    record Stats(long samples, long weight) {
        Stats plus(Stats other) { return new Stats(samples + other.samples, weight + other.weight); }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        List<Path> recordings;
        try (Stream<Path> paths = Files.walk(root)) {
            recordings = paths.filter(path -> path.getFileName().toString().matches("fork-\\d+\\.jfr"))
                    .sorted().toList();
        }
        if (recordings.isEmpty()) throw new IllegalArgumentException("no fork recordings found");
        Map<String, Stats> types = new TreeMap<>();
        Map<String, Stats> ownership = new TreeMap<>();
        Map<String, Stats> sites = new TreeMap<>();
        Map<String, Stats> adjustedTypes = new TreeMap<>();
        Map<String, Stats> adjustedOwnership = new TreeMap<>();
        Map<String, Stats> adjustedSites = new TreeMap<>();
        List<String> perFork = new ArrayList<>();
        List<String> firstSamples = new ArrayList<>();
        firstSamples.add("recording\tthread\tweightBytes\ttype\ttimestamp\tstack");
        List<String> largeSamples = new ArrayList<>();
        largeSamples.add("recording\tthread\tweightBytes\ttype\ttimestamp\tstack");
        perFork.add("recording\tsamples\tweightBytes\tfirstSample\tlastSample");
        for (Path recording : recordings) {
            Set<Long> sampledThreads = new HashSet<>();
            long count = 0;
            long weight = 0;
            String first = "";
            String last = "";
            // RecordingFile order can differ from timestamp order across thread buffers.
            List<RecordedEvent> events = RecordingFile.readAllEvents(recording).stream()
                    .filter(event -> event.getEventType().getName().equals("jdk.ObjectAllocationSample"))
                    .sorted(Comparator.comparing(RecordedEvent::getStartTime)).toList();
            for (RecordedEvent event : events) {
                    String type = event.getClass("objectClass").getName();
                    long bytes = event.getLong("weight");
                    List<String> frames = new ArrayList<>();
                    if (event.getStackTrace() != null) {
                        for (RecordedFrame frame : event.getStackTrace().getFrames()) {
                            frames.add(frame.getMethod().getType().getName() + "."
                                    + frame.getMethod().getName() + ":" + frame.getLineNumber());
                        }
                    }
                    boolean production = frames.stream().anyMatch(frame -> frame.startsWith("org.hft.orderbook."));
                    boolean batch = frames.stream().anyMatch(frame -> frame.startsWith("org.hft.benchmarks.OrderBookBenchmark.applyBatch:"));
                    boolean setup = frames.stream().anyMatch(frame -> frame.startsWith("org.hft.benchmarks.OrderBookBenchmark.setup:"));
                    String owner = setup ? "benchmark-preparation"
                            : production && batch ? "production-applyBatch"
                            : production ? "production-unresolved-context"
                            : frames.stream().anyMatch(frame -> frame.startsWith("org.openjdk.jmh."))
                            ? "JMH-control" : "JDK-JFR-other";
                    String productionSite = frames.stream().filter(frame -> frame.startsWith("org.hft.orderbook."))
                            .findFirst().orElse("none");
                    String thread = event.getThread("eventThread") == null ? "unknown"
                            : event.getThread("eventThread").getJavaName();
                    long threadId = event.getThread("eventThread") == null ? -1
                            : event.getThread("eventThread").getJavaThreadId();
                    boolean firstInThread = sampledThreads.add(threadId);
                    if (firstInThread) {
                        firstSamples.add(root.relativize(recording) + "\t" + thread + "\t" + bytes
                                + "\t" + type + "\t" + event.getStartTime() + "\t" + String.join(" <- ", frames));
                    }
                    if (bytes >= 100_000_000) {
                        largeSamples.add(root.relativize(recording) + "\t" + thread + "\t" + bytes
                                + "\t" + type + "\t" + event.getStartTime() + "\t" + String.join(" <- ", frames));
                    }
                    Stats sample = new Stats(1, bytes);
                    types.merge(type, sample, Stats::plus);
                    ownership.merge(owner, sample, Stats::plus);
                    sites.merge(type + "\t" + owner + "\t" + productionSite + "\t" + thread
                            + "\t" + String.join(" <- ", frames), sample, Stats::plus);
                    // First weight may include bytes allocated before recording started.
                    // Dropping it is a sensitivity analysis, not an exact accounting of bytes.
                    if (!firstInThread) {
                        adjustedTypes.merge(type, sample, Stats::plus);
                        adjustedOwnership.merge(owner, sample, Stats::plus);
                        adjustedSites.merge(type + "\t" + owner + "\t" + productionSite + "\t" + thread
                                + "\t" + String.join(" <- ", frames), sample, Stats::plus);
                    }
                    count++;
                    weight += bytes;
                    if (first.isEmpty()) first = event.getStartTime().toString();
                    last = event.getStartTime().toString();
            }
            perFork.add(root.relativize(recording) + "\t" + count + "\t" + weight + "\t" + first + "\t" + last);
        }
        long total = types.values().stream().mapToLong(Stats::weight).sum();
        write(root.resolve("allocation-types.tsv"), "type", types, total);
        write(root.resolve("allocation-ownership.tsv"), "owner", ownership, total);
        write(root.resolve("allocation-sites.tsv"), "type\towner\tproductionSite\tthread\tstack", sites, total);
        long adjustedTotal = adjustedTypes.values().stream().mapToLong(Stats::weight).sum();
        write(root.resolve("allocation-types-boundary-excluded.tsv"), "type", adjustedTypes, adjustedTotal);
        write(root.resolve("allocation-ownership-boundary-excluded.tsv"), "owner", adjustedOwnership, adjustedTotal);
        write(root.resolve("allocation-sites-boundary-excluded.tsv"), "type\towner\tproductionSite\tthread\tstack", adjustedSites, adjustedTotal);
        Files.write(root.resolve("recordings.tsv"), perFork);
        Files.write(root.resolve("first-samples.tsv"), firstSamples);
        Files.write(root.resolve("large-samples.tsv"), largeSamples);
        System.out.println("Recordings=" + recordings.size() + ", sampledWeight=" + total
                + ", samples=" + types.values().stream().mapToLong(Stats::samples).sum());
        System.out.println("Boundary-excluded sampledWeight=" + adjustedTotal);
        for (String line : Files.readAllLines(root.resolve("allocation-types-boundary-excluded.tsv")).stream().limit(14).toList()) {
            System.out.println(line);
        }
        for (String line : Files.readAllLines(root.resolve("allocation-ownership-boundary-excluded.tsv"))) System.out.println(line);
    }

    private static void write(Path path, String keys, Map<String, Stats> values, long total) throws Exception {
        List<String> output = new ArrayList<>();
        output.add("samples\tweightBytes\tweightPercent\t" + keys);
        values.entrySet().stream().sorted(Map.Entry.comparingByValue(
                Comparator.comparingLong(Stats::weight).reversed())).forEach(entry -> {
                    Stats stats = entry.getValue();
                    output.add(stats.samples + "\t" + stats.weight + "\t"
                            + String.format(Locale.ROOT, "%.6f", 100.0 * stats.weight / total) + "\t" + entry.getKey());
                });
        Files.write(path, output);
    }
}
