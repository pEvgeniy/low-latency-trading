package org.hft.experiments.treiber;

/** Package-private scheduling hook, called by the actual pop retry loop. */
interface PopProbe {
    PopProbe NONE = (head, next, stamp) -> { };
    void beforeCas(Node head, Node next, int stamp);
    default void afterCas(boolean succeeded) { }
}
