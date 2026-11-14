package org.hft.benchmarks;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.profile.JavaFlightRecorderProfiler;

/** JMH 1.37 otherwise writes every fork's recording to the same profile.jfr path. */
public final class PreserveJfrFork implements JavaFlightRecorderProfiler.PostProcessor {
    @Override
    public List<File> postProcess(BenchmarkParams params, File recording) {
        Path copy = recording.toPath().resolveSibling("fork-" + ProcessHandle.current().pid() + ".jfr");
        try {
            Files.copy(recording.toPath(), copy);
        } catch (IOException exception) {
            throw new IllegalStateException("cannot preserve fork recording", exception);
        }
        return List.of(copy.toFile());
    }
}
