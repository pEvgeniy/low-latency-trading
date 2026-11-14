package org.hft.benchmarks.transport;

import com.lmax.disruptor.*;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class DisruptorBatchControlTest {
    @Test void validConcurrentTransfersAtAllBatchLimits() throws Exception {
        for (int batch : new int[]{1, 32, 1024}) {
            var r = new BenchmarkCoordinator().run(TransportAdapter.Kind.DISRUPTOR_MULTI, 4, 100_000, batch);
            assertEquals(100_000, r.consumed());
            assertEquals(5, r.workers().length);
        }
    }

    @Test void deterministicPlanHasSixDistinctForks() {
        assertEquals(DisruptorBatchControl.plan(), DisruptorBatchControl.plan());
        assertEquals(6, new HashSet<>(DisruptorBatchControl.plan()).size());
    }

    @Test void metadataOutputLargerThanPipeCapacityDoesNotDeadlock() throws Exception {
        String output = TransportBenchmark.command("powershell.exe", "-NoProfile", "-Command", "[Console]::Write(('x' * 100000))");
        assertEquals(100000, output.length());
    }

    @Test void prepublishedBacklogRevisitsOverlappingAvailabilityRanges() {
        for (int batch : new int[]{1, 32, 1024}) {
            RingBuffer<TransportAdapter.QuoteEvent> ring = RingBuffer.createMultiProducer(
                    TransportAdapter.QuoteEvent::new, 1024, new BusySpinWaitStrategy());
            CountingBarrier barrier = new CountingBarrier(ring.newBarrier());
            BatchEventProcessor<?>[] holder = new BatchEventProcessor<?>[1];
            long[] processed = {0}, batches = {0};
            EventHandler<TransportAdapter.QuoteEvent> handler = (event, sequence, endOfBatch) -> {
                assertEquals(processed[0], event.bid);
                assertEquals(sequence + 1, event.ask);
                processed[0]++;
                if (endOfBatch) batches[0]++;
                if (processed[0] == 1024) holder[0].halt();
            };
            var processor = new BatchEventProcessorBuilder().setMaxBatchSize(batch).build(ring, barrier, handler);
            holder[0] = processor;
            // Assertion failures must escape, rather than library default logging/skipping.
            processor.setExceptionHandler(new ExceptionHandler<TransportAdapter.QuoteEvent>() {
                public void handleEventException(Throwable ex, long sequence, TransportAdapter.QuoteEvent event) { throw new AssertionError(ex); }
                public void handleOnStartException(Throwable ex) { throw new AssertionError(ex); }
                public void handleOnShutdownException(Throwable ex) { throw new AssertionError(ex); }
            });
            ring.addGatingSequences(processor.getSequence());
            for (int i = 0; i < 1024; i++) {
                long sequence = ring.next();
                ring.get(sequence).bid = i;
                ring.get(sequence).ask = i + 1;
                ring.publish(sequence);
            }
            processor.run();
            assertEquals(1024, processed[0]);
            assertEquals(1023, processor.getSequence().get());
            assertEquals(1024 / batch, batches[0]);
            assertEquals(1024 / batch, barrier.calls);
            // Fully published backlog: the library scans [requested,1023] before applying batch limit.
            long expectedRangeSum = switch (batch) { case 1 -> 524800; case 32 -> 16896; default -> 1024; };
            assertEquals(expectedRangeSum, barrier.returnedRangeSum);
            System.out.println("Backlog1024 batch=" + batch + " barrierCalls=" + barrier.calls
                    + " sumReturnedRanges=" + barrier.returnedRangeSum);
        }
    }

    /** Test-only decorator; not installed in performance trials. */
    static final class CountingBarrier implements SequenceBarrier {
        final SequenceBarrier delegate;
        long calls, returnedRangeSum;
        CountingBarrier(SequenceBarrier delegate) { this.delegate = delegate; }
        public long waitFor(long sequence) throws AlertException, InterruptedException, TimeoutException {
            long available = delegate.waitFor(sequence);
            calls++;
            returnedRangeSum += Math.max(0, available - sequence + 1);
            return available;
        }
        public long getCursor() { return delegate.getCursor(); }
        public boolean isAlerted() { return delegate.isAlerted(); }
        public void alert() { delegate.alert(); }
        public void clearAlert() { delegate.clearAlert(); }
        public void checkAlert() throws AlertException { delegate.checkAlert(); }
    }
}
