package com.sean.code_review.review;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A unified diff prepared for review.
 *
 * @param text     diff with new-file line numbers added, so the model can cite lines exactly
 * @param lines    per file, the new-file line numbers GitHub will accept inline comments on
 * @param skipped  files left out (generated, binary, or over the size budget) and why
 */
public record ReviewableDiff(String text, Map<String, Set<Integer>> lines, List<String> skipped) {

    private static final Pattern HUNK = Pattern.compile("^@@ -\\d+(?:,\\d+)? \\+(\\d+)(?:,\\d+)? @@.*");
    private static final Pattern GENERATED = Pattern.compile(
            "(^|/)(package-lock\\.json|yarn\\.lock|pnpm-lock\\.yaml|poetry\\.lock|Cargo\\.lock)$"
                    + "|\\.min\\.(js|css)$|\\.map$|(^|/)(dist|build|node_modules|static/assets)/");

    public boolean isEmpty() {
        return text.isBlank();
    }

    public boolean canComment(String file, int line) {
        return lines.getOrDefault(file, Set.of()).contains(line);
    }

    public static ReviewableDiff parse(String diff, int maxChars) {
        StringBuilder text = new StringBuilder();
        Map<String, Set<Integer>> lines = new LinkedHashMap<>();
        List<String> skipped = new ArrayList<>();

        for (String section : diff.split("(?m)^(?=diff --git )")) {
            if (section.isBlank()) {
                continue;
            }
            String[] rows = section.split("\n");
            String path = pathOf(rows);
            if (GENERATED.matcher(path).find()) {
                skipped.add(path + " (generated)");
                continue;
            }
            Set<Integer> commentable = new TreeSet<>();
            String annotated = annotate(rows, commentable);
            if (commentable.isEmpty()) {
                skipped.add(path + " (no added or changed lines)");
            } else if (text.length() + annotated.length() > maxChars) {
                // never cut a file in half: leave it out and say so
                skipped.add(path + " (too large)");
            } else {
                text.append(annotated);
                lines.put(path, commentable);
            }
        }
        return new ReviewableDiff(text.toString(), lines, skipped);
    }

    private static String pathOf(String[] rows) {
        for (String row : rows) {
            if (row.startsWith("+++ b/")) {
                return row.substring(6).strip();
            }
        }
        // deletions and binary files have no "+++ b/" line
        String header = rows[0];
        int b = header.lastIndexOf(" b/");
        return b >= 0 ? header.substring(b + 3).strip() : header.strip();
    }

    private static String annotate(String[] rows, Set<Integer> commentable) {
        StringBuilder out = new StringBuilder();
        int line = 0;
        boolean inHunk = false;
        for (String row : rows) {
            Matcher hunk = HUNK.matcher(row);
            if (hunk.matches()) {
                line = Integer.parseInt(hunk.group(1));
                inHunk = true;
                out.append(row).append('\n');
            } else if (!inHunk) {
                out.append(row).append('\n');
            } else if (row.startsWith("-") || row.startsWith("\\")) {
                out.append("       ").append(row).append('\n');
            } else {
                commentable.add(line);
                out.append(String.format("%6d %s%n", line++, row));
            }
        }
        return out.toString();
    }
}
