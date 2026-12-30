package com.sean.code_review.service;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * The lines around each finding, read from GitHub with the viewer's own token when they open a review.
 * Source code is never stored here.
 */
@Service
public class CodeSnippets {

    private static final int CONTEXT = 3;
    private static final int MAX_FILES = 20;
    private static final int MAX_LINE = 300;

    public record Snippet(int firstLine, List<String> lines) {
    }

    private final GitHubClient github;

    public CodeSnippets(GitHubClient github) {
        this.github = github;
    }

    /** Snippets by comment id. Findings whose file or line can't be read are left out. */
    public Map<String, Snippet> around(Review review, List<ReviewComment> comments, String token) {
        Map<String, Optional<List<String>>> files = new HashMap<>();
        Map<String, Snippet> snippets = new LinkedHashMap<>();
        for (ReviewComment c : comments) {
            String path = c.getFilePath();
            if (c.getLineNumber() == null || c.getLineNumber() < 1 || !isPlainPath(path) || (files.size() >= MAX_FILES && !files.containsKey(path))) {
                continue;
            }
            files.computeIfAbsent(path, p -> read(review, p, token))
                    .filter(lines -> c.getLineNumber() <= lines.size())
                    .ifPresent(lines -> snippets.put(c.getId(), cut(lines, c.getLineNumber())));
        }
        return snippets;
    }

    private Optional<List<String>> read(Review review, String path, String token) {
        try {
            return github.file(review.getRepoFullName(), path, review.getHeadSha(), token).map(text -> text.lines().toList());
        } catch (GitHubException e) {
            // the findings are still useful without the code
            return Optional.empty();
        }
    }

    private static Snippet cut(List<String> lines, int line) {
        int from = Math.max(1, line - CONTEXT);
        int to = Math.min(lines.size(), line + CONTEXT);
        return new Snippet(from, lines.subList(from - 1, to).stream()
                .map(l -> l.length() > MAX_LINE ? l.substring(0, MAX_LINE) + "…" : l)
                .toList());
    }

    /** Paths come from model output, so a path that could climb out of the repository is refused. */
    private static boolean isPlainPath(String path) {
        return path != null && !path.isBlank() && !path.startsWith("/") && !path.contains("\\")
                && Arrays.stream(path.split("/")).noneMatch(s -> s.isEmpty() || s.equals(".") || s.equals(".."));
    }
}
