package org.hft.engine;

import org.hft.orders.ExecutionJournal;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Read-only diagnostics facade. Internal reducer and journal schema stay package-private. */
public final class EngineReplay {
    private EngineReplay() { }
    public record Summary(boolean clean, EngineLifecycle lifecycle, long position, long cash,
                          List<String> unresolved, String checksum, boolean executionJournalConsistent) {
        public Summary { unresolved = List.copyOf(unresolved); }
    }
    public static Summary inspect(Path journal) throws IOException {
        var history = EngineJournal.read(journal);
        var result = EngineJournal.replay(history).result();
        return new Summary(history.clean(), result.lifecycle(), result.accounting().position(), result.accounting().cash(),
                result.unresolved(), result.checksum(), result.orders().equals(ExecutionJournal.replay(result.journal()).view().orders()));
    }
}
