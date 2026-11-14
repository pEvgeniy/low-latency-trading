package org.hft.experiments.marketdatasnapshot;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** LLT-004.3: consistency observations, not a throughput or latency benchmark. */
public final class MarketDataSnapshotExperiment {
    private MarketDataSnapshotExperiment() { }

    private record Quote(long bid, long ask) {
        Quote {
            if (ask != bid + 1) {
                throw new IllegalArgumentException("ask must equal bid + 1");
            }
        }
    }

    private abstract static class State {
        volatile boolean done;
        long updatesWritten; // Producer-owned; coordinator reads only after join.
        abstract void publish(long bid);
        abstract boolean isConsistent();
    }

    private static final class SeparateFields extends State {
        volatile long bid = 0;
        volatile long ask = 1;

        @Override void publish(long nextBid) {
            bid = nextBid;
            ask = nextBid + 1;
        }

        @Override boolean isConsistent() {
            long observedBid = bid;
            long observedAsk = ask;
            return observedAsk == observedBid + 1;
        }
    }

    private static final class ImmutableSnapshot extends State {
        volatile Quote current = new Quote(0, 1);

        @Override void publish(long bid) {
            current = new Quote(bid, bid + 1);
        }

        @Override boolean isConsistent() {
            Quote observed = current; // Exactly one reference read per sample.
            return observed.ask() == observed.bid() + 1;
        }
    }

    private record Result(long reads, long inconsistent) {
        String format(String label) {
            return label + ":\n  Reads: " + reads
                    + "\n  Inconsistent snapshots: " + inconsistent + "\n";
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 2) {
            throw new IllegalArgumentException("Usage: [positive updates] [output directory]");
        }
        int updates = args.length > 0 ? Integer.parseInt(args[0]) : 1_000_000;
        if (updates <= 0) throw new IllegalArgumentException("updates must be positive");
        Path output = Path.of(args.length > 1 ? args[1] : "build/reports/market-data-snapshot")
                .toAbsolutePath();
        Files.createDirectories(output);
        Files.deleteIfExists(output.resolve("results.txt"));
        Files.writeString(output.resolve("environment.txt"),
                "java.runtime.version=" + System.getProperty("java.runtime.version")
                        + "\njava.vendor=" + System.getProperty("java.vendor")
                        + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                        + "\narch=" + System.getProperty("os.arch")
                        + "\navailableProcessors=" + Runtime.getRuntime().availableProcessors()
                        + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                        + "\nupdatesPerVariant=" + updates + "\n");
        Result separate = run(new SeparateFields(), updates);
        Result immutable = run(new ImmutableSnapshot(), updates);
        String report = "LLT-004.3 — Safe Publication\n\n"
                + separate.format("Separate volatile fields") + "\n"
                + immutable.format("Immutable volatile snapshot");
        System.out.print(report);
        if (immutable.inconsistent() != 0) {
            throw new IllegalStateException("Immutable snapshot invariant violated");
        }
        Files.writeString(output.resolve("results.txt"), report);
    }

    private static Result run(State state, int updates) throws Exception {
        CountDownLatch consumerReady = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Result[] result = new Result[1]; // Consumer-owned; published to coordinator by join.
        Thread producer = Thread.ofPlatform().daemon().name("quote-producer").unstarted(() -> {
            try {
                consumerReady.await(); // One startup handshake, never per update.
                for (long bid = 1; bid <= updates; bid++) {
                    state.publish(bid);
                }
                state.updatesWritten = updates;
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            } finally {
                state.done = true;
            }
        });
        Thread consumer = Thread.ofPlatform().daemon().name("quote-consumer").unstarted(() -> {
            try {
                long reads = 1;
                long inconsistent = state.isConsistent() ? 0 : 1;
                consumerReady.countDown();
                while (!state.done) {
                    if (!state.isConsistent()) inconsistent++;
                    reads++;
                }
                result[0] = new Result(reads, inconsistent);
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
                state.done = true;
            } finally {
                consumerReady.countDown();
            }
        });
        try {
            producer.start();
            consumer.start();
            if (!producer.join(Duration.ofSeconds(30)) || !consumer.join(Duration.ofSeconds(30))) {
                throw new IllegalStateException("Experiment timeout; no valid result");
            }
            if (failure.get() != null) {
                throw new IllegalStateException("Worker failed", failure.get());
            }
            if (state.updatesWritten != updates || result[0] == null || result[0].reads() < 1
                    || result[0].inconsistent() > result[0].reads() || !state.isConsistent()) {
                throw new IllegalStateException("Invalid completion state");
            }
            return result[0];
        } finally {
            state.done = true;
            producer.interrupt();
            consumer.interrupt();
            producer.join(1_000);
            consumer.join(1_000);
        }
    }
}
