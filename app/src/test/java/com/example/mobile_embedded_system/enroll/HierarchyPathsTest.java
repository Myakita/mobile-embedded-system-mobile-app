package com.example.mobile_embedded_system.enroll;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HierarchyPathsTest {

    @Test
    public void validRelativePaths() {
        assertTrue(HierarchyPaths.isValidRelative(""));
        assertTrue(HierarchyPaths.isValidRelative("21A0"));
        assertTrue(HierarchyPaths.isValidRelative("21A0/3B00/x_y-1"));
        assertTrue(HierarchyPaths.isValidRelative("a/b/c/d/e/f/g/h"));
    }

    @Test
    public void invalidRelativePaths() {
        String[] bad = {null, "/", "/a", "a/", "a//b", " a", "a b", "a/+", "#", "a/#", "../a", "a/..", ".", "я",
                "a/b/c/d/e/f/g/h/i", "0123456789012345678901234567890123"};
        for (String path : bad) {
            assertFalse("путь: " + path, HierarchyPaths.isValidRelative(path));
        }
    }

    @Test
    public void escapeAttemptsAreNamedSeparately() {
        assertTrue(HierarchyPaths.escapesSubtree("/abs"));
        assertTrue(HierarchyPaths.escapesSubtree("../x"));
        assertTrue(HierarchyPaths.escapesSubtree("a/../x"));
        assertTrue(HierarchyPaths.escapesSubtree("."));
        assertFalse(HierarchyPaths.escapesSubtree("a b"));
        assertFalse(HierarchyPaths.escapesSubtree("21A0/3B00"));
    }

    @Test
    public void joinSkipsEmptyPartsAndTrimsBaseSlashes() {
        assertEquals("7F10/21A0", HierarchyPaths.join("7F10", "21A0"));
        assertEquals("7F10", HierarchyPaths.join("7F10", ""));
        assertEquals("21A0", HierarchyPaths.join("", "21A0"));
        assertEquals("7F10/21A0", HierarchyPaths.join("/7F10/", "21A0"));
        assertEquals("", HierarchyPaths.join(null, ""));
    }

    @Test
    public void properPrefixIsStrict() {
        assertTrue(HierarchyPaths.isProperPrefix("a", "a/b"));
        assertTrue(HierarchyPaths.isProperPrefix("", "a"));
        assertFalse(HierarchyPaths.isProperPrefix("a", "a"));
        assertFalse(HierarchyPaths.isProperPrefix("a", "ab"));
        assertFalse(HierarchyPaths.isProperPrefix("", ""));
        assertEquals(0, HierarchyPaths.depth(""));
        assertEquals(3, HierarchyPaths.depth("a/b/c"));
    }
}
