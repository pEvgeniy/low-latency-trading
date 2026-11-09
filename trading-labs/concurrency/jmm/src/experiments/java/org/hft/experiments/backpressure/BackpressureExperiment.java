package org.hft.experiments.backpressure;

import org.hft.concurrent.MpscRingBuffer;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static org.hft.concurrent.MpscRingBuffer.PollResult.*;

/** Validated component experiment, with separate throughput and latency JVMs. */
public final class BackpressureExperiment {
    static final int MESSAGES = 65_536;
    static final int WARMUPS = 5;
    static final int MEASUREMENTS = 10;
    static final long ARRIVALS_PER_SECOND = 1_000_000;
    static final int CONSUMER_BATCH = 64;
    static final long CONSUMER_PAUSE_NANOS = 0;
    static final int CONSUMER_WORK_ITERATIONS = 2048;
    private static final ThreadMXBean CPU = cpuCounter();

    enum Load { CLOSED, SCHEDULED }
    enum Pass { THROUGHPUT, LATENCY }

    record Config(int producers, int messages, BackpressurePolicy policy, Load load, Pass pass,
                  long rate, int batch, long pauseNanos, int workIterations) {
        Config {
            if ((producers != 1 && producers != 4) || messages <= 0 || messages % producers != 0
                    || rate <= 0 || batch <= 0 || pauseNanos < 0 || workIterations < 0) {
                throw new IllegalArgumentException("Invalid workload");
            }
            java.util.Objects.requireNonNull(policy);
            java.util.Objects.requireNonNull(load);
            java.util.Objects.requireNonNull(pass);
        }
    }

    record Trial(long elapsedNanos, int accepted, int rejected, int consumed, long full, long pending,
                 long empty, long maxOccupancyObserved, long producerCpuNanos, long consumerCpuNanos,
                 long generationSpanNanos, long lagOverPeriod, long[] waitNanos, long[] e2eNanos,
                 long[] rejectionNanos, long[] lagNanos) {
        double throughput() { return consumed * 1e9 / elapsedNanos; }
    }

    static Trial run(Config config) throws Exception {
        return run(config, null);
    }

    /** Consumer failure injection is test-only and outside the queue implementation. */
    static Trial run(Config config, Runnable consumerStart) throws Exception {
        int producers = config.producers();
        int messages = config.messages();
        int perProducer = messages / producers;
        boolean latency = config.pass() == Pass.LATENCY;
        boolean scheduled = config.load() == Load.SCHEDULED;
        var queue = new MpscRingBuffer(1024);
        var target = new MpscRingBuffer.Message();
        var failure = new AtomicReference<Throwable>();
        var remainingProducers = new AtomicInteger(producers);
        var ready = new CountDownLatch(producers + 1);
        var start = new CountDownLatch(1);
        long[] epoch = new long[1];
        byte[] decisions = new byte[messages]; // Single writer per ID; inspected only after joins.
        boolean[] seen = new boolean[messages]; // Consumer-owned.
        long[] created = latency ? new long[messages] : null;
        long[] waits = latency ? new long[messages] : null;
        long[] e2e = latency ? new long[messages] : null;
        long[] lags = scheduled ? new long[messages] : new long[0];
        long[] begin = new long[producers + 1];
        long[] end = new long[producers + 1];
        long[] cpu = new long[producers + 1];
        long[] full = new long[producers];
        long[] generationEnd = new long[producers];
        long[] consumer = new long[4]; // consumed, pending, empty, observed max occupancy
        Thread[] workers = new Thread[producers + 1];
        for (int p = 0; p < producers; p++) {
            int producer = p;
            workers[p] = worker("backpressure-P" + p, failure, () -> {
                awaitStart(ready, start);
                long cpuStart = CPU.getCurrentThreadCpuTime();
                begin[producer] = System.nanoTime();
                var sender = new BackpressureSender(config.policy(), failure);
                try {
                    for (int sequence = 0; sequence < perProducer; sequence++) {
                        int id = producer * perProducer + sequence;
                        long creation = 0;
                        if (scheduled) {
                            long ordinal = (long) sequence * producers + producer;
                            long due = epoch[0] + ordinal * 1_000_000_000L / config.rate();
                            creation = awaitDeadline(due, failure);
                            lags[id] = Math.max(0, creation - due);
                            generationEnd[producer] = creation;
                        }
                        if (latency) {
                            creation = System.nanoTime();
                            created[id] = creation; // Published to consumer by queue release/acquire.
                        }
                        boolean accepted = sender.offer(queue, id, id + 1L);
                        if (latency) waits[id] = System.nanoTime() - creation;
                        decisions[id] = (byte) (accepted ? 1 : 2);
                    }
                    full[producer] = sender.fullAttempts();
                    end[producer] = System.nanoTime();
                    cpu[producer] = CPU.getCurrentThreadCpuTime() - cpuStart;
                    if (!scheduled) generationEnd[producer] = end[producer];
                } finally {
                    remainingProducers.decrementAndGet();
                }
            });
        }
        workers[producers] = worker("backpressure-C", failure, () -> {
            awaitStart(ready, start);
            long cpuStart = CPU.getCurrentThreadCpuTime();
            begin[producers] = System.nanoTime();
            if (consumerStart != null) consumerStart.run();
            int[] last = new int[producers];
            Arrays.fill(last, -1);
            int consumed = 0;
            long workState = 1;
            long pending = 0, empty = 0, maximum = 0, attempts = 0;
            for (;;) {
                if ((attempts & 255) == 0) {
                    BackpressureSender.checkRunning(failure);
                    if (latency) maximum = Math.max(maximum, QueueOccupancy.sample(queue));
                }
                attempts++;
                // Observe completion before poll, so EMPTY is checked after all final publications.
                boolean producersDone = remainingProducers.get() == 0;
                var status = queue.poll(target);
                if (status != SUCCESS) {
                    if (status == PENDING) pending++;
                    else empty++;
                    if (producersDone) {
                        if (status != EMPTY) throw new IllegalStateException("Publication hole after producers finished");
                        break;
                    }
                    Thread.onSpinWait();
                    continue;
                }
                long bid = target.bid();
                if (bid < 0 || bid >= messages || target.ask() != bid + 1) {
                    throw new IllegalStateException("Invalid payload " + bid);
                }
                int id = (int) bid;
                int producer = id / perProducer;
                int sequence = id % perProducer;
                if (seen[id]) throw new IllegalStateException("Duplicate " + id);
                if (sequence <= last[producer]) throw new IllegalStateException("Producer ordering " + id);
                seen[id] = true;
                last[producer] = sequence;
                workState = consumerWork(workState ^ bid, config.workIterations());
                consumed++;
                if (latency) {
                    e2e[id] = System.nanoTime() - created[id];
                    if (e2e[id] < 0) throw new IllegalStateException("Negative latency");
                }
                if (consumed % config.batch() == 0 && config.pauseNanos() != 0) {
                    LockSupport.parkNanos(config.pauseNanos());
                }
            }
            end[producers] = System.nanoTime();
            cpu[producers] = CPU.getCurrentThreadCpuTime() - cpuStart;
            consumer[0] = consumed;
            consumer[1] = pending;
            consumer[2] = empty;
            consumer[3] = latency ? maximum : -1;
            workSink = workState;
        });
        for (Thread worker : workers) worker.start();
        try {
            if (!ready.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Ready timeout");
            epoch[0] = System.nanoTime();
            start.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            for (Thread worker : workers) {
                while (worker.isAlive()) {
                    if (failure.get() != null) throw new IllegalStateException("Worker failure", failure.get());
                    if (System.nanoTime() >= deadline) throw new IllegalStateException("Trial timeout");
                    worker.join(100);
                }
            }
            if (failure.get() != null) throw new IllegalStateException("Worker failure", failure.get());
            int accepted = 0, rejected = 0;
            for (int id = 0; id < messages; id++) {
                if (decisions[id] == 1) {
                    accepted++;
                    if (!seen[id]) throw new IllegalStateException("Lost accepted message " + id);
                } else if (decisions[id] == 2) {
                    rejected++;
                    if (seen[id]) throw new IllegalStateException("Rejected message delivered " + id);
                } else throw new IllegalStateException("Missing decision " + id);
            }
            if (accepted != consumer[0] || queue.poll(target) != EMPTY) {
                throw new IllegalStateException("Count or final EMPTY mismatch");
            }
            if (config.policy() != BackpressurePolicy.REJECT && rejected != 0) {
                throw new IllegalStateException("Retry policy rejected a message");
            }
            long elapsed = Arrays.stream(end).max().orElseThrow()
                    - (scheduled ? epoch[0] : Arrays.stream(begin).min().orElseThrow());
            long late = 0;
            long period = producers * 1_000_000_000L / config.rate();
            for (long lag : lags) if (lag > period) late++;
            for (long time : cpu) if (time < 0) throw new IllegalStateException("CPU time unavailable");
            return new Trial(elapsed, accepted, rejected, (int) consumer[0], Arrays.stream(full).sum(),
                    consumer[1], consumer[2], consumer[3], Arrays.stream(cpu, 0, producers).sum(), cpu[producers],
                    Arrays.stream(generationEnd).max().orElseThrow() - epoch[0], late,
                    latency ? select(waits, decisions, 1) : new long[0],
                    latency ? select(e2e, decisions, 1) : new long[0],
                    latency ? select(waits, decisions, 2) : new long[0], lags);
        } finally {
            start.countDown();
            failure.compareAndSet(null, new java.util.concurrent.CancellationException("Trial finished"));
            for (Thread worker : workers) worker.interrupt();
            for (Thread worker : workers) worker.join(1000);
            for (Thread worker : workers) if (worker.isAlive()) throw new IllegalStateException("Worker did not stop");
        }
    }

    private static volatile long workSink;

    /** Dependency chain retained by a volatile sink once after the loop; no per-message clock. */
    private static long consumerWork(long state, int iterations) {
        for (int i = 0; i < iterations; i++) {
            state ^= state >>> 12;
            state ^= state << 25;
            state ^= state >>> 27;
            state *= 0x2545F4914F6CDD1DL;
        }
        return state;
    }

    private static long[] select(long[] values, byte[] decisions, int selected) {
        int count = 0;
        for (byte decision : decisions) if (decision == selected) count++;
        long[] result = new long[count];
        int offset = 0;
        for (int i = 0; i < values.length; i++) if (decisions[i] == selected) result[offset++] = values[i];
        return result;
    }

    private static long awaitDeadline(long due, AtomicReference<Throwable> failure) {
        for (;;) {
            BackpressureSender.checkRunning(failure);
            long now = System.nanoTime();
            long remaining = due - now;
            if (remaining <= 0) return now;
            if (remaining > 50_000) LockSupport.parkNanos(remaining - 25_000);
            else Thread.onSpinWait();
        }
    }

    private static void awaitStart(CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        CPU.getCurrentThreadCpuTime();
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Start timeout");
    }

    @FunctionalInterface private interface Worker { void run() throws Exception; }

    private static Thread worker(String name, AtomicReference<Throwable> failure, Worker work) {
        return Thread.ofPlatform().name(name).daemon().unstarted(() -> {
            try { work.run(); }
            catch (Throwable error) { failure.compareAndSet(null, error); }
        });
    }

    private static ThreadMXBean cpuCounter() {
        var bean = ManagementFactory.getThreadMXBean();
        if (!bean.isCurrentThreadCpuTimeSupported()) throw new IllegalStateException("CPU time required");
        if (!bean.isThreadCpuTimeEnabled()) bean.setThreadCpuTimeEnabled(true);
        return bean;
    }

    /** Nearest rank; empty populations are explicitly represented as -1 (not zero latency). */
    static long percentile(long[] values, double fraction) {
        if (fraction <= 0 || fraction > 1) throw new IllegalArgumentException("Invalid percentile");
        if (values.length == 0) return -1;
        long[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[(int) Math.ceil(fraction * sorted.length) - 1];
    }

    static final String HEADER = "load,producers,policy,pass,phase,iteration,messages,accepted,rejected,consumed,"
            + "elapsedNanos,throughputMsgPerSecond,full,pending,empty,maxOccupancyObserved,producerCpuNanos,"
            + "consumerCpuNanos,generationSpanNanos,generationMsgPerSecond,lagOverPeriod,waitSamples,"
            + "waitP50Nanos,waitP99Nanos,waitP999Nanos,e2eSamples,e2eP50Nanos,e2eP99Nanos,e2eP999Nanos,"
            + "rejectionSamples,rejectionP50Nanos,rejectionP99Nanos,rejectionP999Nanos,"
            + "lagSamples,lagP50Nanos,lagP99Nanos,lagP999Nanos,lagMaxNanos,lost,duplicates,orderingViolations\n";

    static String row(Config config, Trial trial, int iteration) {
        String phase = iteration < WARMUPS ? "warmup" : "measurement";
        int number = iteration < WARMUPS ? iteration + 1 : iteration - WARMUPS + 1;
        return String.format(Locale.ROOT,
                "%s,%d,%s,%s,%s,%d,%d,%d,%d,%d,%d,%.6f,%d,%d,%d,%d,%d,%d,%d,%.6f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,0,0,0%n",
                config.load(), config.producers(), config.policy(), config.pass(), phase, number, config.messages(),
                trial.accepted(), trial.rejected(), trial.consumed(), trial.elapsedNanos(), trial.throughput(),
                trial.full(), trial.pending(), trial.empty(), trial.maxOccupancyObserved(), trial.producerCpuNanos(),
                trial.consumerCpuNanos(), trial.generationSpanNanos(), config.messages() * 1e9 / trial.generationSpanNanos(),
                trial.lagOverPeriod(), trial.waitNanos().length, percentile(trial.waitNanos(), .5),
                percentile(trial.waitNanos(), .99), percentile(trial.waitNanos(), .999), trial.e2eNanos().length,
                percentile(trial.e2eNanos(), .5), percentile(trial.e2eNanos(), .99), percentile(trial.e2eNanos(), .999),
                trial.rejectionNanos().length, percentile(trial.rejectionNanos(), .5),
                percentile(trial.rejectionNanos(), .99), percentile(trial.rejectionNanos(), .999), trial.lagNanos().length,
                percentile(trial.lagNanos(), .5), percentile(trial.lagNanos(), .99), percentile(trial.lagNanos(), .999),
                Arrays.stream(trial.lagNanos()).max().orElse(-1));
    }

    private static void fork(String[] args) throws Exception {
        Path output = Path.of(args[1]);
        Config config = new Config(Integer.parseInt(args[2]), MESSAGES,
                BackpressurePolicy.valueOf(args[3]), Load.valueOf(args[4]), Pass.valueOf(args[5]),
                ARRIVALS_PER_SECOND, CONSUMER_BATCH, CONSUMER_PAUSE_NANOS, CONSUMER_WORK_ITERATIONS);
        Files.writeString(Path.of(output + ".environment.txt"), environment());
        StringBuilder csv = new StringBuilder(HEADER);
        for (int iteration = 0; iteration < WARMUPS + MEASUREMENTS; iteration++) {
            Trial trial = run(config);
            csv.append(row(config, trial, iteration));
            Files.writeString(output, csv);
        }
    }

    private static String environment() {
        return "java=" + System.getProperty("java.runtime.version")
                + "\nvendor=" + System.getProperty("java.vendor")
                + "\nos=" + System.getProperty("os.name") + " " + System.getProperty("os.version")
                + "\narch=" + System.getProperty("os.arch")
                + "\nprocessors=" + Runtime.getRuntime().availableProcessors()
                + "\nprocessorIdentifier=" + System.getenv("PROCESSOR_IDENTIFIER")
                + "\njvmArgs=" + ManagementFactory.getRuntimeMXBean().getInputArguments()
                + "\ngc=" + ManagementFactory.getGarbageCollectorMXBeans().stream().map(b -> b.getName()).toList()
                + "\ncapacity=1024\nmessages=" + MESSAGES + "\nrate=" + ARRIVALS_PER_SECOND
                + "\nbatch=" + CONSUMER_BATCH + "\nconsumerPauseNanos=" + CONSUMER_PAUSE_NANOS
                + "\nconsumerWorkIterations=" + CONSUMER_WORK_ITERATIONS
                + "\nproducerParkNanos=" + BackpressureSender.PARK_NANOS + "\n";
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 6 && args[0].equals("fork")) {
            fork(args);
            return;
        }
        if (args.length != 1) throw new IllegalArgumentException("New output directory required");
        Path output = Path.of(args[0]).toAbsolutePath();
        Files.createDirectory(output); // Never overwrite an earlier suite.
        record Job(int producers, BackpressurePolicy policy, Load load, Pass pass) { }
        List<Job> jobs = new ArrayList<>();
        for (int producers : new int[]{1, 4}) for (var policy : BackpressurePolicy.values())
            for (var load : Load.values()) for (var pass : Pass.values()) jobs.add(new Job(producers, policy, load, pass));
        Collections.shuffle(jobs, new Random(20261025));
        int completed = 0;
        for (var job : jobs) {
            String name = job.load() + "-" + job.producers() + "P-" + job.policy() + "-" + job.pass();
            Path csv = output.resolve(name + ".csv");
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
            Process process = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                    BackpressureExperiment.class.getName(), "fork", csv.toString(), Integer.toString(job.producers()),
                    job.policy().name(), job.load().name(), job.pass().name())
                    .redirectErrorStream(true).redirectOutput(output.resolve(name + ".log").toFile()).start();
            try {
                if (!process.waitFor(180, TimeUnit.SECONDS)) throw new IllegalStateException("Fork timeout " + name);
                if (process.exitValue() != 0) throw new IllegalStateException("Fork failed: " + name + "; see log");
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor();
            }
            System.out.printf("Completed %d/%d: %s%n", ++completed, jobs.size(), name);
        }
        Files.writeString(output.resolve("SUCCESS.txt"), "32 sequential JVMs; 5 warmup + 10 measurement trials each; correctness passed.\n");
    }
}
