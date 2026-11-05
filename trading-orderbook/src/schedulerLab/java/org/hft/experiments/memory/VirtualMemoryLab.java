package org.hft.experiments.memory;

import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Locale;
import java.util.Random;

/** Linux lab with 4 KiB base pages; counters cover the entire JVM process. */
public final class VirtualMemoryLab {
    static final int PAGE_BYTES = 4096;
    static final int INTS_PER_PAGE = PAGE_BYTES / Integer.BYTES;
    private static volatile int checksum;

    private VirtualMemoryLab() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !(args[0].equals("faults") || args[0].equals("chase"))) {
            throw new IllegalArgumentException("Usage: faults <positive MiB> | chase <positive pages>");
        }
        int size = Integer.parseInt(args[1]);
        checkedSize(size, args[0].equals("faults") ? 1024 * 1024 : INTS_PER_PAGE);
        if (!Files.isReadable(Path.of("/proc/self/stat"))) {
            throw new IllegalStateException("Linux /proc required; verify getconf PAGESIZE = 4096");
        }
        if (args[0].equals("faults")) {
            faults(size);
        } else {
            chase(size);
        }
        // Optional diagnostic, strictly after all measured sections. No pause in workload.
        String smaps = System.getProperty("llt.smaps.output");
        if (smaps != null) {
            Files.writeString(Path.of(smaps), Files.readString(Path.of("/proc/self/smaps")));
        }
    }

    static int checkedSize(int value, int scale) {
        if (value <= 0 || value > Integer.MAX_VALUE / scale) {
            throw new IllegalArgumentException("Size must be positive and fit a single buffer/array");
        }
        return value * scale;
    }

    private static void faults(int mib) throws Exception {
        int bytes = checkedSize(mib, 1024 * 1024);
        Path file = Files.createTempFile("llt-pages-", ".bin");
        try {
            try (FileChannel channel = FileChannel.open(file,
                    StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                channel.position(bytes - 1L);
                channel.write(ByteBuffer.wrap(new byte[]{0}));
                MappedByteBuffer map = channel.map(FileChannel.MapMode.READ_WRITE, 0, bytes);
                System.out.printf(Locale.ROOT, "Mapped %d MiB, pages=%d%n", mib, bytes / PAGE_BYTES);
                pass(map, bytes, (byte) 7, "first");
                pass(map, bytes, (byte) 9, "second");
            }
        } finally {
            // Linux permits unlink while mapped; mapping is reclaimed at JVM exit.
            Files.deleteIfExists(file);
        }
    }

    private static void pass(MappedByteBuffer map, int bytes, byte value, String label) throws Exception {
        long[] before = faultCounters();
        long start = System.nanoTime();
        for (int offset = 0; offset < bytes; offset += PAGE_BYTES) {
            map.put(offset, value);
        }
        long elapsed = System.nanoTime() - start;
        long[] after = faultCounters();
        System.out.printf(Locale.ROOT, "%s: %.3f ms, minor=%d, major=%d%n",
                label, elapsed / 1e6, after[0] - before[0], after[1] - before[1]);
    }

    private static long[] faultCounters() throws Exception {
        return parseFaultCounters(Files.readString(Path.of("/proc/self/stat")));
    }

    static long[] parseFaultCounters(String stat) {
        // comm can contain spaces and ')'. Tail starts at field 3 (state).
        int end = stat.lastIndexOf(')');
        if (end < 0) {
            throw new IllegalArgumentException("Invalid /proc stat");
        }
        String[] fields = stat.substring(end + 1).trim().split("\\s+");
        if (fields.length < 10) {
            throw new IllegalArgumentException("Incomplete /proc stat");
        }
        return new long[]{Long.parseLong(fields[7]), Long.parseLong(fields[9])};
    }

    static int[] shuffledPages(int pages) {
        checkedSize(pages, INTS_PER_PAGE);
        int[] order = new int[pages];
        for (int i = 0; i < pages; i++) {
            order[i] = i;
        }
        Random random = new Random(42);
        for (int i = pages - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            int tmp = order[i];
            order[i] = order[j];
            order[j] = tmp;
        }
        return order;
    }

    static int[] buildChain(int[] order) {
        int[] data = new int[checkedSize(order.length, INTS_PER_PAGE)];
        for (int i = 0; i < order.length; i++) {
            data[order[i] * INTS_PER_PAGE] = order[(i + 1) % order.length];
        }
        return data;
    }

    private static void chase(int pages) throws Exception {
        int[] order = shuffledPages(pages);
        int[] data = buildChain(order);
        int current = order[0];
        for (int i = 0; i < 2_000_000; i++) {
            current = data[current * INTS_PER_PAGE];
        }
        long[] before = faultCounters();
        int steps = 20_000_000;
        long start = System.nanoTime();
        for (int i = 0; i < steps; i++) {
            current = data[current * INTS_PER_PAGE];
        }
        long elapsed = System.nanoTime() - start;
        long[] after = faultCounters();
        checksum = current;
        System.out.printf(Locale.ROOT,
                "pages=%d, workingSet=%.1f MiB, ns/access=%.2f, minor=%d, major=%d, checksum=%d%n",
                pages, pages / 256.0, (double) elapsed / steps,
                after[0] - before[0], after[1] - before[1], checksum);
        if (current != order[(2_000_000 + steps) % pages]) {
            throw new IllegalStateException("Chain checksum mismatch");
        }
    }
}
