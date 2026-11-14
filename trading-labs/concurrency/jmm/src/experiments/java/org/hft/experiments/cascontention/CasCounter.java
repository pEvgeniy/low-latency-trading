package org.hft.experiments.cascontention;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

public final class CasCounter implements Counter {
    private static final VarHandle VALUE;
    static {
        try {
            VALUE = MethodHandles.lookup().findVarHandle(CasCounter.class, "value", long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private volatile long value;

    @Override
    public long increment() {
        long failures = 0;
        while (true) {
            long current = (long) VALUE.getVolatile(this);
            if (VALUE.compareAndSet(this, current, current + 1)) {
                return failures;
            }
            failures++;
        }
    }

    @Override
    public long value() {
        return value;
    }
}
