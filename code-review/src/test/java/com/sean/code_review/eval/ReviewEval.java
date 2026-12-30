package com.sean.code_review.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sean.code_review.review.ReviewModel;
import com.sean.code_review.review.ReviewableDiff;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Measures review quality on small changes with one known planted bug each, plus clean ones. The grading is plain
 * code, so the same answers always get the same score.
 */
final class ReviewEval {

    /** A comment this close to the planted line still points a reader at the bug. */
    static final int LINES_OFF = 3;
    private static final int GIVE_UP_AFTER = 2;

    /**
     * @param bugAt text found only on the planted line; null for a clean change
     * @param about what a comment has to mention to count as this bug, as a pattern
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Case(String id, String file, String bugAt, String about, String why) {

        boolean clean() {
            return bugAt == null;
        }

        ReviewableDiff diff() {
            return ReviewableDiff.parse(read(id + ".diff"), 400_000);
        }

        int bugLine() {
            Matcher m = Pattern.compile("(?m)^ *(\\d+) \\+.*" + Pattern.quote(bugAt)).matcher(diff().text());
            if (!m.find()) {
                throw new IllegalStateException(id + ": the planted line is not in the change");
            }
            return Integer.parseInt(m.group(1));
        }

        boolean isAbout(ReviewModel.Finding f) {
            return !clean() && file.equals(f.file())
                    && Pattern.compile(about, Pattern.CASE_INSENSITIVE).matcher(f.comment() + " " + f.suggestion()).find();
        }
    }

    /** @param falseAlarms errors and warnings about something other than the planted bug; suggestions don't count */
    record Grade(Case of, boolean caught, boolean rightLine, List<ReviewModel.Finding> falseAlarms, String noAnswer) {
    }

    record Report(List<Grade> grades) {

        private List<Grade> answered(boolean clean) {
            return grades.stream().filter(g -> g.noAnswer() == null && g.of().clean() == clean).toList();
        }

        long bugs() {
            return answered(false).size();
        }

        long caught() {
            return answered(false).stream().filter(Grade::caught).count();
        }

        long rightLine() {
            return answered(false).stream().filter(Grade::rightLine).count();
        }

        long clean() {
            return answered(true).size();
        }

        long leftAlone() {
            return answered(true).stream().filter(g -> g.falseAlarms().isEmpty()).count();
        }

        long falseAlarms() {
            return grades.stream().mapToLong(g -> g.falseAlarms().size()).sum();
        }

        long noAnswer() {
            return grades.stream().filter(g -> g.noAnswer() != null).count();
        }

        String markdown() {
            StringBuilder out = new StringBuilder("# Review quality\n\n")
                    .append("- Bugs caught: ").append(caught()).append(" of ").append(bugs()).append('\n')
                    .append("- On the right line: ").append(rightLine()).append(" of ").append(bugs()).append('\n')
                    .append("- Clean changes left alone: ").append(leftAlone()).append(" of ").append(clean()).append('\n')
                    .append("- False alarms: ").append(falseAlarms()).append('\n')
                    .append("- No answer: ").append(noAnswer()).append("\n\n| Change | Result |\n|---|---|\n");
            for (Grade g : grades) {
                out.append("| ").append(g.of().id()).append(" | ").append(describe(g)).append(" |\n");
            }
            return out.toString();
        }

        private static String describe(Grade g) {
            if (g.noAnswer() != null) {
                return "no answer: " + g.noAnswer();
            }
            StringBuilder out = new StringBuilder(g.of().clean() ? (g.falseAlarms().isEmpty() ? "left alone" : "")
                    : !g.caught() ? "MISSED: " + g.of().why() : g.rightLine() ? "caught" : "caught, wrong line");
            // a false alarm can also be a real problem nobody planted, so show it for a person to judge
            g.falseAlarms().forEach(f -> out.append(out.isEmpty() ? "" : "; ").append("false alarm at line ")
                    .append(f.line()).append(": ").append(f.comment().replaceAll("\\s+", " ").replace("|", "/")));
            return out.toString();
        }
    }

    static List<Case> cases() {
        try {
            return List.of(new ObjectMapper().readValue(read("cases.json"), Case[].class));
        } catch (IOException e) {
            throw new IllegalStateException("cases.json could not be read", e);
        }
    }

    static Report run(ReviewModel model, List<Case> cases) {
        List<Grade> grades = new ArrayList<>();
        int failuresInARow = 0;
        for (Case c : cases) {
            if (failuresInARow == GIVE_UP_AFTER) {
                grades.add(new Grade(c, false, false, List.of(), "not tried"));
                continue;
            }
            try {
                // exactly what production sends, with no team rules added
                grades.add(grade(c, model.review(c.diff().text(), "")));
                failuresInARow = 0;
            } catch (ReviewModel.ReviewModelException e) {
                grades.add(new Grade(c, false, false, List.of(), e.getMessage()));
                failuresInARow++;
            }
        }
        return new Report(grades);
    }

    static Grade grade(Case c, ReviewModel.ReviewResult result) {
        List<ReviewModel.Finding> hits = result.findings().stream().filter(c::isAbout).toList();
        boolean rightLine = !hits.isEmpty()
                && hits.stream().anyMatch(f -> Math.abs(f.line() - c.bugLine()) <= LINES_OFF);
        List<ReviewModel.Finding> falseAlarms = result.findings().stream()
                .filter(f -> !c.isAbout(f))
                .filter(f -> !"suggestion".equals(f.severity().toLowerCase(Locale.ROOT)))
                .toList();
        return new Grade(c, !hits.isEmpty(), rightLine, falseAlarms, null);
    }

    static String read(String name) {
        try (InputStream in = ReviewEval.class.getResourceAsStream("/eval/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Missing eval file " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private ReviewEval() {
    }
}
