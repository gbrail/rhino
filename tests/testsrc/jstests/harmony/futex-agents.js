// Agent-based port of the commented-out "WORKER ONLY TESTS" in
// testsrc/jstests/harmony/futex.js. Where the original used Workers and
// V8's %AtomicsNumWaitersForTesting intrinsic, this uses the $262.agent
// host and its numWaiters method (test-only). assert.js is evaluated into
// this scope by the driver before this script runs.

// Safety net for the spin loops below; not a correctness assumption -- a
// healthy agent registers its wait within milliseconds.
const SLOW_LIMIT = 30000;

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

// Start an agent that waits on waitIndex of a view at viewOffset into the
// broadcast buffer, with the given timeout, and reports the wait's result.
function startWaitingAgent(viewOffset, waitIndex, timeout) {
  $262.agent.start(`
    $262.agent.receiveBroadcast(function(sab) {
      const i32a = new Int32Array(sab, ${viewOffset});
      $262.agent.report(Atomics.wait(i32a, ${waitIndex}, 0, ${timeout}));
      $262.agent.leaving();
    });
  `);
}

// A wait with an infinite timeout (undefined, NaN, or Infinity) is woken by
// a notify, including through different views of the same location.
function TestWaitWithTimeout(notify, timeout) {
  const sab = new SharedArrayBuffer(Int32Array.BYTES_PER_ELEMENT * 4);

  // The agent and the parent use the same view shape.
  const i32a = new Int32Array(sab);
  startWaitingAgent(0, 0, timeout);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a, 0) === 1,
            "agent did not start waiting (same view, timeout " + timeout + ")");
  assertEquals(1, notify(i32a, 0, 1), "notify woke the waiting agent (same view)");
  waitForReports(1, "ok");

  // The agent and the parent use different view objects at the same offset.
  const i32a2 = new Int32Array(sab, 8);
  startWaitingAgent(8, 0, timeout);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a2, 0) === 1,
            "agent did not start waiting (same offset, timeout " + timeout + ")");
  assertEquals(1, notify(i32a2, 0, 1), "notify woke the waiting agent (same offset)");
  waitForReports(1, "ok");

  // The index and buffer views are different, but the real address is the
  // same (byte 8).
  const i32a3 = new Int32Array(sab, 4);
  startWaitingAgent(8, 0, timeout);
  $262.agent.broadcast(sab);
  waitUntil(() => $262.agent.numWaiters(i32a3, 1) === 1,
            "agent did not start waiting (different views, timeout " + timeout + ")");
  assertEquals(1, notify(i32a3, 1, 1), "notify woke the waiting agent (different views)");
  waitForReports(1, "ok");
}

TestWaitWithTimeout(Atomics.notify, undefined);
TestWaitWithTimeout(Atomics.notify, NaN);
TestWaitWithTimeout(Atomics.notify, Infinity);

// notify(ta, index, 3) wakes exactly three of four waiters; the fourth keeps
// waiting until a subsequent notify.
function TestWakeMulti(notify) {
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
        const result = Atomics.wait(i32a, 4, 0);
        Atomics.store(i32a, ${id}, 1);
        $262.agent.report(result);
        $262.agent.leaving();
      });
    `);
  }
  $262.agent.broadcast(sab);

  // Wait until all agents are waiting on the futex.
  waitUntil(() => $262.agent.numWaiters(i32a, 4) === 4, "all agents did not start waiting");

  // Wake up three agents.
  assertEquals(3, notify(i32a, 4, 3), "notify woke three of the four agents");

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
  assertEquals(1, notify(i32a, 4, 1), "notify woke the last agent");
  waitUntil(() => Atomics.load(i32a, waitingId) === 1, "the last agent did not wake");
  assertEquals(1, Atomics.compareExchange(i32a, waitingId, 1, 2), "reaped the last agent");
  waitForReports(1, "ok");

  assertEquals(0, $262.agent.numWaiters(i32a, 4), "no agents are waiting");
}

TestWakeMulti(Atomics.notify);

'success';
