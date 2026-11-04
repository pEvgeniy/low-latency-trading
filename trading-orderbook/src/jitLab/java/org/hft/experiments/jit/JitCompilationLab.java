package org.hft.experiments.jit;

import java.lang.management.ManagementFactory;
import java.util.Objects;

/** Single-threaded compiler experiment, independent of the trading domain. */
public final class JitCompilationLab {
    public interface PricingRule {
        long apply(long price);
    }

    public static final class TightRule implements PricingRule {
        public long apply(long price) { return price + 1; }
    }

    public static final class WideRule implements PricingRule {
        public long apply(long price) { return price + 7; }
    }

    private JitCompilationLab() { }

    public static long apply(PricingRule rule, long price) {
        return rule.apply(price);
    }

    public static long hotLoop(PricingRule rule, int iterations, int seed) {
        Objects.requireNonNull(rule, "rule");
        if (iterations < 0 || seed < 0 || seed > 1023) {
            throw new IllegalArgumentException("iterations >= 0 and 0 <= seed <= 1023 required");
        }
        long sum = 0;
        for (int i = 0; i < iterations; i++) {
            sum += apply(rule, (i + (long) seed) & 1023);
        }
        return sum;
    }

    // Independent arithmetic oracle: sum of complete cycles plus the partial cycle.
    private static long prefix(long count) {
        long remainder = count % 1024;
        return count / 1024 * 523_776 + remainder * (remainder - 1) / 2;
    }

    private static long expected(int count, int seed, int offset) {
        return prefix((long) seed + count) - prefix(seed) + (long) count * offset;
    }

    private static long phase(String name, PricingRule tight, PricingRule wide,
                              int rounds, int count, int seed, int mode) {
        System.out.println("PHASE " + name);
        long checksum = 0;
        long oracle = 0;
        long start = System.nanoTime();
        for (int round = 0; round < rounds; round++) {
            boolean useWide = mode == 1 || (mode == 2 && (round & 1) != 0);
            checksum += hotLoop(useWide ? wide : tight, count, seed);
        }
        long elapsed = System.nanoTime() - start;
        for (int round = 0; round < rounds; round++) {
            boolean useWide = mode == 1 || (mode == 2 && (round & 1) != 0);
            oracle += expected(count, seed, useWide ? 7 : 1);
        }
        if (checksum != oracle) throw new AssertionError(name + ": " + checksum + " != " + oracle);
        System.out.println("RESULT phase=" + name + " checksum=" + checksum
                + " expected=" + oracle + " elapsedNs=" + elapsed
                + " operations=" + (long) rounds * count);
        return checksum;
    }

    public static void main(String[] args) {
        int seed = args.length == 0 ? 17 : Integer.parseInt(args[0]);
        if (args.length > 1 || seed < 0 || seed > 1023) {
            throw new IllegalArgumentException("Usage: JitCompilationLab [seed: 0..1023]");
        }
        System.out.println("VM " + System.getProperty("java.vm.name") + " "
                + System.getProperty("java.runtime.version"));
        System.out.println("FLAGS " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.println("WORKLOAD seed=" + seed + " osrIterations=4000000 rounds=12000 count=256");
        // Load BOTH classes before warming: isolate receiver-profile change from late class loading.
        PricingRule tight = new TightRule();
        PricingRule wide = new WideRule();
        long total = phase("osr-tight", tight, wide, 1, 4_000_000, seed, 0);
        total += phase("mono-tight", tight, wide, 12_000, 256, seed, 0);
        total += phase("new-wide", tight, wide, 12_000, 256, seed, 1);
        total += phase("mixed", tight, wide, 12_000, 256, seed, 2);
        System.out.println("CHECKSUM " + total + " PASS");
    }
}
