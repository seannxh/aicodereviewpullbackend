package com.sean.code_review.eval;

import com.sean.code_review.eval.ReviewEval.Case;
import com.sean.code_review.eval.ReviewEval.Report;
import com.sean.code_review.review.ReviewModel;
import com.sean.code_review.review.ReviewModel.Finding;
import com.sean.code_review.review.ReviewModel.ReviewResult;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the cases and the grading with made-up reviewers. No Claude call. */
class ReviewEvalTest {

    private static final List<Case> CASES = ReviewEval.cases();
    private static final int BUGS = (int) CASES.stream().filter(c -> !c.clean()).count();
    private static final int CLEAN = CASES.size() - BUGS;

    /** Finds which case a change belongs to, then answers with it. */
    private static ReviewModel reviewer(java.util.function.Function<Case, List<Finding>> answer) {
        return (diff, instructions) -> new ReviewResult("s", answer.apply(
                CASES.stream().filter(c -> c.diff().text().equals(diff)).findFirst().orElseThrow()));
    }

    /** The reason, with a word from the pattern so it counts as being about the bug. */
    private static Finding finding(Case c, int line) {
        return new Finding(c.file(), line, "error", c.why() + " " + c.about(), "");
    }

    @Test
    void everyCaseIsUsable() {
        assertEquals(15, BUGS);
        assertEquals(6, CLEAN);
        assertEquals(CASES.size(), new HashSet<>(CASES.stream().map(Case::id).toList()).size());
        for (Case c : CASES) {
            assertTrue(c.diff().skipped().isEmpty(), c.id());
            assertFalse(c.diff().isEmpty(), c.id());
            if (!c.clean()) {
                assertTrue(c.diff().canComment(c.file(), c.bugLine()), c.id());
            }
        }
    }

    @Test
    void aPerfectReviewerGetsFullMarks() {
        Report r = ReviewEval.run(reviewer(c -> c.clean() ? List.of() : List.of(finding(c, c.bugLine()))), CASES);

        assertEquals(BUGS, r.caught());
        assertEquals(BUGS, r.rightLine());
        assertEquals(CLEAN, r.leftAlone());
        assertEquals(0, r.falseAlarms());
        assertTrue(r.markdown().contains("Bugs caught: 15 of 15"));
    }

    @Test
    void aSilentReviewerCatchesNothing() {
        Report r = ReviewEval.run(reviewer(c -> List.of()), CASES);

        assertEquals(0, r.caught());
        assertEquals(CLEAN, r.leftAlone());
        assertTrue(r.markdown().contains("MISSED: Every phone number is deleted"));
    }

    @Test
    void theRightBugOnTheWrongLineIsCaughtButNotOnTheRightLine() {
        Report r = ReviewEval.run(reviewer(c -> c.clean() ? List.of() : List.of(finding(c, c.bugLine() + 40))), CASES);

        assertEquals(BUGS, r.caught());
        assertEquals(0, r.rightLine());
    }

    @Test
    void complainingAboutEverythingIsNotRewarded() {
        Report r = ReviewEval.run(reviewer(c -> List.of(
                new Finding(c.file(), 1, "warning", "Zzz", ""),
                new Finding(c.file(), 1, "suggestion", "Zzz", ""))), CASES);

        assertEquals(0, r.caught());
        assertEquals(0, r.leftAlone());
        // one per case: suggestions are not alarms
        assertEquals(CASES.size(), r.falseAlarms());
    }

    @Test
    void itStopsAskingWhenTheServiceKeepsFailing() {
        AtomicInteger calls = new AtomicInteger();
        Report r = ReviewEval.run((diff, instructions) -> {
            calls.incrementAndGet();
            throw new ReviewModel.ReviewModelException("out of credit");
        }, CASES);

        assertEquals(2, calls.get());
        assertEquals(CASES.size(), r.noAnswer());
        assertEquals(0, r.bugs());
    }
}
