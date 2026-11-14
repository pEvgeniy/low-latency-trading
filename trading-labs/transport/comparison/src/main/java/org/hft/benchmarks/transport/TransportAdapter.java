package org.hft.benchmarks.transport;

import com.lmax.disruptor.*;
import org.agrona.concurrent.MessageHandler;
import org.agrona.concurrent.UnsafeBuffer;
import org.agrona.concurrent.ringbuffer.ManyToOneRingBuffer;
import org.agrona.concurrent.ringbuffer.RingBufferDescriptor;
import org.hft.concurrent.MpscRingBuffer;
import org.jctools.queues.MpscArrayQueue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.CancellationException;

/** Concurrent producers; one consumer. No mutable transport state escapes this harness. */
abstract class TransportAdapter implements AutoCloseable {
    enum Kind { CUSTOM, AGRONA, JCTOOLS_ALLOCATING, DISRUPTOR_MULTI }
    final CorrectnessValidator validator;

    TransportAdapter(CorrectnessValidator validator) { this.validator = validator; }

    static TransportAdapter create(Kind kind, CorrectnessValidator validator, int batch) {
        return switch (kind) {
            case CUSTOM -> new Custom(validator);
            case AGRONA -> new Agrona(validator, batch);
            case JCTOOLS_ALLOCATING -> new Jctools(validator);
            case DISRUPTOR_MULTI -> new DisruptorTransport(validator, batch);
        };
    }

    abstract boolean tryOffer(long bid, long ask);
    abstract void consume();

    long send(long bid, long ask) {
        long full = 0;
        while (!tryOffer(bid, ask)) { full++; retry(); }
        return full;
    }

    static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException("worker interrupted");
    }

    static void retry() { checkInterrupted(); Thread.onSpinWait(); }
    @Override public void close() { }

    static final class Custom extends TransportAdapter {
        final MpscRingBuffer ring = new MpscRingBuffer(1024);
        final MpscRingBuffer.Message target = new MpscRingBuffer.Message();
        Custom(CorrectnessValidator v) { super(v); }
        boolean tryOffer(long bid, long ask) { return ring.offer(bid, ask); }
        void consume() {
            while (validator.consumed < validator.total) {
                if (ring.poll(target) == MpscRingBuffer.PollResult.SUCCESS)
                    validator.accept(target.bid(), target.ask());
                else retry();
            }
        }
    }

    static final class Agrona extends TransportAdapter {
        final UnsafeBuffer buffer = new UnsafeBuffer(ByteBuffer.allocateDirect(
                32 * 1024 + RingBufferDescriptor.TRAILER_LENGTH));
        final ManyToOneRingBuffer ring = new ManyToOneRingBuffer(buffer);
        final MessageHandler handler;
        final int batch;
        Agrona(CorrectnessValidator v, int batch) {
            super(v);
            if (batch != 1 && batch != 32) throw new IllegalArgumentException("batch");
            this.batch = batch;
            handler = (type, data, offset, length) -> {
                if (type != 1 || length != 16) throw new IllegalStateException("Agrona header");
                v.accept(data.getLong(offset, ByteOrder.LITTLE_ENDIAN),
                        data.getLong(offset + 8, ByteOrder.LITTLE_ENDIAN));
            };
        }
        boolean tryOffer(long bid, long ask) {
            int index = ring.tryClaim(1, 16);
            if (index == ManyToOneRingBuffer.INSUFFICIENT_CAPACITY) return false;
            boolean committed = false;
            try {
                buffer.putLong(index, bid, ByteOrder.LITTLE_ENDIAN);
                buffer.putLong(index + 8, ask, ByteOrder.LITTLE_ENDIAN);
                ring.commit(index);
                committed = true;
                return true;
            } finally {
                if (!committed) ring.abort(index);
            }
        }
        void consume() {
            while (validator.consumed < validator.total) if (ring.read(handler, batch) == 0) retry();
        }
    }

    record Quote(long bid, long ask) { }
    static final class Jctools extends TransportAdapter {
        final MpscArrayQueue<Quote> queue = new MpscArrayQueue<>(1024);
        Jctools(CorrectnessValidator v) { super(v); }
        // Used by capacity preflight only; measured sends allocate once before retry.
        boolean tryOffer(long bid, long ask) { return queue.offer(new Quote(bid, ask)); }
        @Override long send(long bid, long ask) {
            Quote quote = new Quote(bid, ask);
            long full = 0;
            while (!queue.offer(quote)) { full++; retry(); }
            return full;
        }
        void consume() {
            while (validator.consumed < validator.total) {
                Quote quote = queue.poll();
                if (quote == null) retry(); else validator.accept(quote.bid(), quote.ask());
            }
        }
    }

    static final class QuoteEvent { long bid; long ask; }
    static final class DisruptorTransport extends TransportAdapter {
        // createMultiProducer is ProducerType.MULTI, including 1P trials.
        final RingBuffer<QuoteEvent> ring = RingBuffer.createMultiProducer(
                QuoteEvent::new, 1024, new BusySpinWaitStrategy());
        final BatchEventProcessor<QuoteEvent> processor;
        DisruptorTransport(CorrectnessValidator v, int batch) {
            super(v);
            if (batch != 1 && batch != 32 && batch != 1024) throw new IllegalArgumentException("batch");
            EventHandler<QuoteEvent> handler = (event, sequence, endOfBatch) -> {
                v.accept(event.bid, event.ask);
                if (!endOfBatch && batch == 1) throw new IllegalStateException("batching enabled");
                if (v.consumed == v.total) close();
            };
            processor = new BatchEventProcessorBuilder().setMaxBatchSize(batch)
                    .build(ring, ring.newBarrier(), handler);
            processor.setExceptionHandler(new ExceptionHandler<QuoteEvent>() {
                private void fail(Throwable ex) { throw new IllegalStateException("Disruptor consumer failed", ex); }
                public void handleEventException(Throwable ex, long sequence, QuoteEvent event) { fail(ex); }
                public void handleOnStartException(Throwable ex) { fail(ex); }
                public void handleOnShutdownException(Throwable ex) { fail(ex); }
            });
            ring.addGatingSequences(processor.getSequence());
        }
        boolean tryOffer(long bid, long ask) {
            long sequence;
            try { sequence = ring.tryNext(); }
            catch (InsufficientCapacityException full) { return false; }
            try {
                QuoteEvent event = ring.get(sequence);
                event.bid = bid;
                event.ask = ask;
                return true;
            } finally { ring.publish(sequence); }
        }
        void consume() { processor.run(); }
        @Override public void close() { processor.halt(); }
    }
}
