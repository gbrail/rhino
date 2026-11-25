/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mozilla.javascript.drivers.TestUtils.JS_FILE_FILTER;
import static org.mozilla.javascript.drivers.TestUtils.recursiveListFilesHelper;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Queue;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mozilla.javascript.Callable;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Context.EvaluationMethod;
import org.mozilla.javascript.EvaluatorException;
import org.mozilla.javascript.Kit;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScopeObject;
import org.mozilla.javascript.Script;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.SymbolKey;
import org.mozilla.javascript.TopLevel;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.VarScope;
import org.mozilla.javascript.debug.DebugFrame;
import org.mozilla.javascript.debug.DebuggableScript;
import org.mozilla.javascript.debug.Debugger;
import org.mozilla.javascript.drivers.TestUtils;
import org.mozilla.javascript.testutils.Sharding;
import org.mozilla.javascript.testutils.TestSource;
import org.mozilla.javascript.tools.SourceReader;
import org.mozilla.javascript.tools.shell.ShellContextFactory;
import org.mozilla.javascript.typedarrays.NativeArrayBuffer;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;

@Execution(ExecutionMode.CONCURRENT)
public class Test262SuiteTest {

    /**
     * The test source code must not be modified in any way, and the test must be executed just once
     * (in non-strict mode, only).
     */
    private static final String FLAG_RAW = "raw";

    /** The test must be executed just once--in strict mode, only. */
    private static final String FLAG_ONLY_STRICT = "onlyStrict";

    /** The test must be executed just once--in non-strict mode, only. */
    private static final String FLAG_NO_STRICT = "noStrict";

    /** The main agent must not be able to block while executing the test */
    private static final String CAN_BLOCK_FALSE = "CanBlockIsFalse";

    private static final File testDir;
    private static final String testHarnessDir;
    private static final String testProperties;

    // Harness files that Rhino cannot load as-is, mapped to local copies it can.
    // Keys are the names used in a test's "includes" metadata.
    static final Map<String, String> HARNESS_OVERRIDES =
            Map.of(
                    "atomicsHelper.js",
                    TestSource.resolve("testsrc/test262-harness-overrides/atomicsHelper.js"));

    private static final boolean normalEnabled;
    private static final boolean debugEnabled;

    private static final boolean updateTest262Properties;
    private static final boolean validateTest262Properties;
    private static final boolean rollUpEnabled;
    private static final boolean statsEnabled;
    private static final boolean includeUnsupported;

    static final Map<String, Script> HARNESS_SCRIPT_CACHE = new ConcurrentHashMap<>();
    static final Map<Test262Case, TestResultTracker> RESULT_TRACKERS = new LinkedHashMap<>();

    static ShellContextFactory CTX_FACTORY =
            new ShellContextFactory() {
                protected boolean hasFeature(Context cx, int featureIndex) {
                    if (Context.FEATURE_INTL_402 == featureIndex) {
                        return true;
                    }

                    return super.hasFeature(cx, featureIndex);
                }
            };

    static final Set<String> UNSUPPORTED_FEATURES =
            new HashSet<>(
                    Arrays.asList(
                            "IsHTMLDDA",
                            "async-functions",
                            "async-iteration",
                            "class",
                            "class-fields-private",
                            "class-fields-public",
                            "tail-call-optimization",
                            "Temporal",
                            "upsert",
                            "u180e"));

    static {
        // For portability on all platforms, find the location of the test262 tree
        // by starting with a well-known file and walking from there.
        testHarnessDir = TestSource.resolveDirectory("test262/harness/assert.js");
        var testBase = Path.of(testHarnessDir).getParent();
        testDir = Path.of(testBase.toString(), "test").toFile();

        String propFile = System.getProperty("test262properties");
        testProperties =
                propFile != null && !propFile.equals("")
                        ? propFile
                        : TestSource.resolve("testsrc/test262.properties");

        String updateProps = System.getProperty("updateTest262properties");
        boolean debug = System.getProperty("runTest262Debug") != null;
        boolean normal = System.getProperty("runTest262NonDebug") != null ? true : !debug;
        validateTest262Properties = System.getProperty("validateTest262properties") != null;

        if (updateProps != null) {
            updateTest262Properties = true;
            debugEnabled = true;
            normalEnabled = true;

            switch (updateProps) {
                case "all":
                    rollUpEnabled = statsEnabled = includeUnsupported = true;
                    break;
                case "none":
                    rollUpEnabled = statsEnabled = includeUnsupported = false;
                    break;
                default:
                    rollUpEnabled = updateProps.isEmpty() || updateProps.indexOf("rollup") != -1;
                    statsEnabled = updateProps.isEmpty() || updateProps.indexOf("stats") != -1;
                    includeUnsupported =
                            updateProps.isEmpty() || updateProps.indexOf("unsupported") != -1;
            }
        } else {
            updateTest262Properties = rollUpEnabled = statsEnabled = includeUnsupported = false;
            normalEnabled = normal;
            debugEnabled = debug;
        }
    }

    @BeforeAll
    public static void setUpClass() {
        CTX_FACTORY.setLanguageVersion(Context.VERSION_ES6);
        TestUtils.setGlobalContextFactory(CTX_FACTORY);
    }

    @AfterAll
    public static void tearDownClass() {
        TestUtils.setGlobalContextFactory(null);

        List<String> unexpectedlyPassing = getUnexpectedlyPassingTests();
        if (!unexpectedlyPassing.isEmpty()) {
            if (validateTest262Properties) {
                fail(
                        "The following tests are marked as failing in the properties file"
                                + " but now pass:\n"
                                + String.join("\n", unexpectedlyPassing));
            } else {
                for (String file : unexpectedlyPassing) {
                    System.out.println("Test is marked as failing but it does not: " + file);
                }
            }
        }

        if (updateTest262Properties) {
            // Regenerate .properties file
            Test262SuitePropertiesBuilder builder =
                    new Test262SuitePropertiesBuilder(testDir.toPath());
            for (Entry<Test262Case, TestResultTracker> entry : RESULT_TRACKERS.entrySet()) {
                builder.addTest(entry.getKey(), entry.getValue());
            }
            try (BufferedWriter writer = new BufferedWriter(new FileWriter(testProperties))) {
                builder.write(writer, statsEnabled, rollUpEnabled);
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    /** Return the files marked as failing in the properties file whose tests now pass. */
    static List<String> getUnexpectedlyPassingTests() {
        List<String> ret = new ArrayList<>();
        for (Entry<Test262Case, TestResultTracker> entry : RESULT_TRACKERS.entrySet()) {
            if (!entry.getKey().file.isFile()) {
                continue;
            }
            TestResultTracker tt = entry.getValue();
            if (tt.expectedFailure && tt.expectationsMet()) {
                ret.add(entry.getKey().file.toString());
            }
        }
        return ret;
    }

    /*
     * Regex breakdown:
     * Group 1:
     * 	topLevel folder exclusion marker - ~
     *  OR
     *  comment marker: optional whitespace + (! OR #) + optional whitespace - (?:\\s*)(?:!|#)(?:\\s*)
     *  OR
     *  preceding whitespace indicating subsolder/file: whitespace - \\s+
     * Group 2:
     * 	folder/filePath - (\\S+)
     * Group 3 (non-capturing):
     *  stats for directories (2/8 (25%)) OR failure info (strict OR non-strict OR non-interpreted OR {...}) for .js files >
     * Group 4
     *  optionally comment
     */
    private static final Pattern LINE_SPLITTER =
            Pattern.compile(
                    "(~|(?:\\s*)(?:!|#)(?:\\s*)|\\s+)?(\\S+)(?:[^\\S\\r\\n]+"
                            + "(?:"
                            + buildTestModeNames()
                            + "\\d+/\\d+ \\(\\d+(?:\\.\\d+)?%%\\)|\\{(?:(?:"
                            + buildTestModeNames()
                            + "|unsupported: \\[.*\\]),?)+\\}))?[^\\S\\r\\n]*(.*)");

    private static String buildTestModeNames() {
        var sb = new StringBuilder();
        sb.append("strict|non-strict");
        for (var mode : TestMode.values()) {
            if (mode.shouldRun()) {
                sb.append('|');
                sb.append(mode.keyPart()).append("-strict").append('|');
                sb.append(mode.keyPart()).append("-non-strict").append('|');
                sb.append(mode.keyPart());
            }
        }
        return sb.toString();
    }

    /**
     * @see https://github.com/tc39/test262/blob/main/INTERPRETING.md#host-defined-functions
     */
    public static class $262 extends ScriptableObject {

        $262() {
            super();
        }

        // The $262.agent object for this realm, installed by the suite; null in realms that do
        // not support agents (e.g. sub-realms created via $262.createRealm).
        Object agent;

        $262(VarScope scope, Scriptable prototype) {
            super(scope, prototype);
        }

        static $262 init(Context cx, VarScope scope) {
            $262 proto = new $262();
            proto.setPrototype(getObjectPrototype(scope));
            proto.setParentScope(scope);

            proto.defineProperty(scope, "gc", 0, $262::gc);
            proto.defineProperty(scope, "createRealm", 0, $262::createRealm);
            proto.defineProperty(scope, "evalScript", 1, $262::evalScript);
            proto.defineProperty(scope, "detachArrayBuffer", 0, $262::detachArrayBuffer);

            proto.defineProperty(cx, scope, "global", $262::getGlobal, null, DONTENUM | READONLY);
            proto.defineProperty(cx, scope, "agent", $262::getAgent, null, DONTENUM | READONLY);

            proto.defineProperty(SymbolKey.TO_STRING_TAG, "__262__", DONTENUM | READONLY);

            ScriptableObject.defineProperty(scope, "__262__", proto, DONTENUM);
            return proto;
        }

        static $262 install(ScopeObject scope, Scriptable parentScope) {
            $262 instance = new $262(scope, parentScope);

            scope.put("$262", scope, instance);
            scope.setAttributes("$262", ScriptableObject.DONTENUM);

            return instance;
        }

        private static Object gc(Context cx, VarScope scope, Object thisObj, Object[] args) {
            System.gc();
            return Undefined.instance;
        }

        public static Object evalScript(Context cx, VarScope scope, Object thisObj, Object[] args) {
            if (args.length == 0) {
                throw ScriptRuntime.throwError(cx, scope, "not enough args");
            }
            String source = Context.toString(args[0]);
            return cx.evaluateString(scope, source, "<evalScript>", 1, null);
        }

        public static Object getGlobal(Scriptable scriptable) {
            return ((TopLevel) scriptable.getParentScope()).getGlobalThis();
        }

        public static $262 createRealm(Context cx, VarScope scope, Object thisObj, Object[] args) {
            TopLevel realm = cx.initSafeStandardObjects(new TopLevel());
            return install(realm, ScriptRuntime.toObject(realm, thisObj).getPrototype());
        }

        public static Object detachArrayBuffer(
                Context cx, VarScope scope, Object thisObj, Object[] args) {
            Scriptable buf = ScriptRuntime.toObject(scope, args[0]);
            if (buf instanceof NativeArrayBuffer) {
                ((NativeArrayBuffer) buf).detach();
            }
            return Undefined.instance;
        }

        public static Object getAgent(Scriptable scriptable) {
            Object agent = ((Test262SuiteTest.$262) scriptable).agent;
            if (agent == null) {
                throw new UnsupportedOperationException("$262.agent property not available here");
            }
            return agent;
        }

        @Override
        public String getClassName() {
            return "__262__";
        }
    }

    /**
     * Resolve a harness file name from a test's "includes" metadata to the path of the script to
     * actually load, substituting a local override when one exists. Visible for testing.
     */
    static String resolveHarnessPath(String harnessFile) {
        return HARNESS_OVERRIDES.getOrDefault(harnessFile, testHarnessDir + '/' + harnessFile);
    }

    /**
     * Implementation of the test262 {@code $262.agent} host API (see test262/INTERPRETING.md). Each
     * agent runs its script on a dedicated thread with its own realm; agents coordinate with the
     * parent through SharedArrayBuffers delivered by {@code broadcast} and a queue of string
     * reports.
     */
    public static class AgentHost extends ScriptableObject {
        private final List<Record> agents = new CopyOnWriteArrayList<>();
        private final Queue<String> reports = new ConcurrentLinkedQueue<>();

        AgentHost(VarScope scope) {
            super(scope, null);
            setPrototype(getObjectPrototype(scope));
            defineProperty(scope, "start", 1, this::js_start);
            defineProperty(scope, "broadcast", 1, this::js_broadcast);
            defineProperty(scope, "getReport", 0, this::js_getReport);
            defineProperty(scope, "sleep", 1, this::js_sleep);
            defineProperty(scope, "monotonicNow", 0, this::js_monotonicNow);
        }

        @Override
        public String getClassName() {
            return "__262__.agent";
        }

        private Object js_start(Context cx, VarScope scope, Object thisObj, Object[] args) {
            Record record = new Record(this, Context.toString(args[0]));
            agents.add(record);
            record.start();
            await(record.started);
            return Undefined.instance;
        }

        private Object js_broadcast(Context cx, VarScope scope, Object thisObj, Object[] args) {
            Object sab = args.length > 0 ? args[0] : Undefined.instance;
            Object value = args.length > 1 ? args[1] : Undefined.instance;
            Broadcast broadcast = new Broadcast(sab, value, new CountDownLatch(agents.size()));
            for (Record record : agents) {
                record.inbox.offer(broadcast);
            }
            await(broadcast.ack);
            return Undefined.instance;
        }

        private Object js_getReport(Context cx, VarScope scope, Object thisObj, Object[] args) {
            return reports.poll();
        }

        private Object js_sleep(Context cx, VarScope scope, Object thisObj, Object[] args) {
            sleepMs(args.length > 0 ? args[0] : Undefined.instance);
            return Undefined.instance;
        }

        private Object js_monotonicNow(Context cx, VarScope scope, Object thisObj, Object[] args) {
            return System.nanoTime() / 1_000_000.0;
        }

        static void sleepMs(Object ms) {
            try {
                Thread.sleep((long) Math.max(0, ScriptRuntime.toNumber(ms)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        private static void await(CountDownLatch latch) {
            try {
                latch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        }

        /** Interrupts and joins any agents still running. Called when the test case finishes. */
        void shutdown() {
            for (Record record : agents) {
                if (record.thread != null) {
                    record.thread.interrupt();
                    try {
                        record.thread.join(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            agents.clear();
        }

        record Broadcast(Object sab, Object value, CountDownLatch ack) {}

        /** A single concurrent agent: one thread, one realm, one broadcast inbox. */
        static final class Record {
            private final AgentHost host;
            private final String code;
            private final CountDownLatch started = new CountDownLatch(1);
            final BlockingQueue<Broadcast> inbox = new LinkedBlockingQueue<>();
            private volatile Side side;
            private volatile Thread thread;

            Record(AgentHost host, String code) {
                this.host = host;
                this.code = code;
            }

            void start() {
                thread = new Thread(this::run, "test262-agent");
                thread.setDaemon(true);
                thread.start();
            }

            private void run() {
                try (Context cx = Context.enter()) {
                    cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
                    TopLevel scope = cx.initSafeStandardObjects(new TopLevel());
                    installStaJs(cx, scope);
                    $262 d262 = $262.install(scope, $262.init(cx, scope));
                    side = new Side(this, scope);
                    d262.agent = side;
                    started.countDown();
                    cx.evaluateString(scope, code, "<test262-agent>", 1, null);
                } catch (Throwable t) {
                    // Surface agent-side failures to the parent so tests fail instead of hanging.
                    host.reports.offer("Agent error: " + t);
                } finally {
                    // Unblocks Host.js_start if realm setup failed before the countDown above.
                    started.countDown();
                }
            }

            // Agent scripts may reference Test262Error, which sta.js defines.
            private void installStaJs(Context cx, TopLevel scope) throws IOException {
                String path = resolveHarnessPath("sta.js");
                try (Reader reader = new FileReader(path)) {
                    cx.evaluateString(scope, Kit.readReader(reader), path, 1, null);
                }
            }
        }

        /** The agent-side object installed as {@code $262.agent} inside an agent realm. */
        static final class Side extends ScriptableObject {
            private final Record record;
            private final TopLevel scope;

            Side(Record record, TopLevel scope) {
                super(scope, null);
                this.record = record;
                this.scope = scope;
                setPrototype(getObjectPrototype(scope));
                defineProperty(scope, "receiveBroadcast", 1, this::js_receiveBroadcast);
                defineProperty(scope, "report", 1, this::js_report);
                defineProperty(scope, "sleep", 1, this::js_sleep);
                defineProperty(scope, "leaving", 0, this::js_leaving);
                defineProperty(scope, "monotonicNow", 0, this::js_monotonicNow);
            }

            @Override
            public String getClassName() {
                return "__262__.agent";
            }

            private Object js_receiveBroadcast(
                    Context cx, VarScope scope, Object thisObj, Object[] args) {
                Broadcast b;
                try {
                    b = record.inbox.take();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException(e);
                }
                b.ack().countDown();
                Object fn = args.length > 0 ? args[0] : Undefined.instance;
                if (!(fn instanceof Callable c)) {
                    throw ScriptRuntime.notFunctionError(fn);
                }
                Object fnThis = (scope instanceof TopLevel tl) ? tl.getGlobalThis() : thisObj;
                return c.call(cx, scope, fnThis, new Object[] {b.sab(), b.value()});
            }

            private Object js_report(Context cx, VarScope scope, Object thisObj, Object[] args) {
                record.host.reports.offer(
                        Context.toString(args.length > 0 ? args[0] : Undefined.instance));
                return Undefined.instance;
            }

            private Object js_sleep(Context cx, VarScope scope, Object thisObj, Object[] args) {
                sleepMs(args.length > 0 ? args[0] : Undefined.instance);
                return Undefined.instance;
            }

            private Object js_leaving(Context cx, VarScope scope, Object thisObj, Object[] args) {
                // The agent thread exits on its own once its script completes.
                return Undefined.instance;
            }

            private Object js_monotonicNow(
                    Context cx, VarScope scope, Object thisObj, Object[] args) {
                return System.nanoTime() / 1_000_000.0;
            }
        }
    }

    private TopLevel buildScope(Context cx, Test262Case testCase, TestMode mode) {
        TopLevel scope = cx.initSafeStandardObjects(new TopLevel());

        // Harness scripts may reference $262 while loading, so install it first.
        $262 proto = $262.init(cx, scope);
        $262 d262 = $262.install(scope, proto);
        d262.agent = new AgentHost(scope);

        for (String harnessFile : testCase.harnessFiles) {
            String harnessKey = harnessFile + '-' + mode.keyPart();
            Script harnessScript =
                    HARNESS_SCRIPT_CACHE.computeIfAbsent(
                            harnessKey,
                            k -> {
                                String harnessPath = resolveHarnessPath(harnessFile);
                                try (Reader reader = new FileReader(harnessPath)) {
                                    String script = Kit.readReader(reader);

                                    return cx.compileString(script, harnessPath, 1, null);
                                } catch (IOException ioe) {
                                    throw new RuntimeException(
                                            "Error reading test file " + harnessPath, ioe);
                                }
                            });
            harnessScript.exec(cx, scope, scope.getGlobalThis());
        }

        return scope;
    }

    private static String extractJSErrorName(RhinoException ex) {
        if (ex instanceof EvaluatorException) {
            // there's no universal format to EvaluatorException's
            // for now, just assume that it's a SyntaxError
            return "SyntaxError";
        }

        String exceptionName = ex.details();
        if (exceptionName.contains(":")) {
            exceptionName = exceptionName.substring(0, exceptionName.indexOf(":"));
        }
        return exceptionName;
    }

    @ParameterizedTest
    @MethodSource("test262SuiteValues")
    public void test262Case(
            String testFilePath,
            TestMode testMode,
            boolean useStrict,
            Test262Case testCase,
            boolean markedAsFailing) {
        try (Context cx = Context.enter()) {
            // Ensure maximum compatibility, including future strict mode and "const" checks
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            cx.setGeneratingDebug(true);
            // Per test262's INTERPRETING.md the main agent may block unless the test requires
            // CanBlockIsFalse; agents started via $262.agent always may.
            cx.setBlockingAllowed(!testCase.hasFlag(CAN_BLOCK_FALSE));

            testMode.setup(cx);

            boolean failedEarly = false;
            TopLevel scope = null;
            try {
                scope = buildScope(cx, testCase, testMode);
                String str = testCase.source;
                int line = 1;
                if (useStrict) {
                    str = "\"use strict\";\n" + str;
                    line--;
                }

                failedEarly = true;
                Script caseScript = cx.compileString(str, testFilePath, line, null);

                failedEarly = false; // not after this line
                caseScript.exec(cx, scope, scope.getGlobalThis());

                if (testCase.isNegative()) {
                    fail(
                            String.format(
                                    "Failed a negative test. Expected error: %s (at phase '%s')",
                                    testCase.expectedError,
                                    testCase.hasEarlyError ? "early" : "runtime"));
                }

                TestResultTracker tracker = RESULT_TRACKERS.get(testCase);
                if (tracker != null) {
                    tracker.passes(testMode, useStrict);
                }
            } catch (RhinoException ex) {
                if (!testCase.isNegative()) {
                    if (markedAsFailing) return;

                    fail(String.format("%s%n%s", ex.getMessage(), ex.getScriptStackTrace()));
                }

                String errorName = extractJSErrorName(ex);

                if (testCase.hasEarlyError && !failedEarly) {
                    if (markedAsFailing) return;

                    fail(
                            String.format(
                                    "Expected an early error: %s, got: %s in the runtime",
                                    testCase.expectedError, errorName));
                }

                try {
                    assertEquals(testCase.expectedError, errorName, ex.details());
                } catch (AssertionError aex) {
                    if (markedAsFailing) return;

                    throw aex;
                }

                TestResultTracker tracker = RESULT_TRACKERS.get(testCase);
                if (tracker != null) {
                    tracker.passes(testMode, useStrict);
                }
            } catch (RuntimeException ex) {
                // enable line below to print out stacktraces of unexpected exceptions
                // disabled for now because too many exceptions are throw
                // Unexpected non-Rhino-Exception here, so print the exception so it stands out
                // ex.printStackTrace();

                // Ignore the failed assertion if the test is marked as failing
                if (markedAsFailing) return;

                throw ex;
            } catch (AssertionError ex) {
                // Ignore the failed assertion if the test is marked as failing
                if (markedAsFailing) return;

                throw ex;
            } finally {
                shutdownAgents(scope);
            }
        }
    }

    /** Terminates any agent threads left running by a test case. */
    private static void shutdownAgents(TopLevel scope) {
        if (scope != null && scope.has("$262", scope)) {
            Object d262 = scope.get("$262", scope);
            if (d262 instanceof Test262SuiteTest.$262 d && d.agent instanceof AgentHost host) {
                host.shutdown();
            }
        }
    }

    /**
     * Deterministic order for test files: alphabetically, with files in subdirectories coming
     * before files in their parent. Keeps the (re)generated test262.properties output stable and
     * the shard-to-file assignment reproducible. Visible for testing.
     */
    static int compareTestFiles(File f1, File f2) {
        // return -1: before, 0: equal, 1: after
        String p1 = f1.getParent();
        String p2 = f2.getParent();

        // making sure files come after subdirectories
        if (!p1.equals(p2) && (p1.startsWith(p2) || p2.startsWith(p1))) {
            return p1.startsWith(p2) ? -1 : 1;
        }

        return f1.toString()
                .replaceFirst("\\.js$", "")
                .compareToIgnoreCase(f2.toString().replaceFirst("\\.js$", ""));
    }

    private static void addTestFiles(List<File> testFiles, Map<File, String> filesExpectedToFail)
            throws IOException {
        List<File> topLevelFolderContents = new LinkedList<File>();
        Map<String, File> fileLookup = new HashMap<>();
        File topLevelFolder = null;
        boolean excludeTopLevelFolder = false;

        int lineNo = 0;
        String line;
        String path;
        String comment;

        try (Scanner scanner = new Scanner(new File(testProperties))) {
            while (scanner.hasNextLine()) {
                line = scanner.nextLine();
                Matcher splitLine = LINE_SPLITTER.matcher(line);
                lineNo++;

                if (!splitLine.matches()) {
                    if (line.length() > 0) {
                        System.err.format(
                                "WARN: Unexpected content '%s' at line #%d%n", line, lineNo);
                    }

                    continue;
                }

                path = splitLine.group(2);
                comment = splitLine.group(3);

                if (splitLine.group(1) == null || splitLine.group(1).equals("~")) {
                    // apparent topLevel folder match

                    topLevelFolder = new File(testDir, path);

                    if (!topLevelFolder.exists()) {
                        throw new RuntimeException(
                                "Non-existing '"
                                        + path
                                        + "' at the line #"
                                        + lineNo
                                        + " topLevel = "
                                        + topLevelFolder);
                    } else if (!topLevelFolder.isDirectory()) {
                        throw new RuntimeException(
                                "Unexpected file '"
                                        + path
                                        + "' at the top level at the line #"
                                        + lineNo);
                    }

                    excludeTopLevelFolder =
                            splitLine.group(1) != null && splitLine.group(1).equals("~");

                    topLevelFolderContents.clear();
                    recursiveListFilesHelper(
                            topLevelFolder, JS_FILE_FILTER, topLevelFolderContents);
                    fileLookup.clear();
                    for (File file : topLevelFolderContents) {
                        fileLookup.put(
                                topLevelFolder
                                        .toPath()
                                        .relativize(file.toPath())
                                        .toString()
                                        .replaceAll("\\\\", "/"),
                                file);
                    }

                    // Always sort, not just when regenerating the properties file: the file
                    // order determines which shard runs which tests, so it must be stable
                    // across runs and machines.
                    topLevelFolderContents.sort(Test262SuiteTest::compareTestFiles);

                    if (excludeTopLevelFolder) {
                        // Adding just the folder itself, needed when regenerating the .properties
                        // file
                        testFiles.add(topLevelFolder);
                        filesExpectedToFail.put(topLevelFolder, comment);
                    } else {
                        testFiles.addAll(topLevelFolderContents);
                    }

                    continue;
                } else if (splitLine.group(1).trim().length() > 0) {
                    // comments

                    continue;
                } else if (topLevelFolder == null) {
                    throw new RuntimeException(
                            "Gotten to file '"
                                    + splitLine.group(2)
                                    + "' at the line #"
                                    + lineNo
                                    + " without encountering a top level");
                }

                // Now onto the files and folders listed under the topLevel folder
                if (path.endsWith(".js")) {
                    File file = fileLookup.get(path);
                    if (file != null) {
                        filesExpectedToFail.put(file, comment);
                        if (excludeTopLevelFolder) {
                            /* adding paths listed in the .properties file under the topLevel folder marked to skip
                             * to testFiles, in order to be able to not loose then when regenerate the .properties file
                             *
                             * Want to keep track of these files as they apparently failed at the time when the directory was marked to be skipped
                             */
                            testFiles.add(file);
                        }
                    } else {
                        System.err.format(
                                "WARN: Exclusion '%s' at line #%d doesn't exclude anything%n",
                                path, lineNo);
                    }
                } else {
                    File subFolder = new File(topLevelFolder, path);

                    if (!subFolder.exists()) {
                        System.err.format(
                                "WARN: Exclusion '%s' at line #%d doesn't exclude anything%n",
                                path, lineNo);
                    }

                    topLevelFolderContents.stream()
                            .forEach(
                                    file -> {
                                        if (file.toPath().getParent().equals(subFolder.toPath())) {
                                            filesExpectedToFail.put(file, null);
                                        }
                                    });
                }
            }
        }
    }

    public static Collection<Object[]> test262SuiteValues() throws IOException {
        List<Object[]> result = new ArrayList<>();
        File skipDir = null;

        List<File> testFiles = new LinkedList<File>();
        Map<File, String> failingFiles = new HashMap<File, String>();
        addTestFiles(testFiles, failingFiles);

        var shards = Sharding.getSharding();
        System.out.println("Sharding: " + shards);

        int i = 0;
        fileLoop:
        for (File testFile : testFiles) {
            if (shards != null) {
                if (i++ % shards.total != shards.index) {
                    continue;
                }
            }

            String caseShortPath = testDir.toPath().relativize(testFile.toPath()).toString();
            boolean markedAsFailing = failingFiles.containsKey(testFile);
            String comment = markedAsFailing ? failingFiles.get(testFile) : null;

            // add dummy tracker, just in case the .properties file needs to be (re)generated
            if (testFile.isDirectory()) skipDir = testFile;

            if (skipDir != null) {
                if (!testFile.toPath().startsWith(skipDir.toPath())) {
                    skipDir = null;
                } else {
                    TestResultTracker tracker =
                            RESULT_TRACKERS.computeIfAbsent(
                                    new Test262Case(testFile, null, null, null, false, null, null),
                                    k -> new TestResultTracker(comment));
                    tracker.setExpectations(TestMode.SKIPPED, true, false, false, true);
                    continue;
                }
            }

            Test262Case testCase;
            try {
                testCase = Test262Case.fromSource(testFile);
            } catch (YAMLException ex) {
                throw new RuntimeException(
                        "Error while parsing metadata of " + testFile.getPath(), ex);
            }

            // all the reasons not to execute this file
            // even if it's not excluded in the config:
            // 1. it requires/tests unsupported features
            for (String feature : testCase.features) {
                if (UNSUPPORTED_FEATURES.contains(feature)) {
                    if (includeUnsupported) {
                        TestResultTracker tracker =
                                RESULT_TRACKERS.computeIfAbsent(
                                        testCase, k -> new TestResultTracker(comment));
                        tracker.setExpectations(
                                TestMode.SKIPPED,
                                true,
                                testCase.hasFlag(FLAG_ONLY_STRICT),
                                testCase.hasFlag(FLAG_NO_STRICT),
                                true);
                    }

                    continue fileLoop;
                }
            }
            // 2. it runs in an unsupported environment
            if (testCase.hasFlag("module") || testCase.hasFlag("async")) {
                if (includeUnsupported) {
                    TestResultTracker tracker =
                            RESULT_TRACKERS.computeIfAbsent(
                                    testCase, k -> new TestResultTracker(comment));
                    tracker.setExpectations(
                            TestMode.SKIPPED,
                            true,
                            testCase.hasFlag(FLAG_ONLY_STRICT),
                            testCase.hasFlag(FLAG_NO_STRICT),
                            true);
                }

                continue;
            }

            for (TestMode testMode : TestMode.valuesShouldRun()) {
                if (!testCase.hasFlag(FLAG_ONLY_STRICT) || testCase.hasFlag(FLAG_RAW)) {
                    result.add(
                            new Object[] {
                                caseShortPath, testMode, false, testCase, markedAsFailing
                            });
                    TestResultTracker tracker =
                            RESULT_TRACKERS.computeIfAbsent(
                                    testCase, k -> new TestResultTracker(comment));
                    tracker.setExpectations(
                            testMode,
                            false,
                            testCase.hasFlag(FLAG_ONLY_STRICT),
                            testCase.hasFlag(FLAG_NO_STRICT),
                            markedAsFailing);
                }

                if (!testCase.hasFlag(FLAG_NO_STRICT) && !testCase.hasFlag(FLAG_RAW)) {
                    result.add(
                            new Object[] {
                                caseShortPath, testMode, true, testCase, markedAsFailing
                            });
                    TestResultTracker tracker =
                            RESULT_TRACKERS.computeIfAbsent(
                                    testCase, k -> new TestResultTracker(comment));
                    tracker.setExpectations(
                            testMode,
                            true,
                            testCase.hasFlag(FLAG_ONLY_STRICT),
                            testCase.hasFlag(FLAG_NO_STRICT),
                            markedAsFailing);
                }
            }
        }
        return result;
    }

    static class Test262Case {
        private static final Yaml YAML = new Yaml();

        private final File file;
        private final String source;

        private final String expectedError;
        private final boolean hasEarlyError;

        private final Set<String> flags;
        private final List<String> harnessFiles;
        private final Set<String> features;

        Test262Case(
                File file,
                String source,
                List<String> harnessFiles,
                String expectedError,
                boolean hasEarlyError,
                Set<String> flags,
                Set<String> features) {

            this.file = file;
            this.source = source;
            this.harnessFiles = harnessFiles;
            this.expectedError = expectedError;
            this.hasEarlyError = hasEarlyError;
            this.flags = flags;
            this.features = features;
        }

        boolean hasFlag(String flag) {
            return flags != null && flags.contains(flag);
        }

        boolean isNegative() {
            return expectedError != null;
        }

        // Accessors for use by RunTest262

        String source() {
            return source;
        }

        Set<String> flags() {
            return flags;
        }

        Set<String> features() {
            return features;
        }

        List<String> harnessFiles() {
            return harnessFiles;
        }

        String expectedError() {
            return expectedError;
        }

        boolean hasEarlyError() {
            return hasEarlyError;
        }

        @SuppressWarnings("unchecked")
        static Test262Case fromSource(File testFile) throws IOException {
            String testSource =
                    (String) SourceReader.readFileOrUrl(testFile.getPath(), true, "UTF-8");

            List<String> harnessFiles = new ArrayList<>();

            Map<String, Object> metadata;

            if (testSource.indexOf("/*---") != -1) {
                String metadataStr =
                        testSource.substring(
                                testSource.indexOf("/*---") + 5, testSource.indexOf("---*/"));
                metadata = (Map<String, Object>) YAML.load(metadataStr);
            } else {
                System.err.format(
                        "WARN: file '%s' doesnt contain /*--- ... ---*/ directive",
                        testFile.getPath());
                metadata = new HashMap<String, Object>();
            }

            String expectedError = null;
            boolean isEarly = false;
            if (metadata.containsKey("negative")) {
                Map<String, String> negative = (Map<String, String>) metadata.get("negative");
                expectedError = negative.get("type");
                isEarly = "early".equals(negative.get("phase"));
            }

            Set<String> flags = new HashSet<>();
            if (metadata.containsKey("flags")) {
                flags.addAll((Collection<String>) metadata.get("flags"));
            }

            Set<String> features = new HashSet<>();
            if (metadata.containsKey("features")) {
                features.addAll((Collection<String>) metadata.get("features"));
            }

            if (flags.contains(FLAG_RAW) && metadata.containsKey("includes")) {
                System.err.format(
                        "WARN: case '%s' is flagged as 'raw' but also has defined includes%n",
                        testFile.getPath());
            } else {
                // present by default harness files
                harnessFiles.add("assert.js");
                harnessFiles.add("sta.js");

                if (metadata.containsKey("includes")) {
                    harnessFiles.addAll((List<String>) metadata.get("includes"));
                }
            }

            return new Test262Case(
                    testFile, testSource, harnessFiles, expectedError, isEarly, flags, features);
        }
    }

    enum TestMode {
        INTERPRETED(
                "interpreted",
                true,
                false,
                cx -> {
                    cx.setEvaluationMethod(EvaluationMethod.Interpreter);
                }),
        COMPILED(
                "compiled",
                true,
                false,
                cx -> {
                    cx.setEvaluationMethod(EvaluationMethod.Compiler);
                }),
        DEBUGGER_INTERPRETED(
                "debugger",
                true,
                true,
                cx -> {
                    cx.setEvaluationMethod(EvaluationMethod.Interpreter);
                    cx.setDebugger(new NoOpDebugger(), null);
                }),
        SKIPPED("skipped", false, false, cx -> {});

        private final String keyPart;
        private final boolean shouldRun;
        private final boolean isDebug;
        private final Consumer<Context> setup;
        private final String nonStrictKey;
        private final String strictKey;

        TestMode(String name, boolean shouldRun, boolean isDebug, Consumer<Context> setup) {
            this.shouldRun = shouldRun;
            this.isDebug = isDebug;
            this.keyPart = name;
            this.setup = setup;
            this.nonStrictKey = trackerNameInt(false);
            this.strictKey = trackerNameInt(true);
        }

        public String keyPart() {
            return keyPart;
        }

        public void setup(Context cx) {
            setup.accept(cx);
        }

        public boolean shouldRun() {
            return shouldRun && ((isDebug && debugEnabled) || (!isDebug && normalEnabled));
        }

        private String trackerNameInt(boolean strict) {
            return keyPart() + "-" + (strict ? "strict" : "non-strict");
        }

        public String trackerName(boolean strict) {
            return strict ? strictKey : nonStrictKey;
        }

        public static TestMode[] valuesShouldRun() {
            var values = new ArrayList<TestMode>();
            for (var e : TestMode.values()) {
                if (e.shouldRun()) {
                    values.add(e);
                }
            }
            return values.toArray(new TestMode[0]);
        }
    }

    static class TestResultTracker {
        private final HashMap<String, AtomicBoolean> modes = new HashMap<>();
        private boolean onlyStrict;
        private boolean noStrict;
        private boolean expectedFailure;
        private String comment;

        TestResultTracker(String comment) {
            this.comment = comment;
        }

        private static String makeKey(TestMode mode, boolean useStrict) {
            return mode.trackerName(useStrict);
        }

        public void setExpectations(
                TestMode mode,
                boolean useStrict,
                boolean onlyStrict,
                boolean noStrict,
                boolean expectedFailure) {

            modes.put(makeKey(mode, useStrict), new AtomicBoolean(false));
            this.onlyStrict = onlyStrict;
            this.noStrict = noStrict;
            this.expectedFailure = expectedFailure;
        }

        public boolean expectationsMet() {
            return modes.entrySet().stream().allMatch(e -> e.getValue().get());
        }

        public void passes(TestMode mode, boolean useStrict) {
            modes.get(makeKey(mode, useStrict)).set(true);
        }

        public String getResult(Test262Case tc) {
            // success on all optLevels in both strict and non-strict mode
            if (expectationsMet()) {
                return null;
            }

            // Test skipped due to dependencies on unsupported features/environment
            if (modes.containsKey("skipped-strict")) {
                List<String> feats = new ArrayList<>();

                if (tc.features != null) {
                    for (String feature : tc.features) {
                        if (UNSUPPORTED_FEATURES.contains(feature)) {
                            feats.add(feature);
                        }
                    }
                }

                if (tc.hasFlag("module")) {
                    feats.add("module");
                }

                if (tc.hasFlag("async")) {
                    feats.add("async");
                }

                return "{unsupported: " + Arrays.toString(feats.toArray()) + "}";
            }

            boolean allFailed = modes.entrySet().stream().allMatch(e -> !e.getValue().get());
            boolean allCovered = (modes.size() == TestMode.values().length * 2 - 2);

            // failure on all optLevels in both strict and non-strict mode
            if (allCovered && allFailed) {
                return "";
            }

            // simplify the output for some cases
            List<String> res =
                    modes.entrySet().stream()
                            .filter(e -> !e.getValue().get())
                            .map(e -> e.getKey())
                            .collect(Collectors.toList());
            System.out.println("Initial list...");
            for (var e : res) {
                System.out.printf("  %s\n", e);
            }
            if (containsAllModes(res, false)) {
                removeAllModes(res, false);
                res.add("non-strict");
            }
            if (containsAllModes(res, true)) {
                removeAllModes(res, true);
                res.add("strict");
            }

            for (var mode : TestMode.values()) {
                if (mode.shouldRun()) {
                    if (containsAllStrictType(res, mode)) {
                        removeAllStrictType(res, mode);
                        res.add(mode.keyPart());
                    }
                }
            }

            if (res.size() > 1) {
                return '{' + String.join(",", res) + '}';
            }
            return String.join(",", res);
        }

        public boolean containsAllStrictType(List<String> desc, TestMode mode) {
            return desc.contains(mode.trackerName(false)) && desc.contains(mode.trackerName(true));
        }

        public void removeAllStrictType(List<String> desc, TestMode mode) {
            desc.remove(mode.trackerName(false));
            desc.remove(mode.trackerName(true));
        }

        public boolean containsAllModes(List<String> desc, boolean useStrict) {
            for (var mode : TestMode.values()) {
                if (mode.shouldRun) {
                    if (!desc.contains(mode.trackerName(useStrict))) {
                        return false;
                    }
                }
            }
            return true;
        }

        public boolean containsAllModes(List<String> desc) {
            return containsAllModes(desc, true) && containsAllModes(desc, false);
        }

        public void removeAllModes(List<String> desc, boolean useStrict) {
            for (var mode : TestMode.values()) {
                if (mode.shouldRun) {
                    desc.remove(mode.trackerName(useStrict));
                }
            }
        }

        public void removeAllModes(List<String> desc) {
            removeAllModes(desc, true);
            removeAllModes(desc, false);
        }
    }

    private static class Test262SuitePropertiesBuilder {
        private Path testDir;
        private DirectoryNode rootNode;

        Test262SuitePropertiesBuilder(Path testDir) {
            this.testDir = testDir;
            rootNode = new DirectoryNode(Path.of(""));
        }

        void addTest(
                Test262SuiteTest.Test262Case testCase,
                Test262SuiteTest.TestResultTracker resultTracker) {
            Path testFilePath = testDir.relativize(testCase.file.toPath());
            if (testCase.file.isDirectory()) {
                List<File> excludedFiles = new ArrayList<>();
                TestUtils.recursiveListFilesHelper(testCase.file, JS_FILE_FILTER, excludedFiles);
                buildNodeTree(testFilePath, (p) -> new ExcludeNode(p, excludedFiles.size()), true);
                return;
            }

            boolean isFailure = resultTracker.getResult(testCase) != null;
            DirectoryNode parentNode =
                    buildNodeTree(
                            testFilePath,
                            (p) -> new TestNode(p, testCase, resultTracker),
                            isFailure);
            parentNode.count(isFailure);
        }

        void write(Writer writer, boolean statsEnabled, boolean rollUpEnabled) throws IOException {
            writer.write(
                    "# This is a configuration file for Test262SuiteTest.java. See ./README.md for more info about this file\n");
            rootNode.writeChildNodes(writer, null, statsEnabled, rollUpEnabled, false);
        }

        private DirectoryNode buildNodeTree(
                Path testFilePath, Function<Path, Node> mappingFunction, boolean isFailure) {
            DirectoryNode parentNode = rootNode;
            Path nodePath = Path.of("");
            int i = 0;
            while (testFilePath.getNameCount() - 1 > i) {
                nodePath = Paths.get(nodePath.toString(), testFilePath.getName(i).toString());
                i++;

                parentNode =
                        (DirectoryNode)
                                parentNode.computeIfAbsent(nodePath, (p) -> new DirectoryNode(p));
                parentNode.deepCount(isFailure);
            }
            parentNode.computeIfAbsent(testFilePath, mappingFunction);
            return parentNode;
        }
    }

    private abstract static class Node {
        static final String INDENT = "    ";
        private Path path;

        Node(Path path) {
            this.path = path;
        }

        Path getPath() {
            return path;
        }

        abstract void write(
                Writer writer, DirectoryNode refParent, boolean statsEnabled, boolean rollUpEnabled)
                throws IOException;

        protected String buildRelativePath(Path parent, Path path) {
            return normalizePath(parent.relativize(path));
        }

        protected String normalizePath(Path path) {
            return path.toString().replace("\\", "/");
        }
    }

    private static class DirectoryNode extends Node {
        private LinkedHashMap<Path, Node> childNodes;
        private long testDeepCount;
        private long failureDeepCount;
        private long testCount;
        private long failureCount;

        DirectoryNode(Path path) {
            super(path);
            childNodes = new LinkedHashMap<>();
        }

        Node computeIfAbsent(Path path, Function<Path, Node> mappingFunction) {
            return childNodes.computeIfAbsent(path, mappingFunction);
        }

        void deepCount(boolean isFailure) {
            testDeepCount++;
            if (isFailure) {
                failureDeepCount++;
            }
        }

        void count(boolean isFailure) {
            testCount++;
            if (isFailure) {
                failureCount++;
            }
        }

        @Override
        void write(
                Writer writer, DirectoryNode refParent, boolean statsEnabled, boolean rollUpEnabled)
                throws IOException {
            int pathNameCount = 1;
            String normalizedPath = normalizePath(getPath());
            if ("language/expressions".equals(normalizedPath)
                    || "language/statements".equals(normalizedPath)) {
                pathNameCount = 2;
            }
            if (refParent == null) {
                if (testCount == 0
                        && failureDeepCount > 0
                        && getPath().getNameCount() == pathNameCount) {
                    writeChildNodes(writer, null, statsEnabled, rollUpEnabled, false);
                    return;
                }

                writer.write('\n');
                writer.write(normalizePath(getPath()));
                writer.write(statsText(statsEnabled, testDeepCount, failureDeepCount));
                writer.write('\n');

                writeChildNodes(writer, this, statsEnabled, rollUpEnabled, false);
                return;
            }

            if (failureDeepCount == 0) {
                return;
            }

            if (rollUpEnabled && testCount > 1 && failureCount == testCount) {
                writer.write(INDENT);
                writer.write(buildRelativePath(refParent.getPath(), getPath()));
                writer.write(statsText(statsEnabled, testCount, failureCount));
                writer.write('\n');

                writeChildNodes(writer, refParent, statsEnabled, rollUpEnabled, true);
                return;
            }

            writeChildNodes(writer, refParent, statsEnabled, rollUpEnabled, false);
        }

        private void writeChildNodes(
                Writer writer,
                DirectoryNode refParent,
                boolean statsEnabled,
                boolean rollUpEnabled,
                boolean onlyDirectories)
                throws IOException {
            for (Node node : childNodes.values()) {
                if (!onlyDirectories || node instanceof DirectoryNode) {
                    node.write(writer, refParent, statsEnabled, rollUpEnabled);
                }
            }
        }

        static String statsText(boolean statsEnabled, long tests, long failures) {
            if (!statsEnabled) {
                return "";
            }

            String output = " " + failures + "/" + tests;
            if (failures == tests) {
                return output + " (100.0%)";
            }

            double failurePercentage = 0d;
            if (tests > 0) {
                failurePercentage = failures * 100d / tests;
                failurePercentage = Math.round(failurePercentage * 100) / 100d;
            }

            return output + " (" + failurePercentage + "%)";
        }
    }

    private static final class ExcludeNode extends DirectoryNode {
        long excludedFilesCount;

        ExcludeNode(Path path, int excludedFilesCount) {
            super(path);
            this.excludedFilesCount = excludedFilesCount;
        }

        @Override
        void write(
                Writer writer, DirectoryNode refParent, boolean statsEnabled, boolean rollUpEnabled)
                throws IOException {
            writer.write("\n~");
            writer.write(normalizePath(getPath()));
            writer.write(statsText(statsEnabled, excludedFilesCount, excludedFilesCount));
            writer.write('\n');
        }
    }

    private static final class TestNode extends Node {
        private Test262SuiteTest.Test262Case testCase;
        private Test262SuiteTest.TestResultTracker resultTracker;

        TestNode(
                Path path,
                Test262SuiteTest.Test262Case testCase,
                Test262SuiteTest.TestResultTracker resultTracker) {
            super(path);

            this.testCase = testCase;
            this.resultTracker = resultTracker;
        }

        @Override
        void write(
                Writer writer, DirectoryNode refParent, boolean statsEnabled, boolean rollUpEnabled)
                throws IOException {
            String testResult = resultTracker.getResult(testCase);
            if (testResult == null) {
                return;
            }

            writer.write(INDENT);
            writer.write(buildRelativePath(refParent.getPath(), getPath()));
            if (statsEnabled && !testResult.isEmpty()) {
                writer.write(" ");
                writer.write(testResult);
            }
            if (resultTracker.comment != null && !resultTracker.comment.isEmpty()) {
                writer.write(" ");
                writer.write(resultTracker.comment);
            }
            writer.write('\n');
        }
    }

    private static class NoOpDebugger implements Debugger {
        @Override
        public DebugFrame getFrame(Context cx, DebuggableScript fnOrScript) {
            return new NoOpDebugFrame();
        }

        @Override
        public void handleCompilationDone(Context cx, DebuggableScript fnOrScript, String source) {
            // TODO Auto-generated method stub

        }
    }

    private static class NoOpDebugFrame implements DebugFrame {
        @Override
        public void onDebuggerStatement(Context cx) {}

        @Override
        public void onEnter(Context cx, VarScope activation, Object thisObj, Object[] args) {}

        @Override
        public void onExit(Context cx, boolean byThrow, Object resultOrException) {}

        @Override
        public void onExceptionThrown(Context cx, Throwable ex) {}

        @Override
        public void onLineChange(Context cx, int lineNumber) {}
    }
}
