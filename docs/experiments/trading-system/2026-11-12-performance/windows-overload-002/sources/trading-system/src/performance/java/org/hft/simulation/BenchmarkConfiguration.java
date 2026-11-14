package org.hft.simulation;

import java.nio.file.Path;

/** Finite open-loop trace; no feedback changes the scheduled arrival times. */
public record BenchmarkConfiguration(Mode mode, Workload workload, Profile profile, long rate, int count,
                                     int warmup, int capacity, long seed, boolean probes, Path output) {
    public enum Mode { DIRECT, SPSC, AERON_IPC }
    public enum Workload { W1, W2, W3 }
    public enum Profile { CAPACITY, OPERATIONAL }
    public BenchmarkConfiguration {
        if (mode == null || workload == null || profile == null || output == null) throw new NullPointerException();
        if (rate < 0 || rate > 1_000_000_000L || count < 1 || count > 500_000 || warmup < 0 || (long) count + warmup > 500_000
                || capacity < 2 || capacity > 65536 || Integer.bitCount(capacity) != 1) throw new IllegalArgumentException("configuration");
    }
    public long arrival(long start, int index) { return rate == 0 ? start : start + index * 1_000_000_000L / rate; }
    public static BenchmarkConfiguration parse(String[] a) {
        if (a.length != 11) throw new IllegalArgumentException("MODE W1|W2|W3 CAPACITY|OPERATIONAL rate count warmup capacity seed probes output policy(FIFO|PRO_RATA)");
        return new BenchmarkConfiguration(Mode.valueOf(a[0]), Workload.valueOf(a[1]), Profile.valueOf(a[2]),
                Long.parseLong(a[3]), Integer.parseInt(a[4]), Integer.parseInt(a[5]), Integer.parseInt(a[6]),
                Long.parseLong(a[7]), Boolean.parseBoolean(a[8]), Path.of(a[9]));
    }
}
