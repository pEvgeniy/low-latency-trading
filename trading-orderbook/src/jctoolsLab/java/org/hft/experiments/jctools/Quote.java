package org.hft.experiments.jctools;

/** Immutable payload: safe to read through retained producer aliases after publication. */
public record Quote(long bid, long ask) { }
