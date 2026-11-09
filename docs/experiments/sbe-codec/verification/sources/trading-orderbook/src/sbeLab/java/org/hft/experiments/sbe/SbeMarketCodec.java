package org.hft.experiments.sbe;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.hft.sbe.generated.v0.MarketEventDecoder;
import org.hft.sbe.generated.v0.MarketEventEncoder;
import org.hft.sbe.generated.v0.MessageHeaderDecoder;
import org.hft.sbe.generated.v0.MessageHeaderEncoder;

/** Strict v0 boundary. Reuse one instance per thread; no flyweight/buffer escapes the callback. */
public final class SbeMarketCodec {
    public static final int HEADER_BYTES = MessageHeaderEncoder.ENCODED_LENGTH;
    public static final int BODY_BYTES = MarketEventEncoder.BLOCK_LENGTH;
    public static final int MESSAGE_BYTES = HEADER_BYTES + BODY_BYTES;
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final MarketEventEncoder encoder = new MarketEventEncoder();
    private final MarketEventDecoder decoder = new MarketEventDecoder();

    @FunctionalInterface
    public interface Consumer {
        void onEvent(long sequence, long timestamp, long orderId, long priceTicks,
                     int quantity, byte eventType, byte side, short reserved);
    }

    public int encode(MutableDirectBuffer buffer, int offset, long sequence, long timestamp,
                      long orderId, long priceTicks, int quantity, byte eventType, byte side, short reserved) {
        validateValues(sequence, timestamp, orderId, priceTicks, quantity, eventType, side, reserved);
        bounds(buffer, offset, MESSAGE_BYTES);
        encoder.wrapAndApplyHeader(buffer, offset, headerEncoder)
                .sequence(sequence).timestamp(timestamp).orderId(orderId).priceTicks(priceTicks)
                .quantity(quantity).eventType(eventType).side(side).reserved(reserved);
        return MESSAGE_BYTES;
    }

    /** Checks only the frame/header, deliberately separate from body decoding and value validation. */
    public void validateHeader(DirectBuffer buffer, int offset, int length) {
        bounds(buffer, offset, length);
        if (length < HEADER_BYTES) throw new IllegalArgumentException("Truncated SBE header");
        headerDecoder.wrap(buffer, offset);
        if (headerDecoder.schemaId() != MarketEventDecoder.SCHEMA_ID
                || headerDecoder.templateId() != MarketEventDecoder.TEMPLATE_ID
                || headerDecoder.version() != MarketEventDecoder.SCHEMA_VERSION
                || headerDecoder.blockLength() != BODY_BYTES || length != MESSAGE_BYTES)
            throw new IllegalArgumentException("Unexpected SBE schema/template/version/block/frame length");
    }

    public void decode(DirectBuffer buffer, int offset, int length, Consumer consumer) {
        if (consumer == null) throw new NullPointerException("consumer");
        validateHeader(buffer, offset, length);
        decoder.wrap(buffer, offset + HEADER_BYTES, headerDecoder.blockLength(), headerDecoder.version());
        long sequence = decoder.sequence(), timestamp = decoder.timestamp();
        long orderId = decoder.orderId(), priceTicks = decoder.priceTicks();
        int quantity = decoder.quantity();
        byte type = decoder.eventType(), side = decoder.side();
        short reserved = decoder.reserved();
        validateValues(sequence, timestamp, orderId, priceTicks, quantity, type, side, reserved);
        consumer.onEvent(sequence, timestamp, orderId, priceTicks, quantity, type, side, reserved);
    }

    private static void validateValues(long sequence, long timestamp, long orderId, long priceTicks,
                                       int quantity, byte eventType, byte side, short reserved) {
        // Generated primitive accessors do not enforce schema min/max or application invariants.
        if (sequence <= 0 || timestamp == Long.MIN_VALUE || orderId <= 0 || priceTicks <= 0 || quantity <= 0
                || eventType != 1 || (side != 1 && side != 2) || reserved != 0)
            throw new IllegalArgumentException("Invalid MarketEvent values");
    }

    private static void bounds(DirectBuffer buffer, int offset, int length) {
        if (buffer == null) throw new NullPointerException("buffer");
        if (offset < 0 || length < 0 || offset > buffer.capacity() - length)
            throw new IllegalArgumentException("SBE frame outside buffer");
    }
}
