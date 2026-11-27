package org.mozilla.javascript.typedarrays;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.VarScope;

/** Typed array implementations that support "wait" and "notify" implement this interface. */
public interface WaitSupport {
    Object wait(int index, Object val, Object timeout);

    Object waitAsync(Context cx, VarScope s, int index, Object val, Object timeout);

    /**
     * Wakes up to {@code count} waiters at {@code index}; the buffer must be shared and attached.
     */
    Object notify(int index, int count);

    /** Number of threads currently waiting at {@code index}; intended for tests. */
    int numWaiters(int index);
}
