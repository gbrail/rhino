/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.javascript.tests;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mozilla.javascript.Callable;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Context.EvaluationMethod;
import org.mozilla.javascript.JavaScriptException;
import org.mozilla.javascript.Kit;
import org.mozilla.javascript.LambdaFunction;
import org.mozilla.javascript.RhinoException;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.ScriptableObject;
import org.mozilla.javascript.TopLevel;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.VarScope;
import org.mozilla.javascript.drivers.TestFailureException;
import org.mozilla.javascript.testutils.TestSource;
import org.mozilla.javascript.tools.shell.Global;

/**
 * Runs a single JavaScript test from the {@code tests/testsrc/jstests} hierarchy, executing it the
 * same way {@link org.mozilla.javascript.drivers.ScriptTestsBase} does: in a {@link Global} scope
 * so that {@code load()} works, in both interpreted and compiled mode, expecting the script to
 * evaluate to {@code "success"}.
 *
 * <p>Typical entry points are the {@code run_jstest.sh} script ({@code bazel run
 * //tests:run_jstest}) and the {@code runJstest} Gradle task.
 */
public class RunJsTest {

    private static final Pattern LANGUAGE_VERSION_ANNOTATION =
            Pattern.compile("@LanguageVersion\\s*\\(([^)]*)\\)");

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(args);
        } catch (IllegalArgumentException e) {
            System.err.println("error: " + e.getMessage());
            exitCode = 2;
        }
        System.exit(exitCode);
    }

    static int run(String[] args) {
        List<EvaluationMethod> methods = new ArrayList<>();
        Integer versionOverride = null;
        boolean verbose = false;
        String fileArg = null;

        for (String arg : args) {
            if (arg.equals("-h") || arg.equals("--help")) {
                printUsage(System.out);
                return 0;
            } else if (arg.equals("-v") || arg.equals("--verbose")) {
                verbose = true;
            } else if (arg.startsWith("--mode=")) {
                methods.add(parseMode(arg.substring("--mode=".length())));
            } else if (arg.startsWith("--version=")) {
                versionOverride = parseVersion(arg.substring("--version=".length()));
            } else if (arg.startsWith("-")) {
                throw new IllegalArgumentException("unknown option: " + arg);
            } else if (fileArg != null) {
                throw new IllegalArgumentException("unexpected extra argument: " + arg);
            } else {
                fileArg = arg;
            }
        }

        if (fileArg == null) {
            printUsage(System.err);
            return 2;
        }
        if (methods.isEmpty()) {
            methods.add(EvaluationMethod.Interpreter);
            methods.add(EvaluationMethod.Compiler);
        }

        File testFile = resolveTestFile(fileArg);
        Optional<DriverInfo> driver = discoverDriver(testFile);

        int version =
                versionOverride != null
                        ? versionOverride
                        : driver.map(d -> d.version).orElse(Context.VERSION_ES6);

        System.out.println("Test: " + describePath(testFile));
        if (driver.isPresent()) {
            DriverInfo d = driver.get();
            System.out.println(
                    "  driver:   "
                            + d.className
                            + (d.version != Context.VERSION_1_8
                                    ? " (@LanguageVersion " + versionName(version) + ")"
                                    : ""));
        } else {
            System.out.println(
                    "  driver:   none found (no @RhinoTest class references this file);"
                            + " using "
                            + versionName(version)
                            + " (override with --version)");
        }
        System.out.println("  version: " + versionName(version));

        int passed = 0;
        int failed = 0;
        for (EvaluationMethod method : methods) {
            VariantResult result = runVariant(method, version, testFile, verbose);
            System.out.printf("[%s] %s%n", methodName(method), result.ok() ? "PASS" : "FAIL");
            if (result.detail() != null) {
                for (String line : result.detail().split("\n")) {
                    System.out.println("    " + line);
                }
            }
            if (result.ok()) {
                passed++;
            } else {
                failed++;
            }
        }

        System.out.printf("%n%d variant(s) passed, %d failed%n", passed, failed);
        return failed == 0 ? 0 : 1;
    }

    private static EvaluationMethod parseMode(String name) {
        return switch (name) {
            case "interpreted" -> EvaluationMethod.Interpreter;
            case "compiled" -> EvaluationMethod.Compiler;
            default ->
                    throw new IllegalArgumentException(
                            "unknown mode: " + name + " (expected interpreted or compiled)");
        };
    }

    private static int parseVersion(String name) {
        return switch (name) {
            case "1.8", "es5" -> Context.VERSION_1_8;
            case "es6", "default-es6" -> Context.VERSION_ES6;
            case "default" -> Context.VERSION_DEFAULT;
            default -> {
                try {
                    yield Integer.parseInt(name);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException(
                            "unknown version: "
                                    + name
                                    + " (expected 1.8, es6, default, or an integer)");
                }
            }
        };
    }

    private static String versionName(int version) {
        if (version == Context.VERSION_1_8) {
            return "1.8";
        }
        if (version == Context.VERSION_ES6) {
            return "ES6";
        }
        if (version == Context.VERSION_DEFAULT) {
            return "default";
        }
        return String.valueOf(version);
    }

    private static String methodName(EvaluationMethod method) {
        return method == EvaluationMethod.Interpreter ? "interpreted" : "compiled";
    }

    private static File resolveTestFile(String arg) {
        Path asGiven = Path.of(arg);
        if (Files.isRegularFile(asGiven)) {
            return asGiven.toAbsolutePath().normalize().toFile();
        }
        Path candidate = jstestsDir().resolve(arg);
        if (Files.isRegularFile(candidate)) {
            return candidate.toAbsolutePath().normalize().toFile();
        }
        throw new IllegalArgumentException(
                "cannot find test file '"
                        + arg
                        + "' (tried it as given and under "
                        + jstestsDir()
                        + ")");
    }

    private static String describePath(File testFile) {
        Path path = testFile.toPath();
        try {
            Path rel = jstestsDir().relativize(path);
            if (!rel.getName(0).toString().startsWith("..")) {
                return rel + "  [" + path + "]";
            }
        } catch (IllegalArgumentException e) {
            // not under the jstests directory
        }
        return path.toString();
    }

    /**
     * The tests/testsrc/jstests directory, located relative to the well-known assert.js. Always
     * absolute, so that it can be relativized against resolved (absolute) test file paths.
     */
    static Path jstestsDir() {
        return Path.of(TestSource.resolve("testsrc/assert.js"))
                .toAbsolutePath()
                .normalize()
                .getParent()
                .resolve("jstests");
    }

    /**
     * Finds the Java test class that drives this file via {@code @RhinoTest}, if any, along with
     * its {@code @LanguageVersion} (defaulting to VERSION_1_8, as ScriptTestsBase does). Scanning
     * the sources makes the tool match CI behavior without any configuration. Visible for testing.
     */
    static Optional<DriverInfo> discoverDriver(File testFile) {
        String rel;
        try {
            rel = jstestsDir().relativize(testFile.toPath()).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }

        String target = "testsrc/jstests/" + rel;

        for (Path sourceRoot : javaSourceRoots()) {
            if (!Files.isDirectory(sourceRoot)) {
                continue;
            }
            try (var paths = Files.walk(sourceRoot)) {
                List<Path> javaFiles = paths.filter(p -> p.toString().endsWith(".java")).toList();
                for (Path javaFile : javaFiles) {
                    String content;
                    try (Reader reader = new FileReader(javaFile.toFile())) {
                        content = Kit.readReader(reader);
                    } catch (IOException e) {
                        continue;
                    }
                    String className =
                            javaFile.getFileName().toString().replaceFirst("\\.java$", "");
                    Optional<DriverInfo> driver = findDriverInContent(content, className, target);
                    if (driver.isPresent()) {
                        return driver;
                    }
                }
            } catch (IOException e) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the driver info if {@code content} contains a {@code @RhinoTest} annotation
     * referencing {@code targetPath}, along with its {@code @LanguageVersion} (defaulting to
     * VERSION_1_8, as ScriptTestsBase does). Visible for testing.
     */
    static Optional<DriverInfo> findDriverInContent(
            String content, String className, String targetPath) {
        if (!content.contains("@RhinoTest")) {
            return Optional.empty();
        }
        Pattern targetPattern =
                Pattern.compile(
                        "@RhinoTest\\s*\\(\\s*(?:value\\s*=\\s*)?\""
                                + Pattern.quote(targetPath)
                                + "\"");
        Matcher m = targetPattern.matcher(content);
        if (!m.find()) {
            return Optional.empty();
        }
        int version = Context.VERSION_1_8;
        Matcher v = LANGUAGE_VERSION_ANNOTATION.matcher(content);
        if (v.find()) {
            version = parseAnnotatedVersion(v.group(1));
        }
        return Optional.of(new DriverInfo(className, version));
    }

    private static List<Path> javaSourceRoots() {
        // Under `bazel run` the working directory is the runfiles root, natively it is usually
        // the repository root or the tests directory.
        List<Path> roots = new ArrayList<>();
        roots.add(Path.of("tests/src/test/java"));
        roots.add(Path.of("src/test/java"));
        return roots;
    }

    /** Visible for testing. */
    static int parseAnnotatedVersion(String expression) {
        String expr = expression.trim();
        if (expr.contains("VERSION_ES6")) {
            return Context.VERSION_ES6;
        }
        if (expr.contains("VERSION_1_8")) {
            return Context.VERSION_1_8;
        }
        if (expr.contains("VERSION_DEFAULT")) {
            return Context.VERSION_DEFAULT;
        }
        try {
            return Integer.parseInt(expr);
        } catch (NumberFormatException e) {
            return Context.VERSION_1_8;
        }
    }

    private static VariantResult runVariant(
            EvaluationMethod method, int version, File testFile, boolean verbose) {
        try (Context cx = Context.enter()) {
            cx.setEvaluationMethod(method);
            cx.setLanguageVersion(version);

            Global global = new Global(cx);
            global.setFileLoadPrefix(TestSource.getPrefix());
            loadNatives(global);

            TopLevel scope = TopLevel.createIsolate(global);

            Object result;
            try (Reader reader = new FileReader(testFile)) {
                result = cx.evaluateReader(scope, reader, testFile.getPath(), 1, null);
            }

            if (!"success".equals(result)) {
                return VariantResult.fail(
                        "Expected the script to evaluate to \"success\", got: "
                                + (result == Undefined.instance
                                        ? "undefined"
                                        : ScriptRuntime.toString(result)));
            }
            return VariantResult.pass();
        } catch (JavaScriptException ex) {
            return VariantResult.fail(
                    String.format("%s%n%s", ex.getMessage(), ex.getScriptStackTrace()));
        } catch (TestFailureException ex) {
            return VariantResult.fail(ex.getMessage());
        } catch (RhinoException ex) {
            return VariantResult.fail(describe(ex, verbose));
        } catch (RuntimeException | AssertionError ex) {
            return VariantResult.fail(describe(ex, verbose));
        } catch (IOException ex) {
            return VariantResult.fail("Error reading " + testFile + ": " + ex.getMessage());
        }
    }

    /**
     * The native helpers that ScriptTestsBase installs for the Promise tests: AbortJS throws a Java
     * exception that can be caught in the test code but not by JavaScript code, while
     * EnqueueMicrotask / PerformMicrotaskCheckpoint control microtask processing.
     */
    private static void loadNatives(VarScope scope) {
        ScriptableObject.putProperty(
                scope,
                "AbortJS",
                new LambdaFunction(
                        scope,
                        "AbortJS",
                        1,
                        (lcx, lscope, localThis, args) -> {
                            assert args.length > 0;
                            throw new TestFailureException(ScriptRuntime.toString(args[0]));
                        }));

        ScriptableObject.putProperty(
                scope,
                "EnqueueMicrotask",
                new LambdaFunction(
                        scope,
                        "EnqueueMicrotask",
                        1,
                        (lcx, lscope, localThis, args) -> {
                            assert args.length > 0;
                            assert args[0] instanceof Callable;
                            lcx.enqueueMicrotask(
                                    () -> ((Callable) args[0]).call(lcx, lscope, localThis, args));
                            return Undefined.instance;
                        }));

        ScriptableObject.putProperty(
                scope,
                "PerformMicrotaskCheckpoint",
                new LambdaFunction(
                        scope,
                        "PerformMicrotaskCheckpoint",
                        0,
                        (lcx, lscope, localThis, args) -> {
                            lcx.processMicrotasks();
                            return Undefined.instance;
                        }));
    }

    private static String describe(Throwable ex, boolean verbose) {
        StringBuilder sb = new StringBuilder();
        sb.append(ex.getClass().getName()).append(": ").append(ex.getMessage());
        if (verbose) {
            java.io.StringWriter sw = new java.io.StringWriter();
            ex.printStackTrace(new java.io.PrintWriter(sw));
            sb.append('\n').append(sw);
        }
        return sb.toString();
    }

    private static void printUsage(java.io.PrintStream out) {
        out.println("Usage: run_jstest [options] <test-file>");
        out.println();
        out.println("Runs a single test from tests/testsrc/jstests, the same way");
        out.println("ScriptTestsBase executes it: with a Global scope so that load() works, in");
        out.println("both interpreted and compiled mode, expecting the script to evaluate to");
        out.println("\"success\".");
        out.println();
        out.println("<test-file>  Path to the test .js or .jstest file. May be relative to the");
        out.println("             jstests directory (e.g. es7-array-includes.js or");
        out.println("             es2023/array-toSorted.js), relative to the current directory,");
        out.println("             or absolute.");
        out.println();
        out.println("Options:");
        out.println("  --mode=MODE        Evaluation mode: interpreted or compiled. May be");
        out.println("                     repeated. Default: both.");
        out.println("  --version=VER      Language version: 1.8, es6, default, or an integer.");
        out.println(
                "                     By default the version is taken from the @LanguageVersion");
        out.println("                     annotation of the @RhinoTest class that drives the file");
        out.println("                     (1.8 if that class has no annotation, ES6 if no class");
        out.println("                     references the file at all).");
        out.println("  -v, --verbose      Print full Java stack traces for unexpected exceptions.");
        out.println("  -h, --help         Show this help.");
        out.println();
        out.println("Exit codes: 0 = all executed variants passed, 1 = at least one failed,");
        out.println("            2 = usage or setup error.");
    }

    record DriverInfo(String className, int version) {}

    private record VariantResult(boolean ok, String detail) {
        static VariantResult pass() {
            return new VariantResult(true, null);
        }

        static VariantResult fail(String detail) {
            return new VariantResult(false, detail);
        }
    }
}
