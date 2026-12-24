package io.github.solarbiscuit.aegis.deflate;

import java.util.concurrent.atomic.LongAdder;

/**
 * Counts the contexts of this process, on every backend. {@link #live()} that keeps growing means that somebody forgets
 * to close them.
 */
public final class NativeCounters {
    private static final LongAdder CREATED = new LongAdder();
    private static final LongAdder CLOSED = new LongAdder();

    private NativeCounters() {
    }

    /**
     * Contexts created so far.
     *
     * @return the count
     */
    public static long created() {
        return CREATED.sum();
    }

    /**
     * Contexts closed so far.
     *
     * @return the count
     */
    public static long closed() {
        return CLOSED.sum();
    }

    /**
     * Contexts that are open now.
     *
     * @return the count; never negative
     */
    public static long live() {
        long closed = closed(); // first, so that a context created and closed in between cannot make this negative
        return created() - closed;
    }

    static void countCreated() {
        CREATED.increment();
    }

    static void countClosed() {
        CLOSED.increment();
    }
}
