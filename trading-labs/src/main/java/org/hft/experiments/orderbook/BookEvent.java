package org.hft.experiments.orderbook;

/** External feed facts for the educational model, validated when applied to a book. */
public sealed interface BookEvent {
    record Add(long orderId, Side side, long priceTicks, long quantity) implements BookEvent {}
    record Execute(long orderId, long quantity) implements BookEvent {}
    record CancelPartial(long orderId, long quantity) implements BookEvent {}
    record Delete(long orderId) implements BookEvent {}
    record Replace(long oldId, long newId, long priceTicks, long quantity) implements BookEvent {}
}
