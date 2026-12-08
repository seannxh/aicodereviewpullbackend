package com.sean.code_review;

import com.sean.code_review.review.ReviewableDiff;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReviewableDiffTest {

    private static final String JAVA = """
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -10,3 +10,4 @@ class A {
             int keep = 1;
            -int old = 2;
            +int changed = 2;
            +int added = 3;
             int tail = 4;
            """;
    private static final String LOCK = """
            diff --git a/web/package-lock.json b/web/package-lock.json
            --- a/web/package-lock.json
            +++ b/web/package-lock.json
            @@ -1 +1 @@
            -a
            +b
            """;

    @Test
    void numbersNewFileLinesAndKnowsWhichCanBeCommentedOn() {
        ReviewableDiff diff = ReviewableDiff.parse(JAVA, 10_000);

        assertTrue(diff.text().contains("    11 +int changed = 2;"));
        assertTrue(diff.canComment("src/A.java", 10));
        assertTrue(diff.canComment("src/A.java", 13));
        assertFalse(diff.canComment("src/A.java", 14));
        assertFalse(diff.canComment("src/Other.java", 11));
    }

    @Test
    void leavesOutGeneratedFilesAndSaysSo() {
        ReviewableDiff diff = ReviewableDiff.parse(JAVA + LOCK, 10_000);

        assertFalse(diff.text().contains("package-lock"));
        assertEquals("web/package-lock.json (generated)", diff.skipped().get(0));
    }

    @Test
    void skipsWholeFilesOverTheBudgetInsteadOfTruncating() {
        ReviewableDiff diff = ReviewableDiff.parse(JAVA, 20);

        assertTrue(diff.isEmpty());
        assertEquals("src/A.java (too large)", diff.skipped().get(0));
    }
}
