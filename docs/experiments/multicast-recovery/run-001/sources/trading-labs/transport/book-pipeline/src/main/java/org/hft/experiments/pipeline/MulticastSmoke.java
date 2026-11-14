package org.hft.experiments.pipeline;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.StandardProtocolFamily;
import java.net.StandardSocketOptions;
import java.nio.channels.DatagramChannel;
import java.time.Duration;
import java.util.List;

/** Explicitly selected IPv4 interface; no automatic fallback to a VPN or a different transport. */
public final class MulticastSmoke {
    public static final String GROUP = "239.255.18.1"; // Aeron data=odd, control=next even address.
    public record Probe(String address, String interfaceName, boolean up, boolean multicastFlag,
                        boolean joined, String limitation) {
        public boolean usable() { return up && multicastFlag && joined; }
    }
    private MulticastSmoke() { }

    public static Probe probe(String ipv4) throws Exception {
        InetAddress address = InetAddress.getByName(ipv4);
        if (!(address instanceof Inet4Address)) throw new IllegalArgumentException("IPv4 required");
        var network = NetworkInterface.getByInetAddress(address);
        if (network == null) throw new IllegalArgumentException("Address is not assigned to a local interface");
        boolean up = network.isUp(), multicast = network.supportsMulticast();
        if (!up || !multicast) return new Probe(ipv4, network.getDisplayName(), up, multicast, false,
                "Interface reports no multicast support or is down");
        try (var socket = DatagramChannel.open(StandardProtocolFamily.INET)) {
            socket.setOption(StandardSocketOptions.IP_MULTICAST_IF, network);
            socket.bind(new InetSocketAddress(0));
            var membership = socket.join(InetAddress.getByName(GROUP), network);
            membership.drop();
            return new Probe(ipv4, network.getDisplayName(), true, true, true, null);
        } catch (java.io.IOException | UnsupportedOperationException error) {
            return new Probe(ipv4, network.getDisplayName(), true, true, false, error.toString());
        }
    }

    public static List<Integer> run(Probe probe) throws Exception {
        if (!probe.usable()) throw new IllegalStateException("Multicast unavailable: " + probe);
        String channel = "aeron:udp?endpoint=" + GROUP + ":40182|interface=" + probe.address() + "|ttl=1|reliable=true|fc=min";
        // Each subscriber has its own MediaDriver/socket, client, subscription, decoder and application book.
        var first = new RecoveringBook();
        var second = new RecoveringBook();
        var events = DeterministicFeed.events(1_250); // exactly 10,000 SBE messages
        List<Integer> received = SbeReplaySmoke.deliver(channel, true, events,
                List.of(first::onLive, second::onLive), Duration.ofSeconds(20));
        if (first.view().state() != RecoveringBook.State.SYNCED || second.view().state() != RecoveringBook.State.SYNCED
                || first.view().lastApplied() != events.size() || second.view().lastApplied() != events.size()
                || !first.view().snapshot().equals(second.view().snapshot()))
            throw new IllegalStateException("Multicast applications disagree");
        return received;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || args[0].isBlank()) throw new IllegalArgumentException("Pass the selected interface IPv4 address");
        Probe probe = probe(args[0]);
        System.out.println("Multicast preflight: " + probe);
        if (!probe.usable()) {
            System.out.println("UNAVAILABLE: " + probe.limitation() + "; no multicast smoke claimed");
            return;
        }
        System.out.println("Multicast PASS: subscriber counts=" + run(probe) + ", sequence/full-field validation OK");
    }
}
