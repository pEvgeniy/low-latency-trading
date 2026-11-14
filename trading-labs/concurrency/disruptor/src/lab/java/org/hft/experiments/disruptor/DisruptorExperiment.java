package org.hft.experiments.disruptor;

import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Correctness plus allocation deltas; deliberately reports no throughput. */
public final class DisruptorExperiment {
    private DisruptorExperiment() { }

    record Result(long[] counts, long[] producerBytes, long[] consumerBytes) { }

    static ThreadMXBean allocationCounter() {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean)
                || !bean.isThreadAllocatedMemorySupported()) {
            throw new UnsupportedOperationException("per-thread allocation counter unavailable");
        }
        if (!bean.isThreadAllocatedMemoryEnabled()) bean.setThreadAllocatedMemoryEnabled(true);
        return bean;
    }

    static Result run(int warmupPerProducer, int measuredPerProducer, ThreadMXBean bean) throws Exception {
        if (warmupPerProducer < 0 || measuredPerProducer <= 0
                || (bean != null && warmupPerProducer == 0)) throw new IllegalArgumentException();
        long perProducer = (long) warmupPerProducer + measuredPerProducer;
        long warmupTotal = (long) warmupPerProducer * QuotePipeline.PRODUCERS;
        long total = perProducer * QuotePipeline.PRODUCERS;
        long[] producerBytes = {-1, -1};
        Thread[] producers = new Thread[QuotePipeline.PRODUCERS];
        CountDownLatch warmed = new CountDownLatch(QuotePipeline.PRODUCERS);
        CountDownLatch measure = new CountDownLatch(1);
        QuotePipeline pipeline = new QuotePipeline(warmupTotal, total, bean, null);
        try {
            for (int p = 0; p < producers.length; p++) {
                final int producer = p;
                producers[p] = new Thread(() -> {
                    try {
                        if (bean != null) {
                            for (int i = 0; i < 100; i++) bean.getCurrentThreadAllocatedBytes();
                        }
                        for (long i = 0; i < warmupPerProducer; i++) pipeline.publish(producer, i);
                        warmed.countDown();
                        if (!measure.await(QuotePipeline.TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("measurement gate timeout");
                        }
                        long before = bean == null ? -1 : bean.getCurrentThreadAllocatedBytes();
                        for (long i = warmupPerProducer; i < perProducer; i++) pipeline.publish(producer, i);
                        if (bean != null) producerBytes[producer] = bean.getCurrentThreadAllocatedBytes() - before;
                    } catch (Throwable ex) { pipeline.failure.compareAndSet(null, ex); }
                }, "quote-producer-" + p);
                producers[p].start();
            }
            if (!warmed.await(QuotePipeline.TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                pipeline.checkRunning();
                throw new IllegalStateException("producer warmup timeout");
            }
            pipeline.drain(warmupTotal);
            measure.countDown();
            for (Thread producer : producers) {
                producer.join(TimeUnit.SECONDS.toMillis(QuotePipeline.TIMEOUT_SECONDS));
                if (producer.isAlive()) throw new IllegalStateException("producer timeout");
            }
            pipeline.checkRunning();
            pipeline.drain(total);
        } finally {
            measure.countDown();
            pipeline.closed = true;
            for (Thread producer : producers) if (producer != null) producer.interrupt();
            try { pipeline.close(); }
            finally {
                for (Thread producer : producers) {
                    if (producer != null) {
                        producer.join(TimeUnit.SECONDS.toMillis(QuotePipeline.TIMEOUT_SECONDS));
                        if (producer.isAlive()) throw new IllegalStateException("producer cleanup timeout");
                    }
                }
            }
        }
        long[] counts = new long[3];
        long[] consumerBytes = new long[3];
        for (int h = 0; h < pipeline.handlers.length; h++) {
            QuotePipeline.Handler handler = pipeline.handlers[h];
            if (handler.count != total || handler.next[0] != perProducer || handler.next[1] != perProducer) {
                throw new IllegalStateException("incomplete consumer");
            }
            if (bean != null && (handler.beforeBytes < 0 || handler.allocatedBytes < 0)) {
                throw new IllegalStateException("invalid consumer allocation counter");
            }
            counts[h] = handler.count;
            consumerBytes[h] = handler.allocatedBytes;
        }
        if (bean != null && (producerBytes[0] < 0 || producerBytes[1] < 0)) {
            throw new IllegalStateException("invalid producer allocation counter");
        }
        return new Result(counts, producerBytes, consumerBytes);
    }

    public static void main(String[] args) throws Exception {
        ThreadMXBean bean = allocationCounter();
        System.out.println("LLT-010.1 Disruptor 4.0.0; 2P / 3C / capacity 1024 / MULTI / BusySpin");
        System.out.println("JVM: " + System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"));
        System.out.println("OS: " + System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        System.out.println("JVM args: " + ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.println("Each trial: warmup 500000 + measured 1000000 events per producer; same worker threads.");
        for (int trial = 0; trial < 5; trial++) {
            Result result = run(500_000, 1_000_000, bean);
            System.out.println("Trial " + trial + ": Journal/Validation/Strategy=" + Arrays.toString(result.counts)
                    + "; producer bytes=" + Arrays.toString(result.producerBytes)
                    + "; consumer bytes=" + Arrays.toString(result.consumerBytes)
                    + "; lost=0 duplicates=0 producer-order=0 dependency=0");
        }
    }
}
