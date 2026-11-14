package org.hft.experiments.netty;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.socket.DatagramPacket;
import org.hft.experiments.decoding.Event40;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetSocketAddress;
import java.net.StandardProtocolFamily;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NettyUdpReceiverTest {
    static final InetSocketAddress ADDRESS = new InetSocketAddress("127.0.0.1", 12345);

    static ByteBuf message(int seq) {
        ByteBuf b = PooledByteBufAllocator.DEFAULT.directBuffer(48);
        b.writeZero(3); // non-zero readerIndex, unaligned offset
        b.writeLong(seq).writeLong(90).writeLong(Long.MAX_VALUE).writeLong(Long.MAX_VALUE)
                .writeInt(Integer.MAX_VALUE).writeByte(Event40.ADD).writeByte(Event40.SELL).writeShort(0);
        b.readerIndex(3);
        return b;
    }

    @Test
    @Timeout(15)
    void actualTransportTruncationAndEventLoopOwnership() throws Exception {
        var failure = new AtomicReference<Throwable>();
        var delivered = new CountDownLatch(1);
        var callbackThread = new AtomicReference<Thread>();
        var decoder = new DatagramDecoder(1, 100, () -> 100, (s, t, id, p, q, side) -> {
            callbackThread.set(Thread.currentThread());
            delivered.countDown();
        });
        try (var sender = DatagramChannel.open(StandardProtocolFamily.INET)) {
            sender.bind(new InetSocketAddress("127.0.0.1", 0));
            try (var receiver = new NettyUdpReceiver((InetSocketAddress) sender.getLocalAddress(),
                    1 << 20, decoder, failure)) {
                sender.connect(receiver.channel.localAddress());
                for (int length : new int[]{39, 41, 2048}) {
                    assertEquals(length, sender.write(ByteBuffer.allocate(length)));
                }
                var source = message(1);
                try {
                    sender.write(source.nioBuffer());
                } finally {
                    source.release();
                }
                assertTrue(delivered.await(5, TimeUnit.SECONDS));
                // EventLoop barrier: latch fires inside callback before decoder.delivered is incremented.
                receiver.channel.eventLoop().submit(() -> {
                    assertTrue(receiver.channel.eventLoop().inEventLoop(callbackThread.get()));
                    assertEquals(3, decoder.invalid);
                    assertEquals(1, decoder.delivered);
                    assertEquals(0, decoder.missing());
                }).get(5, TimeUnit.SECONDS);
                assertNull(failure.get());
            }
        }
    }

    @Test
    void validatesSequenceAndDeliversPrimitivesWithoutBufferEscape() {
        List<List<Long>> values = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        var decoder = new DatagramDecoder(5, 100, () -> 100,
                (s, t, id, p, q, side) -> values.add(List.of(s, t, id, p, (long) q, (long) side)));
        var channel = new EmbeddedChannel(new NettyDatagramHandler(decoder, failure));
        try {
            for (int seq : new int[]{1, 3, 3, 2, 5}) {
                var b = message(seq);
                assertFalse(channel.writeInbound(new DatagramPacket(b, ADDRESS)));
                assertEquals(0, b.refCnt());
            }
            assertEquals(5, decoder.received);
            assertEquals(4, decoder.delivered);
            assertEquals(1, decoder.duplicates);
            assertEquals(1, decoder.outOfOrder);
            assertEquals(1, decoder.missing()); // missing tail/interior determined against full expected range
            assertEquals(List.of(1L, 90L, Long.MAX_VALUE, Long.MAX_VALUE,
                    (long) Integer.MAX_VALUE, (long) Event40.SELL), values.getFirst());
            assertEquals(List.of(1L, 3L, 2L, 5L), values.stream().map(v -> v.getFirst()).toList());
            assertNull(failure.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void allInvalidFieldsAndLengthsReleaseWithoutChangingSequenceState() {
        var failure = new AtomicReference<Throwable>();
        var decoder = new DatagramDecoder(2, 100, () -> 100, (s, t, id, p, q, side) -> {
        });
        var channel = new EmbeddedChannel(new NettyDatagramHandler(decoder, failure));
        try {
            for (int field = 0; field < 11; field++) {
                var b = message(1);
                switch (field) {
                    case 0 -> b.setLong(3, 0);
                    case 1 -> b.setLong(3, 3);
                    case 2 -> b.setLong(11, 101);
                    case 3 -> b.setLong(11, -1);
                    case 4 -> b.setLong(19, 0);
                    case 5 -> b.setLong(27, -1);
                    case 6 -> b.setInt(35, 0);
                    case 7 -> b.setByte(39, 2);
                    case 8 -> b.setByte(40, 0);
                    case 9 -> b.setShort(41, 1);
                    case 10 -> b.setLong(3, Long.MAX_VALUE);
                }
                channel.writeInbound(new DatagramPacket(b, ADDRESS));
                assertEquals(0, b.refCnt());
            }
            for (int length : new int[]{0, 1, 39, 41, 2048}) {
                var b = PooledByteBufAllocator.DEFAULT.directBuffer(length).writeZero(length);
                channel.writeInbound(new DatagramPacket(b, ADDRESS));
                assertEquals(0, b.refCnt());
            }
            assertEquals(16, decoder.invalid);
            assertEquals(0, decoder.received);
            assertEquals(2, decoder.missing());
            var b = message(1);
            channel.writeInbound(new DatagramPacket(b, ADDRESS));
            assertEquals(0, b.refCnt());
            assertEquals(1, decoder.delivered);
            assertEquals(0, decoder.duplicates);
            assertNull(failure.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void consumerExceptionReleasesPacketAndClosesChannel() {
        var error = new IllegalStateException("consumer failed");
        var failure = new AtomicReference<Throwable>();
        var decoder = new DatagramDecoder(1, 100, () -> 100, (s, t, id, p, q, side) -> {
            throw error;
        });
        var channel = new EmbeddedChannel(new NettyDatagramHandler(decoder, failure));
        var b = message(1);
        try {
            channel.writeInbound(new DatagramPacket(b, ADDRESS));
            assertEquals(0, b.refCnt());
            assertSame(error, failure.get());
            assertFalse(channel.isOpen());
            assertEquals(0, decoder.delivered);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void nioAndNettyDecodeTheSameBytesAndSequencePolicy() {
        List<Long> nio = new ArrayList<>(), netty = new ArrayList<>();
        var a = new DatagramDecoder(4, 100, () -> 100, (s, t, id, p, q, side) -> nio.add(s + id + p + q + side));
        var b = new DatagramDecoder(4, 100, () -> 100, (s, t, id, p, q, side) -> netty.add(s + id + p + q + side));
        for (int seq : new int[]{1, 3, 2, 2, 4}) {
            var source = message(seq);
            try {
                ByteBuffer target = ByteBuffer.allocateDirect(43);
                target.position(3);
                target.put(source.nioBuffer());
                target.flip().position(3);
                a.decode(target);
                b.decode(source);
                assertEquals(3, target.position());
                assertEquals(3, source.readerIndex());
            } finally {
                source.release();
            }
        }
        assertEquals(nio, netty);
        assertEquals(4, a.delivered);
        assertEquals(a.delivered, b.delivered);
        assertEquals(a.outOfOrder, b.outOfOrder);
        assertEquals(a.duplicates, b.duplicates);
        assertEquals(0, a.missing());
    }
}
