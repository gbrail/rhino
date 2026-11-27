// Agent-based tests for Atomics.waitAsync, the async futex. Mirrors
// futex-agents.js (itself a port of the worker-only tests in
// testsrc/jstests/harmony/futex.js): waiters are woken across different views of a
// shared buffer, a limited number of waiters is woken at a time, and the timeout and
// not-equal fast paths are verified. assert.js is evaluated into this scope by the
// driver before this script runs.

const SLOW_LIMIT = 30000;
// The parent wakes every waiter waited on with this timeout before it elapses; if it
// fires, the test fails with "timed-out" instead of "ok".
const WAIT_TIMEOUT = 10000;
// This one must elapse: the agent is deliberately never woken.
const SHORT_TIMEOUT = 200;

function waitUntil(check, what) {
  const deadline = $262.agent.monotonicNow() + SLOW_LIMIT;
  while (!check()) {
    if ($262.agent.monotonicNow() > deadline) {
      throw new Error(what + " (deadline exceeded)");
    }
    $262.agent.sleep(1);
  }
}

function waitForReports(n, expected) {
  const deadline = $262.agent.monotonicNow() + SLOW_LIMIT;
  for (let i = 0; i < n; i++) {
    let r;
    while ((r = $262.agent.getReport()) === null) {
      if ($262.agent.monotonicNow() > deadline) {
        throw new Error("timed out waiting for agent report " + (i + 1) + " of " + n);
      }
      $262.agent.sleep(1);
    }
    assertEquals(expected, r, "agent report " + (i + 1) + " of " + n);
  }
}

// Start an agent that performs waitAsync at waitIndex of a view at viewOffset into
// the broadcast buffer, expecting the current value to be `value`. The agent
// reports the outcome ("ok", "timed-out", "not-equal", or a result-shape problem)
// and keeps its task queue running until the promise settles.
function startWaitingAgent(viewOffset, waitIndex, timeout, value) {
  $262.agent.start(`
    $262.agent.receiveBroadcast(function(sab) {
      const i32a = new Int32Array(sab, ${viewOffset});
      const result = Atomics.waitAsync(i32a, ${waitIndex}, ${value}, ${timeout});
      if (result.async) {
        if (typeof result.value.then !== "function") {
          $262.agent.report("async-result-is-not-a-promise");
        } else {
          result.value.then(r => $262.agent.report(r));
        }
      } else {
        $262.agent.report(result.value);
      }
      $262.agent.runTaskQueue();
      $262.agent.leaving();
    });
  `);
}

// A waitAsync waiter is woken by a notify, including through different views of
// the same location.
function TestWaitAsyncAcrossViews() {
  const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT * 4);

  // The agent and the parent use the same view shape.
  const i32a = new Int32Array(sab);
  startWaitingAgent(0, 0, WAIT_TIMEOUT, 0);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a, 0) === 1,
            "agent did not start waiting (same view)");
  assertEquals(1, Atomics.notify(i32a, 0, 1), "notify woke the waiting agent (same view)");
  waitForReports(1, "ok");

  // The agent and the parent use different view objects at the same offset.
  const i32a2 = new Int32Array(sab, 8);
  startWaitingAgent(8, 0, WAIT_TIMEOUT, 0);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a2, 0) === 1,
            "agent did not start waiting (same offset)");
  assertEquals(1, Atomics.notify(i32a2, 0, 1), "notify woke the waiting agent (same offset)");
  waitForReports(1, "ok");

  // The index and buffer views are different, but the real address is the same
  // (byte 8).
  const i32a3 = new Int32Array(sab, 4);
  startWaitingAgent(8, 0, WAIT_TIMEOUT, 0);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a3, 1) === 1,
            "agent did not start waiting (different views)");
  assertEquals(1, Atomics.notify(i32a3, 1, 1), "notify woke the waiting agent (different views)");
  waitForReports(1, "ok");
}

// A waitAsync waiter that is never woken times out, and its wait record is
// cleaned up.
function TestWaitAsyncTimeout() {
  const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT);
  const i32a = new Int32Array(sab);
  startWaitingAgent(0, 0, SHORT_TIMEOUT, 0);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a, 0) === 1,
            "agent did not start waiting (timeout)");
  waitForReports(1, "timed-out");
  assertEquals(0, $262.agent.numWaiters(i32a, 0), "waiter was removed on timeout");
}

// When the current value is not the expected one, waitAsync takes the not-equal
// fast path: no promise, no waiter.
function TestWaitAsyncNotEqual() {
  const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT);
  const i32a = new Int32Array(sab);
  Atomics.store(i32a, 0, 1);
  startWaitingAgent(0, 0, WAIT_TIMEOUT, 0);
  $262.agent.broadcast(sab);
  waitForReports(1, "not-equal");
  assertEquals(0, $262.agent.numWaiters(i32a, 0), "no waiter was registered");
}

// notify(ta, index, 3) wakes exactly three of four waitAsync waiters; the fourth
// keeps waiting until a subsequent notify.
function TestWakeMultiAsync() {
  const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT * 5);
  const i32a = new Int32Array(sab);

  // SAB values:
  // i32a[id], where id in range [0, 3]:
  //   0 => agent |id| is still waiting on the futex
  //   1 => agent |id| is not waiting on the futex, but has not been reaped
  //        by the parent thread.
  //   2 => agent |id| has been reaped.
  //
  // i32a[4]:
  //   always 0. Each agent is waiting on this index.
  for (let id = 0; id < 4; id++) {
    $262.agent.start(`
      $262.agent.receiveBroadcast(function(sab) {
        const i32a = new Int32Array(sab);
        const result = Atomics.waitAsync(i32a, 4, 0, ${WAIT_TIMEOUT});
        if (!result.async || typeof result.value.then !== "function") {
          $262.agent.report("async-result-is-not-a-promise");
        } else {
          result.value.then(r => {
            Atomics.store(i32a, ${id}, 1);
            $262.agent.report(r);
          });
        }
        $262.agent.runTaskQueue();
        $262.agent.leaving();
      });
    `);
  }
  $262.agent.broadcast(sab);

  // Wait until all agents are waiting on the futex.
  waitUntil(() => $262.agent.numWaiters(i32a, 4) === 4, "all agents did not start waiting");

  // Wake up three agents.
  assertEquals(3, Atomics.notify(i32a, 4, 3), "notify woke three of the four agents");

  let wokenCount = 0;
  let waitingId = 0 + 1 + 2 + 3;
  while (wokenCount < 3) {
    for (let id = 0; id < 4; id++) {
      // Look for agents that have not yet been reaped. Set i32a[id] to 2
      // when they've been processed so we don't look at them again.
      if (Atomics.compareExchange(i32a, id, 1, 2) === 1) {
        waitingId -= id;
        wokenCount++;
      }
    }
  }

  assertEquals(3, wokenCount, "three agents were woken");
  assertEquals(0, Atomics.load(i32a, waitingId), "the remaining agent is still waiting");
  assertEquals(1, $262.agent.numWaiters(i32a, 4), "one agent is still waiting");
  waitForReports(3, "ok");

  // Finally wake the last waiter.
  assertEquals(1, Atomics.notify(i32a, 4, 1), "notify woke the last agent");
  waitUntil(() => Atomics.load(i32a, waitingId) === 1, "the last agent did not wake");
  assertEquals(1, Atomics.compareExchange(i32a, waitingId, 1, 2), "reaped the last agent");
  waitForReports(1, "ok");

  assertEquals(0, $262.agent.numWaiters(i32a, 4), "no agents are waiting");
}

TestWaitAsyncAcrossViews();
TestWaitAsyncTimeout();
TestWaitAsyncNotEqual();
TestWakeMultiAsync();

'success';
