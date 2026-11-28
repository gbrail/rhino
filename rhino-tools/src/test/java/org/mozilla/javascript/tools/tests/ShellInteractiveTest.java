package org.mozilla.javascript.tools.tests;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mozilla.javascript.tools.shell.Global;
import org.mozilla.javascript.tools.shell.Main;

/**
 * Tests for the shell's interactive stdin event loop: input is read on a separate thread while the
 * task queue runs on the main thread, so timers can fire while input is still being read, and
 * pending timers drain when stdin reaches EOF.
 *
 * <p>Note: a self-rescheduling timer keeps the shell alive after EOF, matching the pre-TaskQueue
 * shell and standard event-loop semantics. Exiting promptly at EOF would need an explicit policy
 * (e.g. sealing the queue at EOF) rather than cancelling pending tasks, which would also drop
 * one-shot timers scheduled before EOF.
 */
@ResourceLock("shell-main-global")
public class ShellInteractiveTest {
    private Global oldGlobal;

    @BeforeEach
    public void setup() {
        oldGlobal = Main.global;
        Main.global = new Global();
    }

    @AfterEach
    public void teardown() {
        Main.global.cleanup();
        Main.global = oldGlobal;
    }

    @Test
    public void timerFiresDuringInteractiveSession() throws Exception {
        PipedOutputStream inWrite = new PipedOutputStream();
        PipedInputStream inRead = new PipedInputStream(inWrite);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        Main.getGlobal().setIn(inRead);
        Main.getGlobal().setOut(new PrintStream(out));

        Thread execThread =
                new Thread(
                        () -> {
                            Main.exec(new String[0]);
                        },
                        "shell-exec");
        execThread.start();

        inWrite.write(
                "setTimeout(() => print('ASYNC_TIMER_FIRED'), 50);\n"
                        .getBytes(StandardCharsets.UTF_8));
        inWrite.flush();

        // Wait for the timer to execute while the interactive session is open
        long deadline = System.currentTimeMillis() + 3000;
        while (!out.toString().contains("ASYNC_TIMER_FIRED")
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }

        assertTrue(out.toString().contains("ASYNC_TIMER_FIRED"));

        // Close stdin (EOF)
        inWrite.close();
        execThread.join(2000);
        assertFalse(execThread.isAlive());
    }

    /**
     * A timer that is still pending when stdin reaches EOF must fire before the shell exits: the
     * queue drains rather than being cancelled at EOF.
     */
    @Test
    public void oneShotTimerFiresAfterEof() throws Exception {
        PipedOutputStream inWrite = new PipedOutputStream();
        PipedInputStream inRead = new PipedInputStream(inWrite);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        Main.getGlobal().setIn(inRead);
        Main.getGlobal().setOut(new PrintStream(out));

        Thread execThread =
                new Thread(
                        () -> {
                            Main.exec(new String[0]);
                        },
                        "shell-exec-one-shot");
        execThread.start();

        inWrite.write(
                "setTimeout(() => print('AFTER_EOF_TIMER'), 200);\n"
                        .getBytes(StandardCharsets.UTF_8));
        inWrite.flush();

        // Close stdin (EOF) right away, while the timer is still pending.
        inWrite.close();

        // Wait for the timer to fire during the post-EOF drain
        long deadline = System.currentTimeMillis() + 5000;
        while (!out.toString().contains("AFTER_EOF_TIMER")
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(out.toString().contains("AFTER_EOF_TIMER"));

        execThread.join(2000);
        assertFalse(execThread.isAlive());
    }

    @Test
    public void multiLineInteractiveExecution() throws Exception {
        PipedOutputStream inWrite = new PipedOutputStream();
        PipedInputStream inRead = new PipedInputStream(inWrite);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        Main.getGlobal().setIn(inRead);
        Main.getGlobal().setOut(new PrintStream(out));

        Thread execThread =
                new Thread(
                        () -> {
                            Main.exec(new String[0]);
                        },
                        "shell-exec-multiline");
        execThread.start();

        inWrite.write("function multiply(a, b) {\n".getBytes(StandardCharsets.UTF_8));
        inWrite.write("return a * b;\n".getBytes(StandardCharsets.UTF_8));
        inWrite.write("}\n".getBytes(StandardCharsets.UTF_8));
        inWrite.write("multiply(6, 7);\n".getBytes(StandardCharsets.UTF_8));
        inWrite.flush();

        long deadline = System.currentTimeMillis() + 3000;
        while (!out.toString().contains("42") && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(out.toString().contains("42"));

        inWrite.close();
        execThread.join(2000);
        assertFalse(execThread.isAlive());
    }
}
