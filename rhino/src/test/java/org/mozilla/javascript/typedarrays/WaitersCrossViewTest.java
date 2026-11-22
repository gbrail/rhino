package org.mozilla.javascript.typedarrays;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * Atomics waiters are kept on the buffer, not on a particular view: a waiter registered through one
 * view (typically in another realm) must be wakeable through any other view of the same
 * SharedArrayBuffer. This is what test262 agent-based tests rely on.
 */
public class WaitersCrossViewTest {

    @Test
    public void notifyThroughDifferentViewWakesWaiter() throws Exception {
        var buffer = new NativeArrayBuffer(8, true);
        var viewA = new NativeSharedInt32Array(buffer, 0, 2);
        var viewB = new NativeSharedInt32Array(buffer, 0, 2);

        AtomicReference<Object> result = new AtomicReference<>();
        Thread waiter =
                new Thread(
                        () -> {
                            viewA.atomicStore(1, 1); // check in before waiting
                            result.set(viewA.wait(0, 0, 5000));
                        });
        waiter.start();
        while ((int) viewA.atomicLoad(1) == 0) {
            Thread.onSpinWait();
        }
        // Give the waiter a moment to register itself
        Thread.sleep(50);

        assertEquals(1, viewB.notify(0, 1), "notify through a different view");
        waiter.join(5000);
        assertEquals("ok", result.get());
    }

    @Test
    public void timeoutWithoutNotify() throws Exception {
        var buffer = new NativeArrayBuffer(8, true);
        var viewA = new NativeSharedInt32Array(buffer, 0, 2);

        AtomicReference<Object> result = new AtomicReference<>();
        Thread waiter =
                new Thread(
                        () -> {
                            viewA.atomicStore(1, 1);
                            result.set(viewA.wait(0, 0, 100));
                        });
        waiter.start();
        while ((int) viewA.atomicLoad(1) == 0) {
            Thread.onSpinWait();
        }
        waiter.join(5000);
        assertEquals("timed-out", result.get());
    }
}
