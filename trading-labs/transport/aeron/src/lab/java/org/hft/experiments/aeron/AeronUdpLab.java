package org.hft.experiments.aeron;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/** LLT-016.2 reuses the IPC workers, timing, codec and lifecycle; only offer is exercised. */
public final class AeronUdpLab {
    private AeronUdpLab() { }
    public static void main(String[] args) throws Exception {
        int rate = Integer.parseInt(args[0]), count = Integer.parseInt(args[1]);
        int pub = Integer.parseInt(args[2]), sub = Integer.parseInt(args[3]);
        Path countersFile = Path.of(args[4]);
        for (int i = 0; i < 2; i++) AeronIpcLab.runUdp(config(200_000, 0, pub, sub), 0);
        var r = AeronIpcLab.runUdp(config(count, rate, pub, sub), 0);
        writeCounters(countersFile, r);
        System.out.println("scenario,rate,count,publisher_cpu,subscriber_cpu,received,missing,fragments,max_payload,seconds,throughput_msg_s,p50_ns,p99_ns,p999_ns,max_ns,publisher_cpu_ns,subscriber_cpu_ns,publisher_cpu_pct,subscriber_cpu_pct,publisher_bytes,subscriber_bytes,publisher_B_s,subscriber_B_s,not_connected,back_pressured,admin_action,closed,max_position_exceeded,driver_errors,invalid_packets,nak_sent,nak_received,retransmits_sent,retransmitted_bytes,loss_gap_fills,loss_report_entries,loss_observations,loss_bytes");
        System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d,%d,%.9f,%.3f,%d,%d,%d,%d,%d,%d,%.3f,%.3f,%d,%d,%.3f,%.3f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d%n",
                rate == 0 ? "U2" : "U1", rate, count, pub, sub, r.received, r.applicationMissing, r.fragments,
                r.maxPayloadLength, r.seconds(), count / r.seconds(), r.percentile(.5), r.percentile(.99),
                r.percentile(.999), r.percentile(1), r.publisherCpuNs, r.subscriberCpuNs,
                100.0 * r.publisherCpuNs / r.publisherWallNs, 100.0 * r.subscriberCpuNs / r.subscriberWallNs,
                r.publisherBytes, r.subscriberBytes, r.publisherBytes / r.seconds(), r.subscriberBytes / r.seconds(),
                r.negative[0], r.negative[1], r.negative[2], r.negative[3], r.negative[4],
                r.driverAfter.get("ERRORS"), r.driverDelta.get("INVALID_PACKETS"),
                r.driverDelta.get("NAK_MESSAGES_SENT"), r.driverDelta.get("NAK_MESSAGES_RECEIVED"),
                r.driverDelta.get("RETRANSMITS_SENT"), r.driverDelta.get("RETRANSMITTED_BYTES"),
                r.driverDelta.get("LOSS_GAP_FILLS"), r.lossReportEntries, r.lossObservations, r.lossBytes);
    }
    private static AeronIpcLab.Config config(int count, int rate, int pub, int sub) {
        return new AeronIpcLab.Config(AeronIpcLab.Mode.OFFER, count, rate, pub, sub, false, 60_000);
    }
    static void writeCounters(Path file, AeronIpcLab.Result r) throws IOException {
        StringBuilder csv = new StringBuilder("counter,before,after,delta\n");
        r.driverBefore.forEach((key, before) -> csv.append(key).append(',').append(before).append(',')
                .append(r.driverAfter.get(key)).append(',').append(r.driverDelta.get(key)).append('\n'));
        Files.writeString(file, csv);
    }
}
