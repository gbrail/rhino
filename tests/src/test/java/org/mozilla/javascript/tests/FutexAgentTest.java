package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.FileReader;
import java.io.Reader;
import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Kit;
import org.mozilla.javascript.TopLevel;
import org.mozilla.javascript.testutils.TestSource;

/**
 * Agent-based ports of the worker-only tests in testsrc/jstests/harmony/futex.js, driven by the
 * scripts testsrc/jstests/harmony/futex-agents.js (Atomics.wait) and
 * testsrc/jstests/harmony/waitAsync-agents.js (Atomics.waitAsync): futex waits woken through
 * different views of a buffer, waking a limited number of waiters at a time, and the async timeout
 * and not-equal fast paths.
 */
public class FutexAgentTest {

    private static void runAgentScript(Context cx, TopLevel scope, String scriptPath)
            throws Exception {
        // assert.js provides assertEquals and friends to the test script.
        String assertPath = TestSource.resolve("testsrc/assert.js");
        try (Reader reader = new FileReader(assertPath)) {
            cx.evaluateString(scope, Kit.readReader(reader), assertPath, 1, null);
        }
        String path = TestSource.resolve(scriptPath);
        try (Reader reader = new FileReader(path)) {
            Object result = cx.evaluateString(scope, Kit.readReader(reader), path, 1, null);
            assertEquals("success", result);
        }
    }

    private void runAgentTest(String scriptPath) throws Exception {
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            TopLevel scope = cx.initSafeStandardObjects(new TopLevel());
            var host = AsyncAgentHost.install(cx, scope);
            try {
                runAgentScript(cx, scope, scriptPath);
            } finally {
                host.shutdown();
            }
        }
    }

    @Test
    public void futexAgents() throws Exception {
        runAgentTest("testsrc/jstests/harmony/futex-agents.js");
    }

    @Test
    public void waitAsyncAgents() throws Exception {
        runAgentTest("testsrc/jstests/harmony/waitAsync-agents.js");
    }
}
