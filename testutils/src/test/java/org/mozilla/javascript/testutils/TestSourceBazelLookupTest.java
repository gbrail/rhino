package org.mozilla.javascript.testutils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

public class TestSourceBazelLookupTest {

    private static Map<String, String> manifest() {
        Map<String, String> m = new HashMap<>();
        m.put("_main/tests/testsrc/assert.js", "/runfiles/_main/tests/testsrc/assert.js");
        m.put(
                "_main/tests/test262/harness/assert.js",
                "/runfiles/_main/tests/test262/harness/assert.js");
        return m;
    }

    private static Map<String, String> manifestWithoutWorkspace() {
        Map<String, String> m = new HashMap<>();
        m.put("tests/testsrc/assert.js", "/runfiles/_main/tests/testsrc/assert.js");
        m.put("tests/test262/harness/assert.js", "/runfiles/_main/tests/test262/harness/assert.js");
        return m;
    }

    @Test
    public void resolvesWithWorkspaceSet() {
        assertEquals(
                "/runfiles/_main/tests/testsrc/assert.js",
                TestSource.lookup(
                        manifest(), manifestWithoutWorkspace(), "_main", "testsrc/assert.js"));
    }

    @Test
    public void resolvesTestsPathWithWorkspaceSet() {
        assertEquals(
                "/runfiles/_main/tests/test262/harness/assert.js",
                TestSource.lookup(
                        manifest(),
                        manifestWithoutWorkspace(),
                        "_main",
                        "tests/test262/harness/assert.js"));
    }

    // The fallback for when TEST_WORKSPACE is not set, e.g. under `bazel run`
    @Test
    public void resolvesWithoutWorkspace() {
        assertEquals(
                "/runfiles/_main/tests/test262/harness/assert.js",
                TestSource.lookup(
                        manifest(), manifestWithoutWorkspace(), "", "test262/harness/assert.js"));
    }

    @Test
    public void returnsNullWhenMissing() {
        assertNull(
                TestSource.lookup(manifest(), manifestWithoutWorkspace(), "", "nope/missing.js"));
    }
}
