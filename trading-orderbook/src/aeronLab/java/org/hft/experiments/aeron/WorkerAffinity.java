package org.hft.experiments.aeron;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.win32.StdCallLibrary;

/** Lab-only Windows x64 thread affinity. Native loading happens before traffic counters. */
final class WorkerAffinity {
    interface Kernel extends StdCallLibrary {
        Pointer GetCurrentThread();
        long SetThreadAffinityMask(Pointer thread, long mask);
        int GetCurrentProcessorNumber();
    }
    private WorkerAffinity() { }
    static void pin(int cpu) {
        if (cpu < 0) return; // correctness tests only
        if (!System.getProperty("os.name").startsWith("Windows") || Native.POINTER_SIZE != 8)
            throw new IllegalStateException("This affinity adapter requires Windows x64");
        if (cpu >= 64) throw new IllegalArgumentException("Single CPU group only");
        Kernel kernel = Native.load("kernel32", Kernel.class);
        long mask = 1L << cpu;
        Pointer thread = kernel.GetCurrentThread();
        if (kernel.SetThreadAffinityMask(thread, mask) == 0
                || kernel.SetThreadAffinityMask(thread, mask) != mask
                || kernel.GetCurrentProcessorNumber() != cpu)
            throw new IllegalStateException("Cannot verify affinity for CPU " + cpu);
    }
}
