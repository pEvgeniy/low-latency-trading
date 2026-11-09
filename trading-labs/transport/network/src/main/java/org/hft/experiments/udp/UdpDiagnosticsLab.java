package org.hft.experiments.udp;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** External wrapper controls warmup placement and measurement snapshots outside the hot path. */
public final class UdpDiagnosticsLab {
    private UdpDiagnosticsLab() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 4)
            throw new IllegalArgumentException("Usage: <rcvbuf bytes> <rate or 0> <count> [BLOCKING|SELECTOR|SPIN]");
        UdpMarketDataLab.WaitMode mode = args.length == 4 ? UdpMarketDataLab.WaitMode.valueOf(args[3]) : null;
        int buffer = Integer.parseInt(args[0]), rate = Integer.parseInt(args[1]), count = Integer.parseInt(args[2]);
        if (buffer <= 0 || rate < 0 || count < 50_001 || count > 1_000_000)
            throw new IllegalArgumentException("invalid configuration");
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        UdpMarketDataLab.Result result = null;
        for (String stage : new String[]{"W1", "W2", "M"}) {
            boolean measurement = stage.equals("M");
            var observer = new UdpMarketDataLab.RunObserver() {
                @Override public void beforeTraffic(int port, int actualReceive, int actualSend) throws Exception {
                    System.out.printf("READY %s %d %d %d%n", stage, port, actualReceive, actualSend);
                    System.out.flush();
                    if (!"GO".equals(input.readLine())) throw new IllegalStateException("expected GO");
                }

                @Override public void afterTraffic() throws Exception {
                    if (mode == null) done();
                }

                @Override public void beforeReceiverClose() throws Exception {
                    done();
                }

                private void done() throws Exception {
                    System.out.println("DONE " + stage);
                    System.out.flush();
                    if (!"ACK".equals(input.readLine())) throw new IllegalStateException("expected ACK");
                }
            };
            // Same warmup as LLT-013.1: 2x20K paced or 2x100K unpaced; warmup drain100ms.
            result = UdpMarketDataLab.run(measurement ? count : rate == 0 ? 100_000 : 20_000,
                    rate, 0, measurement ? 300 : 100, buffer, observer, mode);
        }
        UdpMarketDataLab.printResult("diagnostics", count, result, mode);
    }
}
