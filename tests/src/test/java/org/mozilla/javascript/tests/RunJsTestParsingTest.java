package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.tests.RunJsTest.DriverInfo;

public class RunJsTestParsingTest {

    @Test
    public void findsDriverWithDefaultVersion() {
        String content =
                "@RhinoTest(\"testsrc/jstests/addition.js\")\n"
                        + "public class AdditionTest extends ScriptTestsBase {}";
        DriverInfo driver =
                RunJsTest.findDriverInContent(
                                content, "AdditionTest", "testsrc/jstests/addition.js")
                        .orElseThrow();
        assertEquals("AdditionTest", driver.className());
        assertEquals(Context.VERSION_1_8, driver.version());
    }

    @Test
    public void findsDriverWithEs6Annotation() {
        String content =
                "@RhinoTest(\"testsrc/jstests/es7-array-includes.js\")\n"
                        + "@LanguageVersion(Context.VERSION_ES6)\n"
                        + "public class ES7ArrayIncludesTest extends ScriptTestsBase {}";
        DriverInfo driver =
                RunJsTest.findDriverInContent(
                                content,
                                "ES7ArrayIncludesTest",
                                "testsrc/jstests/es7-array-includes.js")
                        .orElseThrow();
        assertEquals(Context.VERSION_ES6, driver.version());
    }

    @Test
    public void findsDriverWithValueEqualsForm() {
        String content =
                "@RhinoTest(value = \"testsrc/jstests/redefine-properties.js\")\n"
                        + "public class RedefinePropertyTest extends ScriptTestsBase {}";
        assertTrue(
                RunJsTest.findDriverInContent(
                                content,
                                "RedefinePropertyTest",
                                "testsrc/jstests/redefine-properties.js")
                        .isPresent());
    }

    @Test
    public void ignoresOtherFiles() {
        String content =
                "@RhinoTest(\"testsrc/jstests/some-other-test.js\")\n"
                        + "public class OtherTest extends ScriptTestsBase {}";
        assertFalse(
                RunJsTest.findDriverInContent(content, "OtherTest", "testsrc/jstests/addition.js")
                        .isPresent());
    }

    @Test
    public void jstestsDirIsAbsoluteAndContainsKnownFile() {
        Path dir = RunJsTest.jstestsDir();
        assertTrue(dir.isAbsolute());
        assertTrue(Files.isRegularFile(dir.resolve("es7-array-includes.js")));
    }

    @Test
    public void discoversDriverForKnownFile() {
        File testFile = RunJsTest.jstestsDir().resolve("es7-array-includes.js").toFile();
        DriverInfo driver = RunJsTest.discoverDriver(testFile).orElseThrow();
        assertEquals("ES7ArrayIncludesTest", driver.className());
        assertEquals(Context.VERSION_ES6, driver.version());
    }

    @Test
    public void parsesAnnotatedVersions() {
        assertEquals(Context.VERSION_ES6, RunJsTest.parseAnnotatedVersion("Context.VERSION_ES6"));
        assertEquals(Context.VERSION_1_8, RunJsTest.parseAnnotatedVersion("Context.VERSION_1_8"));
        assertEquals(
                Context.VERSION_DEFAULT,
                RunJsTest.parseAnnotatedVersion("Context.VERSION_DEFAULT"));
        assertEquals(170, RunJsTest.parseAnnotatedVersion("170"));
        // Unrecognized expressions fall back to the ScriptTestsBase default
        assertEquals(
                Context.VERSION_1_8, RunJsTest.parseAnnotatedVersion("SomeConstant.VERSION_X"));
    }
}
