package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.TopLevel;

public class Test262AgentTest {

    private static Test262SuiteTest.AgentHost installAgentHost(Context cx, TopLevel scope) {
        var d262 = Test262SuiteTest.$262.install(scope, Test262SuiteTest.$262.init(cx, scope));
        var host = new Test262SuiteTest.AgentHost(scope);
        d262.agent = host;
        return host;
    }

    @Test
    public void agentReportsToParent() {
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            TopLevel scope = cx.initSafeStandardObjects(new TopLevel());
            var host = installAgentHost(cx, scope);
            try {
                Object result =
                        cx.evaluateString(
                                scope,
                                """
                                $262.agent.start(`$262.agent.report("hello"); $262.agent.leaving();`);
                                // Poll like atomicsHelper.js' getReport wrapper does
                                let r = null;
                                for (let i = 0; i < 5000 && (r = $262.agent.getReport()) === null; i++) {
                                    $262.agent.sleep(1);
                                }
                                r;
                                """,
                                "test",
                                1,
                                null);
                assertEquals("hello", result);
            } finally {
                host.shutdown();
            }
        }
    }

    @Test
    public void crossRealmWaitIsWakeableThroughAnotherView() {
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            TopLevel scope = cx.initSafeStandardObjects(new TopLevel());
            var host = installAgentHost(cx, scope);
            try {
                Object result =
                        cx.evaluateString(
                                scope,
                                """
                                const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT * 2);
                                $262.agent.start(`
                                  $262.agent.receiveBroadcast(function(sab) {
                                    const i32a = new Int32Array(sab);
                                    Atomics.add(i32a, 1, 1);
                                    $262.agent.report("waiting");
                                    $262.agent.report(Atomics.wait(i32a, 0, 0, 5000));
                                    $262.agent.leaving();
                                  });
                                `);
                                const i32a = new Int32Array(sab);
                                $262.agent.broadcast(sab);
                                while (Atomics.load(i32a, 1) !== 1) { /* spin until check-in */ }
                                let guard = 0;
                                while ($262.agent.getReport() !== "waiting" && ++guard < 5000) {
                                    $262.agent.sleep(1);
                                }
                                $262.agent.sleep(50); // let the agent register its waiter
                                const woken = Atomics.notify(i32a, 0, 1);
                                const outcome = $262.agent.getReport();
                                `${woken}:${outcome}`;
                                """,
                                "test",
                                1,
                                null);
                assertEquals("1:ok", result);
            } finally {
                host.shutdown();
            }
        }
    }
}
