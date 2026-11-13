package org.hft.simulation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.PriorityQueue;

/**
 * Single-owner logical nanoseconds. Queue admission is atomic; overflow aborts the run, never drops.
 */
public final class SimulationScheduler<T> {
    public record Event<T>(long time, long sequence, String type, String correlation, T payload) {
    }

    public record Snapshot<T>(long now, long processed, long nextSequence, List<Event<T>> queued) {
    }

    private final PriorityQueue<Event<T>> queue = new PriorityQueue<>(
            Comparator.<Event<T>>comparingLong(Event::time).thenComparingLong(Event::sequence)
    );
    private final int capacity;
    private final long eventLimit;
    private long now, sequence, processed;

    public SimulationScheduler(int capacity, long eventLimit) {
        this(capacity, eventLimit, 0, 0);
    }

    // Explicit initial counters make overflow boundaries testable without reflection.
    SimulationScheduler(int capacity, long eventLimit, long now, long sequence) {
        if (capacity <= 0 || eventLimit <= 0 || now < 0 || sequence < 0)
            throw new IllegalArgumentException("scheduler limits");
        this.capacity = capacity;
        this.eventLimit = eventLimit;
        this.now = now;
        this.sequence = sequence;
    }

    public void schedule(T payload, String type, String correlation, long time) {
        Objects.requireNonNull(payload);
        Objects.requireNonNull(type);
        Objects.requireNonNull(correlation);
        if (time < now)
            throw new IllegalArgumentException("past event: now=" + now + " time=" + time + " " + type + "/" + correlation);
        if (queue.size() == capacity)
            throw failure("queue capacity " + capacity + " admitting " + type + "/" + correlation);
        long next = Math.incrementExact(sequence);
        queue.add(new Event<>(time, sequence, type, correlation, payload));
        sequence = next;
    }

    public Event<T> next() {
        if (queue.isEmpty()) throw new NoSuchElementException("empty scheduler");
        if (processed == eventLimit) throw failure("event limit " + eventLimit);
        var event = queue.remove();
        now = event.time();
        processed = Math.incrementExact(processed);
        return event;
    }

    public void advanceTo(long time) {
        if (time < now || (!queue.isEmpty() && queue.peek().time() < time))
            throw new IllegalArgumentException("advance would skip event or reverse time");
        now = time;
    }

    public long after(long delay) {
        if (delay < 0) throw new IllegalArgumentException("negative delay");
        return Math.addExact(now, delay);
    }

    public boolean hasNext() {
        return !queue.isEmpty();
    }

    public long now() {
        return now;
    }

    public long processed() {
        return processed;
    }

    public int size() {
        return queue.size();
    }

    /**
     * Bounded drain supports inspecting an intentional delivery boundary.
     */
    public int drain(int max, java.util.function.Consumer<Event<T>> sink) {
        if (max < 0) throw new IllegalArgumentException("drain bound");
        int count = 0;
        while (count < max && hasNext()) {
            sink.accept(next());
            count++;
        }
        return count;
    }

    public Snapshot<T> snapshot() {
        var sorted = new ArrayList<>(queue);
        sorted.sort(queue.comparator());
        return new Snapshot<>(now, processed, sequence, List.copyOf(sorted));
    }

    private IllegalStateException failure(String reason) {
        return new IllegalStateException(reason + "; now=" + now + " processed=" + processed + " queued=" + queue.size() + " head=" + queue.peek());
    }
}
