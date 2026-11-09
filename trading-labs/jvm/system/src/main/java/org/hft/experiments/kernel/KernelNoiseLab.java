package org.hft.experiments.kernel;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;

/** Standalone single-threaded competitor; no shared workload state. */
public final class KernelNoiseLab {
    private static volatile long sink;

    private KernelNoiseLab() { }

    public static void main(String[] args) throws Exception {
        int seconds = parseSeconds(args);
        if (args[0].equals("compute")) {
            compute(seconds);
        } else {
            syscall(seconds);
        }
    }

    static int parseSeconds(String[] args) {
        if (args.length != 2 || !(args[0].equals("compute") || args[0].equals("syscall"))) {
            throw new IllegalArgumentException("Usage: compute|syscall <seconds>");
        }
        int seconds = Integer.parseInt(args[1]);
        if (seconds <= 0) {
            throw new IllegalArgumentException("seconds must be positive");
        }
        return seconds;
    }

    private static void compute(int seconds) {
        long state = 0x9E3779B97F4A7C15L;
        long operations = 0;
        System.out.println("ready: compute");
        long start = System.nanoTime();
        long duration = TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() - start < duration) {
            for (int i = 0; i < 4096; i++) {
                state ^= state << 13;
                state ^= state >>> 7;
                state ^= state << 17;
            }
            operations += 4096;
        }
        sink = state;
        System.out.printf("compute: operations=%d checksum=%d%n", operations, sink);
    }

    private static void syscall(int seconds) throws Exception {
        ByteBuffer buffer = ByteBuffer.allocateDirect(256);
        try (FileChannel channel = FileChannel.open(Path.of("/dev/null"), StandardOpenOption.WRITE)) {
            long writes = 0;
            System.out.println("ready: syscall");
            long start = System.nanoTime();
            long duration = TimeUnit.SECONDS.toNanos(seconds);
            while (System.nanoTime() - start < duration) {
                buffer.clear();
                while (buffer.hasRemaining()) {
                    if (channel.write(buffer) <= 0) {
                        throw new IllegalStateException("write made no progress");
                    }
                }
                writes++;
            }
            System.out.printf("syscall: writes=%d, writes/s=%.2f%n",
                    writes, writes / ((System.nanoTime() - start) / 1e9));
        }
    }
}
