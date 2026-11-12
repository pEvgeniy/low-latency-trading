package org.hft.experiments.pipeline;

import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import org.hft.experiments.orderbook.BookEvent;
import org.hft.experiments.orderbook.Side;
import org.hft.sbe.generated.l3.*;

/** One codec per receiver/sender thread. Generated flyweights never escape. */
public final class L3Codec {
    public static final int FRAME_BYTES = MessageHeaderEncoder.ENCODED_LENGTH + L3EventEncoder.BLOCK_LENGTH;
    public record Event(long sequence, BookEvent change) { }
    private final MessageHeaderEncoder headerEncoder = new MessageHeaderEncoder();
    private final MessageHeaderDecoder headerDecoder = new MessageHeaderDecoder();
    private final L3EventEncoder encoder = new L3EventEncoder();
    private final L3EventDecoder decoder = new L3EventDecoder();

    public void encode(MutableDirectBuffer buffer, int offset, Event event) {
        bounds(buffer, offset, FRAME_BYTES);
        if (event.sequence() <= 0) throw new IllegalArgumentException("Nonpositive sequence");
        long id, newId = 0, price = 0, quantity = 0;
        byte type, side = 0;
        switch (event.change()) {
            case BookEvent.Add e -> {
                id = e.orderId(); price = e.priceTicks(); quantity = e.quantity(); type = 1;
                side = switch (e.side()) { case BUY -> 1; case SELL -> 2; };
            }
            case BookEvent.Execute e -> { id = e.orderId(); quantity = e.quantity(); type = 2; }
            case BookEvent.CancelPartial e -> { id = e.orderId(); quantity = e.quantity(); type = 3; }
            case BookEvent.Delete e -> { id = e.orderId(); type = 4; }
            case BookEvent.Replace e -> {
                id = e.oldId(); newId = e.newId(); price = e.priceTicks(); quantity = e.quantity(); type = 5;
            }
        }
        validate(event.sequence(), id, newId, price, quantity, type, side);
        encoder.wrapAndApplyHeader(buffer, offset, headerEncoder).sequence(event.sequence()).orderId(id)
                .newOrderId(newId).priceTicks(price).quantity(quantity).eventType(type).side(side);
    }

    public Event decode(DirectBuffer buffer, int offset, int length) {
        bounds(buffer, offset, length);
        if (length != FRAME_BYTES) throw new IllegalArgumentException("Unexpected L3 frame length");
        headerDecoder.wrap(buffer, offset);
        if (headerDecoder.schemaId() != L3EventDecoder.SCHEMA_ID
                || headerDecoder.templateId() != L3EventDecoder.TEMPLATE_ID
                || headerDecoder.version() != L3EventDecoder.SCHEMA_VERSION
                || headerDecoder.blockLength() != L3EventDecoder.BLOCK_LENGTH)
            throw new IllegalArgumentException("Unexpected L3 schema/template/version/block length");
        decoder.wrap(buffer, offset + MessageHeaderDecoder.ENCODED_LENGTH,
                headerDecoder.blockLength(), headerDecoder.version());
        long sequence = decoder.sequence(), id = decoder.orderId(), newId = decoder.newOrderId();
        long price = decoder.priceTicks(), quantity = decoder.quantity();
        byte type = decoder.eventType(), side = decoder.side();
        validate(sequence, id, newId, price, quantity, type, side);
        BookEvent change = switch (type) {
            case 1 -> new BookEvent.Add(id, side == 1 ? Side.BUY : Side.SELL, price, quantity);
            case 2 -> new BookEvent.Execute(id, quantity);
            case 3 -> new BookEvent.CancelPartial(id, quantity);
            case 4 -> new BookEvent.Delete(id);
            case 5 -> new BookEvent.Replace(id, newId, price, quantity);
            default -> throw new AssertionError();
        };
        return new Event(sequence, change);
    }

    private static void validate(long sequence, long id, long newId, long price, long quantity, byte type, byte side) {
        if (sequence <= 0 || id <= 0) throw new IllegalArgumentException("Invalid sequence/order ID");
        boolean valid = switch (type) {
            case 1 -> newId == 0 && price > 0 && quantity > 0 && (side == 1 || side == 2);
            case 2, 3 -> newId == 0 && price == 0 && quantity > 0 && side == 0;
            case 4 -> newId == 0 && price == 0 && quantity == 0 && side == 0;
            case 5 -> newId > 0 && newId != id && price > 0 && quantity > 0 && side == 0;
            default -> false;
        };
        if (!valid) throw new IllegalArgumentException("Invalid L3 event fields");
    }

    private static void bounds(DirectBuffer buffer, int offset, int length) {
        if (buffer == null) throw new NullPointerException("buffer");
        if (offset < 0 || length < 0 || offset > buffer.capacity() - length)
            throw new IllegalArgumentException("Frame outside buffer");
    }
}
