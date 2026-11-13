package org.hft.simulation;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

/** Opt-in agent counters, confined to one measured owner. Never referenced by production sources. */
public final class HistoryProbe {
    private static final com.sun.management.ThreadMXBean BEAN = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private static final int CAPACITY = 2048;
    private static final String[] NAMES = new String[CAPACITY];
    private static final int[] GROUPS = new int[CAPACITY];
    private static final long[] CALLS = new long[CAPACITY], WALL = new long[CAPACITY], BYTES = new long[CAPACITY];
    private static final long[] EXCLUSIVE_WALL = new long[CAPACITY], EXCLUSIVE_BYTES = new long[CAPACITY];
    private static final int[] METHODS = new int[512];
    private static final long[] STARTS = new long[512], ALLOCATIONS = new long[512], CHILD_WALL = new long[512], CHILD_BYTES = new long[512];
    private static int registered, depth;
    private static Thread owner;
    private static boolean active;
    public static volatile Object sink;

    static { BEAN.setThreadAllocatedMemoryEnabled(true); }
    private HistoryProbe() { }

    public static synchronized int register(String name, int group) {
        if (registered == CAPACITY) throw new IllegalStateException("probe method capacity");
        int id = registered++; NAMES[id] = name; GROUPS[id] = group; return id;
    }
    public static long allocated() { return BEAN.getThreadAllocatedBytes(Thread.currentThread().threadId()); }
    static long cpu() { return BEAN.getCurrentThreadCpuTime(); }

    public static void enter(int method) {
        if (!active || Thread.currentThread() != owner) return;
        int d = depth++;
        METHODS[d] = method; CHILD_WALL[d] = 0; CHILD_BYTES[d] = 0;
        ALLOCATIONS[d] = allocated(); STARTS[d] = System.nanoTime();
    }
    public static void exit(int method) {
        if (!active || Thread.currentThread() != owner) return;
        long end = System.nanoTime(), bytes = allocated();
        int d = --depth;
        if (d < 0 || METHODS[d] != method) throw new IllegalStateException("unbalanced history probe");
        long elapsed = end - STARTS[d], allocated = bytes - ALLOCATIONS[d];
        CALLS[method]++; WALL[method] += elapsed; BYTES[method] += allocated;
        EXCLUSIVE_WALL[method] += elapsed - CHILD_WALL[d]; EXCLUSIVE_BYTES[method] += allocated - CHILD_BYTES[d];
        if (d > 0) { CHILD_WALL[d - 1] += elapsed; CHILD_BYTES[d - 1] += allocated; }
    }
    static void start() {
        if (active) throw new IllegalStateException("nested probe interval");
        Arrays.fill(CALLS, 0); Arrays.fill(WALL, 0); Arrays.fill(BYTES, 0);
        Arrays.fill(EXCLUSIVE_WALL, 0); Arrays.fill(EXCLUSIVE_BYTES, 0);
        depth = 0; owner = Thread.currentThread(); active = true;
    }
    static String stop(String prefix) {
        active = false;
        if (depth != 0) throw new IllegalStateException("unclosed probe interval");
        var rows = new StringBuilder();
        for (int i = 0; i < registered; i++) if (CALLS[i] != 0)
            rows.append(prefix).append(',').append(GROUPS[i]).append(',').append(NAMES[i]).append(',')
                    .append(CALLS[i]).append(',').append(WALL[i]).append(',').append(EXCLUSIVE_WALL[i]).append(',')
                    .append(BYTES[i]).append(',').append(EXCLUSIVE_BYTES[i]).append('\n');
        return rows.toString();
    }
}
