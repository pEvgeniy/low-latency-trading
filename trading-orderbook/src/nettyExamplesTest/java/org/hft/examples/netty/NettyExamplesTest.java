package org.hft.examples.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.DatagramPacket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NettyExamplesTest {
    private static final InetSocketAddress ADDRESS = new InetSocketAddress("127.0.0.1", 9003);

    private static ByteBuf body(byte side) {
        var b = PooledByteBufAllocator.DEFAULT.directBuffer(48);
        b.writeZero(3).writeLong(7).writeLong(-100).writeLong(Long.MAX_VALUE)
                .writeLong(Long.MAX_VALUE).writeInt(Integer.MAX_VALUE)
                .writeByte(MarketDataCodec.ADD).writeByte(side).writeShort(0);
        return b.readerIndex(3);
    }

    @Test void handlerDeliversAllPrimitiveFieldsAndReleasesPackets() {
        List<List<Long>> received = new ArrayList<>();
        var channel = new EmbeddedChannel(new UdpReceiver.AddHandler((seq, timestamp, id, price, qty, side) ->
                received.add(List.of(seq, timestamp, id, price, (long) qty, (long) side))));
        try {
            for (byte side : new byte[]{MarketDataCodec.BUY, MarketDataCodec.SELL}) {
                var b = body(side);
                assertFalse(channel.writeInbound(new DatagramPacket(b, ADDRESS)));
                assertEquals(0, b.refCnt());
                assertEquals(List.of(7L, -100L, Long.MAX_VALUE, Long.MAX_VALUE,
                        (long) Integer.MAX_VALUE, (long) side), received.getLast());
            }
            assertTrue(channel.isOpen());
            assertEquals(2, received.size());
        } finally { channel.finishAndReleaseAll(); }
    }

    @Test void invalidInputNeverReachesConsumerAndClosesChannelWithoutLeaking() {
        for (int invalid = 0; invalid < 12; invalid++) {
            var channel = new EmbeddedChannel(new UdpReceiver.AddHandler((s, t, id, p, q, side) ->
                    fail("Invalid input reached consumer")));
            var b = body(MarketDataCodec.BUY);
            switch (invalid) {
                case 0 -> b.writerIndex(3); // empty body
                case 1 -> b.writerIndex(42); // short
                case 2 -> b.writeByte(0); // oversized
                case 3 -> b.writeZero(2048); // larger than receive capacity in the real transport
                case 4 -> b.setLong(3, 0);
                case 5 -> b.setLong(19, -1);
                case 6 -> b.setLong(27, 0);
                case 7 -> b.setInt(35, -1);
                case 8 -> b.setByte(39, 2);
                case 9 -> b.setByte(40, 0);
                case 10 -> b.setByte(40, 3);
                case 11 -> b.setShort(41, 1);
            }
            try {
                channel.writeInbound(new DatagramPacket(b, ADDRESS));
                assertEquals(0, b.refCnt(), "case=" + invalid);
                assertFalse(channel.isOpen(), "case=" + invalid);
            } finally { channel.finishAndReleaseAll(); }
        }
    }

    @Test void consumerFailureAlsoReleasesPacketAndClosesChannel() {
        var channel = new EmbeddedChannel(new UdpReceiver.AddHandler((s, t, id, p, q, side) -> {
            throw new IllegalStateException("consumer failed");
        }));
        var b = body(MarketDataCodec.BUY);
        try {
            channel.writeInbound(new DatagramPacket(b, ADDRESS));
            assertEquals(0, b.refCnt());
            assertFalse(channel.isOpen());
        } finally { channel.finishAndReleaseAll(); }
    }
}
