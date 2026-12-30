package com.sean.code_review.eval;

import com.sean.code_review.review.ClaudeReviewModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The real measurement: one paid Claude call per case. Its name keeps it out of normal test runs, and it does nothing
 * without -Deval.paid=yes. See "Measuring review quality" in the README.
 */
class PaidReviewEval {

    @Test
    @EnabledIfSystemProperty(named = "eval.paid", matches = "yes")
    void scoreTheRealReviewer() throws Exception {
        String key = System.getenv("CLAUDE_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("Set CLAUDE_API_KEY first");
        }
        String chosen = System.getenv("CLAUDE_MODEL");
        String model = chosen == null || chosen.isBlank() ? "claude-opus-5-5" : chosen;

        String report = "Model: " + model + "\n\n"
                + ReviewEval.run(new ClaudeReviewModel(key, "https://api.anthropic.com", model), ReviewEval.cases()).markdown();

        System.out.println(report);
        Files.writeString(Path.of("target", "review-eval.md"), report);
    }
}
