package org.hft.experiments.aeron;

import io.aeron.driver.MediaDriver;
import io.aeron.driver.reports.LossReportReader;
import io.aeron.driver.reports.LossReportUtil;
import io.aeron.driver.status.SystemCounterDescriptor;
import org.agrona.IoUtil;
import org.agrona.concurrent.UnsafeBuffer;
import java.nio.MappedByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import static io.aeron.driver.status.SystemCounterDescriptor.*;

/** Read outside worker measurement. Only cumulative counters, no version/position gauges. */
final class DriverCounters {
    private static final SystemCounterDescriptor[] SELECTED = {
        BYTES_SENT, BYTES_RECEIVED, NAK_MESSAGES_SENT, NAK_MESSAGES_RECEIVED,
        RETRANSMITS_SENT, RETRANSMITTED_BYTES, LOSS_GAP_FILLS, ERRORS, INVALID_PACKETS,
        SHORT_SENDS, ERROR_FRAMES_SENT, ERROR_FRAMES_RECEIVED, FLOW_CONTROL_UNDER_RUNS,
        FLOW_CONTROL_OVER_RUNS, SENDER_FLOW_CONTROL_LIMITS, UNBLOCKED_PUBLICATIONS,
        UNBLOCKED_COMMANDS, CLIENT_TIMEOUTS, RETRANSMIT_OVERFLOW
    };
    private DriverCounters() { }

    static Map<String, Long> snapshot(MediaDriver.Context context) {
        Map<String, Long> values = new LinkedHashMap<>();
        for (var counter : SELECTED) values.put(counter.name(), context.systemCounters().get(counter).get());
        return values;
    }

    static void finish(MediaDriver driver, AeronIpcLab.Result result) {
        result.driverAfter = snapshot(driver.context());
        result.driverBefore.forEach((key, value) -> result.driverDelta.put(key, result.driverAfter.get(key) - value));
        MappedByteBuffer report = LossReportUtil.mapLossReportReadOnly(driver.aeronDirectoryName());
        try {
            result.lossReportEntries = LossReportReader.read(new UnsafeBuffer(report),
                    (observations, bytesLost, first, last, session, stream, channel, source) -> {
                        result.lossObservations += observations;
                        result.lossBytes += bytesLost;
                    });
        } finally { IoUtil.unmap(report); }
    }
}
