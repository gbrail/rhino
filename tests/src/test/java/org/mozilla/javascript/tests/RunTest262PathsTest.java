package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.testutils.TestSource;

public class RunTest262PathsTest {

    @Test
    public void compareTestFilesIsDeterministicAcrossPermutations() {
        File parent = new File("/t/built-ins/Array/c.js");
        File parentFirst = new File("/t/built-ins/Array/a.js");
        File subdirectory = new File("/t/built-ins/Array/sub/b.js");

        // Files in subdirectories sort before files in the parent directory
        assertTrue(Test262SuiteTest.compareTestFiles(subdirectory, parentFirst) < 0);
        // Otherwise alphabetically, case-insensitively
        assertTrue(Test262SuiteTest.compareTestFiles(parentFirst, parent) < 0);

        List<File> shuffled1 = new ArrayList<>(List.of(parent, subdirectory, parentFirst));
        List<File> shuffled2 = new ArrayList<>(List.of(parentFirst, parent, subdirectory));
        shuffled1.sort(Test262SuiteTest::compareTestFiles);
        shuffled2.sort(Test262SuiteTest::compareTestFiles);
        assertEquals(shuffled1, shuffled2);
    }

    @Test
    public void test262TestDirIsAbsoluteAndContainsTests() {
        Path dir = RunTest262.test262TestDir();
        assertTrue(dir.isAbsolute());
        assertTrue(Files.isDirectory(dir.resolve("built-ins")));
    }

    @Test
    public void atomicsHelperResolvesToRhinoCompatibleOverride() throws Exception {
        String path = Test262SuiteTest.resolveHarnessPath("atomicsHelper.js");
        assertTrue(path.contains("test262-harness-overrides"));
        String content = Files.readString(Path.of(path));
        assertFalse(content.contains("async function"));
        // Regression test: the upstream file fails to compile at the async function.
        try (Context cx = Context.enter()) {
            cx.setLanguageVersion(Context.VERSION_ECMASCRIPT);
            cx.compileString(content, "atomicsHelper.js", 1, null);
        }
    }

    @Test
    public void harnessWithoutOverrideFallsBackToTest262Tree() {
        String expected = TestSource.resolveDirectory("test262/harness/assert.js") + "/assert.js";
        assertEquals(expected, Test262SuiteTest.resolveHarnessPath("assert.js"));
    }
}
