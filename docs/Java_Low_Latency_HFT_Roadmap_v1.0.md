# Java Low-Latency / HFT Engineer — Learning Roadmap

**Baseline:** v1.0  
**Fixed on:** 2026-10-24  
**Primary goal:** Prepare for a Java Low-Latency / HFT Engineer position through JVM/CPU/concurrency fundamentals, Linux and networking, exchange protocols, production architecture, and a final trading engine.  
**Starting point:** Experienced Senior Java/Kotlin backend engineer; skip elementary Java and Spring material unless directly relevant.

## Change control

1. This document is the **baseline**, not a list of optional topics to be improvised at each session.
2. Keep the eight top-level stages and the sequence below unless the learner explicitly approves a change.
3. Small clarifications, necessary prerequisites, experiments and additional submodules are permitted, but must be labelled as *additions* rather than silently replacing the plan.
4. Track completion only from demonstrated work or explicit learner confirmation; do not treat proposed assignments as completed.
5. If a future chat lacks full context, use this file as the source of truth. Ask for the file when needed rather than inventing missing status.
6. Maintain a short progress log with dates and results; increase the roadmap version for material scope/order changes only by agreement.

## Eight-stage structure (fixed sequence)

### Stage 1 — Low-Latency Java Fundamentals (completed, except GC deep dive deferred)
- **LLT-001:** Single-instrument L3 Order Book; `Order`, `Side`, `PriceLevel`, events ADD, EXECUTE, CANCEL_PARTIAL, DELETE, REPLACE; FIFO; unit tests.
- **LLT-002:** JMH, warmup, JIT, throughput vs latency, allocations, pitfalls, baseline measurements.
- **LLT-003:** Memory layout (JOL), object headers/alignment, CPU cache hierarchy and cache lines, false sharing and padding.
- **LLT-004:** Java Memory Model: volatile, happens-before, message passing, Store Buffering, safe publication, VarHandle and release/acquire/fences.
- **LLT-005:** SPSC Ring Buffer; cached sequences; `@Contended`; throughput and latency benchmarking including p50/p99/p99.9, CPU affinity, tail latency and coordinated omission limitations.
- **Note:** Modern GC internals are deliberately postponed to Stage 3.

### Stage 2 — Concurrency & Lock-Free (in progress)
- **LLT-006.1:** CAS vs AtomicLong vs LongAdder under contention — completed.
- **LLT-006.2:** ABA with `AtomicInteger` and `AtomicStampedReference` — completed.
- **LLT-006.3:** ABA in Treiber Stack — completed.
- **LLT-006.4:** Lock-free vs wait-free vs obstruction-free progress guarantees — theoretical explanation delivered; separate quiz/confirmation not recorded.
- **LLT-007:** Bounded MPSC Ring Buffer — current assignment. Multi-producer CAS claim, per-slot release/acquire publication, backpressure, `PENDING` when an earlier slot is reserved but unpublished; deterministic delayed-producer test. Followed by MPSC contention benchmarks.
- **LLT-008:** Linearizability, linearization points, concurrent histories, correctness checking.
- **LLT-009:** Backpressure, bounded queues, overload strategies and trade-offs.
- **LLT-010:** LMAX Disruptor, Agrona and JCTools: design, benchmarking and comparison with own queues.
- **Stage exit:** Reason about memory safety/visibility, ordering, linearizability, progress guarantees and contention; implement and test SPSC/MPSC.

### Stage 3 — Advanced JVM & Performance Engineering
- C1/C2, tiered JIT compilation, inlining, escape analysis, scalar replacement, deoptimization, assembly inspection.
- G1, ZGC and Shenandoah; TLAB, allocation and object life cycles, barriers, safepoints, GC pauses and tails.
- JFR, async-profiler, flame graphs, JITWatch, allocation profiling, JVM configuration trade-offs.
- Direct/off-heap memory, primitive-oriented structures, minimizing allocations along the hot path.
- **Practice:** Implement and profile several market-event processing variants, explain changes through real measurements.

### Stage 4 — Linux, OS & CPU Performance
- Linux scheduling, context switches, interrupts, syscalls, CPU affinity, NUMA, cache topology, page faults, huge pages, hardware counters.
- `perf stat`, `perf record`, `perf c2c`, `taskset`, `numactl`.
- **Practice:** Diagnose latency spikes caused by non-Java factors; compare CPU placement and memory locality.

### Stage 5 — Low-Latency Networking
- TCP/UDP, multicast, packet loss and recovery, NIC, kernel network stack, interrupts, buffers, busy polling, batching and kernel bypass trade-offs.
- Java NIO/Selector, direct ByteBuffer, Netty where relevant, Aeron, SBE/binary encoding.
- **Practice:** Feed data from NIC/socket through decoder into the Order Book; measure latency by segment.

### Stage 6 — Exchange & Trading Systems
- Exchange market microstructure; market data L2/L3, order lifecycle, price-time priority, gap detection and recovery.
- FIX, ITCH, OUCH and venue-specific binary protocols; Order Gateway, execution reports, cancel/replace, pre-trade risk.
- Matching engine fundamentals, basic market making and exchange integration constraints.
- **Practice:** Build realistic market-data and order-entry components with replayable test scenarios.

### Stage 7 — Final Integrated Trading Engine
- Java 21 low-latency trading engine (not Spring REST on the critical path).
- Market-data simulator/feed, binary decoder, previously built L3 Order Book, SPSC/MPSC messaging, simple strategy, risk checks, Order Gateway.
- Deterministic replay, recovery, loss/gap handling, observability and reproducible performance reports.
- **Exit:** Correctness, consistency, latency distributions, allocation profiling and documented trade-offs in one coherent system.

### Stage 8 — HFT Interview & Production Readiness
- Java/JVM/GC/JIT, CPU/memory model, concurrency, low-latency queues, networking, Linux, exchange systems.
- Coding, algorithmic reasoning, debugging/performance scenarios, architecture/system design and interview drills.
- Useful C++ literacy to collaborate across language boundaries, without replacing Java as the main track.

## Course delivery format
- For each new topic: **detailed theory → worked examples → independent practical assignment → code/results review → next topic**.
- Use measurements and formal guarantees to distinguish “observed” from “provably correct.”
- Prefer production-realistic Java 21 code, deterministic concurrency tests, controlled benchmarks, and avoidance of hot-path allocations where appropriate.
- Reuse/integrate the original L3 Order Book in later networking and trading-engine stages.

## Progress log (as of 2026-10-24)
- LLT-001: Order Book + tests completed.
- LLT-002: JMH basics and comparisons completed.
- LLT-003: JOL/layout/cache/false-sharing experiments completed.
- LLT-004.1: Message passing completed (volatile/plain/reordered results).
- LLT-004.2: Store buffering completed (1,000,000 iterations per variant; plain `(0,0)` 153,314; volatile zero).
- LLT-004.3: Safe publication completed (separate volatile: 19,328 inconsistent reads; immutable volatile snapshot: zero).
- LLT-004.4: VarHandle message passing completed; release/acquire and volatile exhibited zero detected errors.
- LLT-005.1: SPSC queue implementation reviewed, functional baseline.
- LLT-005.2: Layout and padding benchmark completed; illustrative medians 109.963 vs 204.987 M msg/s without/with `@Contended`, not considered a proven general speedup.
- LLT-005.3: Latency experiments completed: 120 tests; configurations included distinct cores, SMT siblings and no affinity, high and low load; reported tails and limits.
- LLT-006.1: CAS contention tests completed; LongAdder scales strongly relative to single-location counters in those measurements.
- LLT-006.2: AtomicInteger ABA and AtomicStampedReference version detection completed.
- LLT-006.3: Treiber stack ABA reproduced; stamped version rejected stale CAS.
- LLT-006.4: Theory covered, quiz result not captured.
- **Current focus: LLT-007.1 MPSC Ring Buffer, before implementation/result submission.**

## Resume instruction for a new chat

> Continue my Java Low-Latency / HFT Engineer training using the attached *Java Low-Latency / HFT Engineer — Learning Roadmap v1.0* as the canonical course outline and progress log. Do not silently change the stages or their order. We are currently at **LLT-007.1, MPSC Ring Buffer**. Teach each new topic with detailed theory followed by practice and review. Update progress only when an assignment is demonstrated completed.
