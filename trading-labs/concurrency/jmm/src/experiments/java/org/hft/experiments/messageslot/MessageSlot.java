package org.hft.experiments.messageslot;

/** Reused payload; synchronization is supplied by the experiment's VarHandle accesses. */
public class MessageSlot {
    long bid;
    long ask;
    long published;
    long consumed;
}
