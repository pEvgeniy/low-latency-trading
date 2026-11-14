package org.hft.experiments.backpressure;

import org.hft.concurrent.MpscRingBuffer;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/** Read-only diagnostic access, no replacement queue, callbacks or source instrumentation. */
final class QueueOccupancy {
    private static final VarHandle CLAIMED;
    private static final VarHandle CONSUMED;
    static {
        try {
            var lookup = MethodHandles.privateLookupIn(MpscRingBuffer.class, MethodHandles.lookup());
            CLAIMED = lookup.findVarHandle(MpscRingBuffer.class, "producerSequence", long.class);
            CONSUMED = lookup.findVarHandle(MpscRingBuffer.class, "consumerSequence", long.class);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    /** Consumer thread only, between polls: c is stable while reading p. */
    static long sample(MpscRingBuffer queue) {
        long consumed = (long) CONSUMED.getAcquire(queue);
        long claimed = (long) CLAIMED.getVolatile(queue);
        long occupied = claimed - consumed;
        if (occupied < 0 || occupied > queue.capacity()) {
            throw new IllegalStateException("Invalid sampled reservation occupancy: " + occupied);
        }
        return occupied;
    }
}
