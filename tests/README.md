# Running tests

```
./gradlew test
```
Runs the MozillaSuiteTest, the Test262Suite if installed, and many other tests.
Results can be found in the various "...build/reports/tests" subdirectories of each module.

## Running the official ECMAScript Test Suite (test262)
The Rhino test source contains logic to additionally run the official [ECMAScript Test Suite](https://github.com/tc39/test262).
In order to do so, the test suite first needs to be fetched, by running the following commands:
```
git submodule init
git submodule update
```

After doing so, the `./gradlew test` command will also execute all tests that are part of the official ECMAScript Test Suite

As Rhino isn't 100% compliant with the latest ECMAScript standard, there is a mechanism to define which tests to run/skip,
through the [test262.properties](test262.properties) file, the format of which is discussed in the [test262.properties format](#test262.properties-format) section

Because `test262` is an unmodified submodule, harness files it contains cannot be edited in place. When a harness file
uses syntax Rhino does not support, a local replacement is kept in
[testsrc/test262-harness-overrides](testsrc/test262-harness-overrides) and loaded instead; the mapping lives in
`Test262SuiteTest.HARNESS_OVERRIDES`. Currently this covers `atomicsHelper.js`, whose `safeBroadcastAsync` is written
with explicit Promise chaining rather than async/await.

The suite also implements the `$262.agent` host API (`AsyncAgentHost`, with the `$262` object
itself in `Test262Support`): each agent runs its script on a dedicated thread with its own realm,
coordinating with the test through broadcast `SharedArrayBuffer`s and string reports. The agent
realms receive the harness `sta.js` through the host's realm-initializer hook. This lets
agent-based concurrency tests (e.g. the Atomics wait/notify tests) run.

## Running a specific TestSuite
```
./gradlew test --tests org.mozilla.javascript.tests.Test262SuiteTest
```

## Running a single test
Two development tools run individual tests without executing the whole suite. Each can be
invoked through `bazel run` via its shell script (the first invocation builds the target, later
ones start quickly) or as a Gradle task:
```
./gradlew :tests:runTest262 --args="<test-file> [options]"
./gradlew :tests:runJstest --args="<test-file> [options]"
```

### A single test262 test
Use `run_test262` to diagnose an individual test262 failure:
```
./tests/run_test262.sh built-ins/Array/from/calling-from-valid-1-noStrict.js
```
The path may be relative to the test262 `test` directory (as in `test262.properties`), relative
to the current directory, or absolute. The tool runs the test exactly the way `Test262SuiteTest`
does (interpreted and compiled, strict and non-strict, subject to the test's flags) and reports
whether the test is expected to fail according to `test262.properties`. See `--help` for options
(`--mode`, `--strict`, `--non-strict`, `--force`, `-v`). Under the hood the shell script runs
`bazel run //tests:run_test262`; the Gradle task runs the same `RunTest262` main class and also
honors `-Dtest262properties` to point at an alternative properties file.

### A single jstests script
Use `run_jstest` to run any test from the `testsrc/jstests` hierarchy:
```
./tests/run_jstest.sh es7-array-includes.js
./tests/run_jstest.sh es2023/array-toSorted.js
```
The path may be relative to the jstests directory, relative to the current directory, or
absolute. The tool runs the script the same way `ScriptTestsBase` does: in a `Global` scope so
that `load()` works, in both interpreted and compiled mode, expecting the script to evaluate to
`"success"`. The language version is taken from the `@LanguageVersion` annotation of the
`@RhinoTest` class that drives the file (1.8 if that class has no annotation, ES6 if no class
references the file at all), overridable with `--version`.
Note that scripts driven by custom Java classes (rather than `ScriptTestsBase`) may need setup
that only those classes provide. See `--help` for options (`--mode`, `--version`, `-v`).
Under the hood the shell script runs `bazel run //tests:run_jstest`; the Gradle task runs the
same `RunJsTest` main class.

Both tools exit 0 when all executed variants pass, 1 when at least one fails, and 2 on usage
or setup errors; run as Gradle tasks, any non-zero exit fails the build.

## test262.properties format
The [test262.properties](test262.properties) file is used to specify which tests from the official ECMAScript Test Suite to include/exclude,
so that the test suite can pass even though Rhino is not yet 100% standards compliant

The [test262.properties](test262.properties) file:
- lists the subfolders of the [test262](../test262) folder to include or exclude when running tests
- lists the .js test files that are expected to fail per (sub)folder

**Basics**
```
built-ins/Array <- include all the tests in the test262/built-ins/Array folder
    length/define-own-prop-length-coercion-order-set.js <- but expect that this test fails
```
If `built-ins/Array/length/define-own-prop-length-coercion-order-set.js` indeed fails, it wont fail the test suite. If it passes, this will be logged while running the test suite

**Skipping entire folders**
```
~built-ins/decodeURI
    name.js
    S15.1.3.1_A2.4_T1.js
    S15.1.3.1_A5.2.js
```
Toplevel folders can be prefixed with a `~` to mark the folder to be skipped entirely, for example because it contains all tests for a feature not yet supported by Rhino or because running the tests take a long time.
Any files listed for a skipped folder will be skipped as well.

**Expecting all files in a (sub)folder to fail**
```
built-ins/Array <-- topLevel folder
    prototype/flatMap <-- subfolder under topLevel folder
```
If all files in a subfolder below a topLevel folderare expected to fail, instead of listing all files explicitly, just the path of the folder needs to be included under the topLevel folder

**Comments**
The test262.properties file uses the Java Properties format, with the folder/.js file paths being the property key. The value of each 'property' can be used to store a comment
```
~built-ins/Array All tests on the built-in Array class
    prototype/flatMap haven't gotten around to implementing flatMap yet
```

A Java Properties file can also have entire lines as comments, by prefixing the line with either `!` or `#`.
While the test262.properties file does support this (because it is a Java Properties file), such line comments will be
lost when (re)generating the test262.properties file!

## Updating the test262.properties file
While the [test262.properties](test262.properties) file could be manually updated, the tooling also comes with a mechanism to
(re)generate the file based on the current revision of the test262 submodule and the results of running
the Test262SuiteTest in both interpreted and compiled mode, and with strict mode on and off.

(Note that the logic to build and organize regenerating this file seems dependent on Java version -- it may be 
helpful to make sure that Java 11 is the first JVM in your path before trying this if the result seems
very unusual.)

```
RHINO_TEST_JAVA_VERSION=11 ./gradlew test --tests org.mozilla.javascript.tests.Test262SuiteTest --rerun-tasks -DupdateTest262properties [-Dtest262properties=testsrc/myOwn.properties]
```
The .properties file generation can be parameterized to affect the output:
- rollup: include only a single line for a subfolder that contains only failing tests
- stats: include stats on the # of failed and total tests
- unsupported: include files containing tests for unsupported features

These defaults can be overridden by specifying a value for the `generateTest262properties` parameter:
- all: rollup, stats and unsupported all true (default)
- none: rollup, stats and unsupported all false
- [rollup][stats][unsupported]: the ones included will be true

Note: the tests must actually run for the .properties file to be updated. If gradle determines that nothing has
changed since the last time the `test` command was run, it won't run the tests. The `--rerun-tasks` argument forces
gradle to run all tests 

## Running the tests from the official ECMAScript Test Suite (test262) in debug mode

You can run the tests in debug mode by setting the `runTest262Debug` property. By default this disables running the tests outside the debugger, but that can be overridden by setting `runTest262NonDebug`. For example the following will run the tests in debugger mode:
```
./gradlew test --tests org.mozilla.javascript.tests.Test262SuiteTest -DrunTest262Debug
```
and this will run the tests in all modes
```
./gradlew test --tests org.mozilla.javascript.tests.Test262SuiteTest -DrunTest262Debug -DrunTest262NonDebug
```

## Running specific tests from the official ECMAScript Test Suite (test262)
The default setup for running the test262 test suite is defined in [test262.properties](test262.properties).

Another .properties file to use can be specified using the `test262properties` commandline property
```
./gradlew test --tests org.mozilla.javascript.tests.Test262SuiteTest -Dtest262properties=testsrc/myOwn.properties
```
This allows the creation of a custom .properties file containing for example just the tests for one specific feature
being implemented, which allows for (quickly) running just the tests for that specific feature
