package org.mozilla.javascript.tests;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

public class RunTest262PathsTest {

    @Test
    public void test262TestDirIsAbsoluteAndContainsTests() {
        Path dir = RunTest262.test262TestDir();
        assertTrue(dir.isAbsolute());
        assertTrue(Files.isDirectory(dir.resolve("built-ins")));
    }
}
