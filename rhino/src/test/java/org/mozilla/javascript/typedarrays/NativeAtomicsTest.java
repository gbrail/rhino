package org.mozilla.javascript.typedarrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.TopLevel;
import org.mozilla.javascript.Undefined;

/**
 * Tests for Atomics.wait / Atomics.notify argument handling and Atomics.pause argument validation,
 * driven through the JS engine: an omitted or undefined notify count must wake all waiters rather
 * than none (sec-atomics.notify), the "can block" check must come after argument validation
 * (sec-atomics.wait), and pause must reject non-integral arguments (sec-atomics.pause).
 */
public class NativeAtomicsTest {

    private Context cx;
    private TopLevel scope;

    @BeforeEach
    void setUp() {
        cx = Context.enter();
        cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
        scope = cx.initSafeStandardObjects(new TopLevel());
        eval("var a = new Int32Array(new SharedArrayBuffer(8));");
    }

    @AfterEach
    void tearDown() {
        cx.exit();
    }

    private Object eval(String code) {
        return cx.evaluateString(scope, code, "<test>", 1, null);
    }

    /** A thread waiting on the shared array, plus the holder for its result. */
    private record Waiter(Thread thread, AtomicReference<Object> result) {
        void join() throws InterruptedException {
            thread.join(10_000);
        }
    }

    /**
     * Starts a thread that checks in at {@code a[1]} and then waits on {@code index} for up to
     * {@code timeoutMs}; returns once the check-in has been observed.
     */
    private Waiter startWaiter(int index, long timeoutMs) {
        AtomicReference<Object> result = new AtomicReference<>();
        Thread t =
                new Thread(
                        () -> {
                            try (Context c2 = Context.enter()) {
                                c2.setLanguageVersion(Context.VERSION_ECMASCRIPT);
                                result.set(
                                        c2.evaluateString(
                                                scope,
                                                "a[1] = 1; Atomics.wait(a, "
                                                        + index
                                                        + ", 0, "
                                                        + timeoutMs
                                                        + ")",
                                                "<waiter>",
                                                1,
                                                null));
                            }
                        },
                        "waiter");
        t.start();
        while ((int) eval("a[1]") == 0) {
            Thread.onSpinWait();
        }
        // Give the waiter a moment to register itself.
        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return new Waiter(t, result);
    }

    private static String jsErrorName(RhinoException ex) {
        String details = ex.details();
        int i = details.indexOf(':');
        return i >= 0 ? details.substring(0, i) : details;
    }

    @Test
    void omittedCountWakesAllWaiters() throws Exception {
        var w1 = startWaiter(0, 5000);
        var w2 = startWaiter(0, 5000);
        assertEquals(2, eval("Atomics.notify(a, 0)"));
        w1.join();
        w2.join();
        assertEquals("ok", w1.result().get());
        assertEquals("ok", w2.result().get());
    }

    @Test
    void undefinedCountWakesAllWaiters() throws Exception {
        var w = startWaiter(0, 5000);
        assertEquals(1, eval("Atomics.notify(a, 0, undefined)"));
        w.join();
        assertEquals("ok", w.result().get());
    }

    @Test
    void largeCountWakesAllWaiters() throws Exception {
        // Beyond the Int32 range: ToIntegerOrInfinity, not ToInt32.
        var w = startWaiter(0, 5000);
        assertEquals(1, eval("Atomics.notify(a, 0, 2 ** 40)"));
        w.join();
        assertEquals("ok", w.result().get());
    }

    @Test
    void negativeCountClampsToZero() throws Exception {
        var w = startWaiter(0, 200);
        assertEquals(0, eval("Atomics.notify(a, 0, -1)"));
        w.join();
        assertEquals("timed-out", w.result().get());
    }

    @Test
    void cannotBlockCheckComesAfterValidation() {
        cx.setBlockingAllowed(false);
        // Out-of-range index: RangeError from validation, not the "cannot block" TypeError.
        RhinoException range =
                assertThrows(RhinoException.class, () -> eval("Atomics.wait(a, 4, 0, 0)"));
        assertEquals("RangeError", jsErrorName(range));
        // Valid arguments: only now does the suspend check throw.
        RhinoException type =
                assertThrows(RhinoException.class, () -> eval("Atomics.wait(a, 0, 0, 0)"));
        assertEquals("TypeError", jsErrorName(type));
    }

    @Test
    void pauseRejectsNonIntegralArguments() {
        String[] values = {
            "true",
            "false",
            "null",
            "42.42",
            "-42.42",
            "NaN",
            "Infinity",
            "-Infinity",
            "Symbol('foo')",
            "'bar'",
            "'42'",
            "/baz/",
            "42n",
            "{}",
            "[]",
            "function () {}",
            "{ valueOf() { return 42; } }"
        };
        for (String v : values) {
            RhinoException ex =
                    assertThrows(RhinoException.class, () -> eval("Atomics.pause(" + v + ")"));
            assertEquals("TypeError", jsErrorName(ex), v);
        }
    }

    @Test
    void pauseAcceptsIntegralNumbersAndReturnsUndefined() {
        String[] values = {"", "undefined", "42", "0", "-0", "-1", "Number.MAX_SAFE_INTEGER"};
        for (String v : values) {
            assertEquals(Undefined.instance, eval("Atomics.pause(" + v + ")"));
        }
    }
}
