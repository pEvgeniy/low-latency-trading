package org.hft.marketdata.agrona;

import org.agrona.MutableDirectBuffer;
import org.agrona.concurrent.MessageHandler;

/** One instrument, one writer: called only by the service's consumer thread. */
final class LatestQuoteHandler implements MessageHandler {
    private long received;
    private long rejected;
    private long changes;
    private long lastBid;
    private long lastAsk;

    @Override
    public void onMessage(int type, MutableDirectBuffer buffer, int offset, int length) {
        if (type != AgronaQuoteChannel.MESSAGE_TYPE_ID || length != AgronaQuoteChannel.PAYLOAD_BYTES) {
            throw new IllegalStateException("Unexpected quote frame type or length");
        }
        long bid = buffer.getLong(offset, AgronaQuoteChannel.BYTE_ORDER);
        long ask = buffer.getLong(offset + Long.BYTES, AgronaQuoteChannel.BYTE_ORDER);
        received++;
        // Application rule for this example: positive prices and a strictly positive spread.
        if (bid <= 0 || ask <= bid) {
            rejected++;
            return;
        }
        if (bid != lastBid || ask != lastAsk) changes++;
        lastBid = bid;
        lastAsk = ask;
    }

    /** Read only after the consumer has terminated and join established visibility. */
    AgronaQuoteService.Summary summary() {
        return new AgronaQuoteService.Summary(received, rejected, changes, lastBid, lastAsk);
    }
}
