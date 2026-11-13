package org.hft.simulation;

import org.openjdk.jmh.annotations.*;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

@org.openjdk.jmh.annotations.BenchmarkMode(org.openjdk.jmh.annotations.Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 3, jvmArgsAppend = "--add-opens=java.base/jdk.internal.misc=ALL-UNNAMED")
public class TransportHandoffBenchmark {
    @State(Scope.Thread) public static class Channel {
        @Param({"SPSC", "AERON_IPC"}) public String mode;
        TransportHandoff channel;
        @Setup(Level.Trial) public void setup() throws Exception { channel = new TransportHandoff(TransportHandoff.Mode.valueOf(mode), Path.of(System.getProperty("java.io.tmpdir"))); }
        @TearDown(Level.Trial) public void close() throws Exception { channel.close(); }
    }
    @Benchmark public long roundTrip(Channel state) { return state.channel.roundTrip(); }
}
