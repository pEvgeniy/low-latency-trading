package org.hft.benchmarks.transport;

import java.lang.management.ManagementFactory;
import java.nio.file.*;

/** One configuration in a fresh JVM; never launches another process. */
public final class TransportForkMain {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        String experiment = args[1];
        var kind = TransportAdapter.Kind.valueOf(args[2]);
        int producers = Integer.parseInt(args[3]), batch = Integer.parseInt(args[4]), fork = Integer.parseInt(args[5]);
        Files.writeString(dir.resolve("environment.txt"), environment(), StandardOpenOption.CREATE_NEW);
        BenchmarkCoordinator coordinator = new BenchmarkCoordinator();
        try (CsvReporter reporter = new CsvReporter(dir)) {
            for (int trial = 0; trial < 15; trial++) {
                var r = coordinator.run(kind, producers, BenchmarkCoordinator.MESSAGES, batch);
                reporter.write(experiment, kind, producers, batch, fork, trial, r);
                System.out.printf(java.util.Locale.ROOT, "%s %s %dP batch=%d fork=%d trial=%d %.3f M msg/s%n",
                        experiment, kind, producers, batch, fork, trial, r.throughput() / 1e6);
            }
        }
        Files.writeString(dir.resolve("COMPLETE"), "15 valid trials\n", StandardOpenOption.CREATE_NEW);
    }

    static String environment() {
        var runtime = ManagementFactory.getRuntimeMXBean();
        var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        return "java=" + System.getProperty("java.runtime.version") + "\nvm=" + System.getProperty("java.vm.name")
                + "\nvendor=" + System.getProperty("java.vendor") + "\njava.home=" + System.getProperty("java.home")
                + "\njvm.arguments=" + runtime.getInputArguments() + "\nos=" + System.getProperty("os.name")
                + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")
                + "\nlogical.processors=" + Runtime.getRuntime().availableProcessors()
                + "\nheap.init=" + memory.getInit() + "\nheap.max=" + memory.getMax()
                + "\ngc=" + ManagementFactory.getGarbageCollectorMXBeans().stream().map(b -> b.getName()).toList()
                + "\nlibraries=Agrona 2.6.1; JCTools 4.0.7; Disruptor 4.0.0\n";
    }
}
