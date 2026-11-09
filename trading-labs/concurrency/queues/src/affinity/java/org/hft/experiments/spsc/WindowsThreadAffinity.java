package org.hft.experiments.spsc;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Optional Windows/x64 experiment helper; all native calls happen before the transfer loop. */
public final class WindowsThreadAffinity {
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup KERNEL = SymbolLookup.libraryLookup("kernel32", Arena.global());
    private static final MethodHandle CURRENT_THREAD = function("GetCurrentThread", FunctionDescriptor.of(ADDRESS));
    private static final MethodHandle SET_MASK = function("SetThreadAffinityMask", FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_LONG));
    private static final MethodHandle CURRENT_CPU = function("GetCurrentProcessorNumber", FunctionDescriptor.of(JAVA_INT));

    private WindowsThreadAffinity() { }

    public static int pin(int cpu) throws Throwable {
        if (!System.getProperty("os.name").startsWith("Windows") || ADDRESS.byteSize() != 8 || cpu < 0 || cpu >= 64) {
            throw new IllegalArgumentException("Windows/x64 processor group 0, CPU 0..63 required");
        }
        MemorySegment thread = (MemorySegment) CURRENT_THREAD.invokeExact();
        long mask = 1L << cpu;
        long previous = (long) SET_MASK.invokeExact(thread, mask);
        if (previous == 0) throw new IllegalStateException("SetThreadAffinityMask failed for CPU " + cpu);
        long confirmed = (long) SET_MASK.invokeExact(thread, mask);
        if (confirmed != mask) throw new IllegalStateException("Affinity mask verification failed");
        int observed = (int) CURRENT_CPU.invokeExact();
        if (observed != cpu) throw new IllegalStateException("Requested CPU " + cpu + ", observed " + observed);
        return observed;
    }

    private static MethodHandle function(String name, FunctionDescriptor descriptor) {
        return LINKER.downcallHandle(KERNEL.find(name).orElseThrow(), descriptor);
    }
}
