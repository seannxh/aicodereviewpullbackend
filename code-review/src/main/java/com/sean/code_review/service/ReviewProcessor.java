package com.sean.code_review.service;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.review.ReviewModel;
import com.sean.code_review.review.ReviewableDiff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Runs one review in the background. Never logs source code or model output. */
@Service
public class ReviewProcessor {

    private static final Logger log = LoggerFactory.getLogger(ReviewProcessor.class);
    private static final Set<String> SEVERITIES = Set.of("error", "warning", "suggestion");

    private final ReviewRepository reviews;
    private final ReviewCommentRepository comments;
    private final GitHubClient github;
    private final GitHubAppAuthService appAuth;
    private final ReviewModel model;
    private final AppProperties app;

    public ReviewProcessor(ReviewRepository reviews, ReviewCommentRepository comments, GitHubClient github,
                           GitHubAppAuthService appAuth, ReviewModel model, AppProperties app) {
        this.reviews = reviews;
        this.comments = comments;
        this.github = github;
        this.appAuth = appAuth;
        this.model = model;
        this.app = app;
    }

    /** @param userToken the requester's own GitHub token for manual reviews; null for webhooks */
    @Async("reviewExecutor")
    public void process(String reviewId, String userToken) {
        Review review = reviews.findById(reviewId).orElseThrow();
        review.setStatus(ReviewStatus.PROCESSING);
        review = reviews.save(review);
        try {
            run(review, resolveToken(review, userToken));
            review.setStatus(ReviewStatus.COMPLETE);
        } catch (GitHubException | ReviewModel.ReviewModelException e) {
            fail(review, e.getMessage(), e);
        } catch (Exception e) {
            fail(review, "The review could not be completed", e);
        }
        review.setCompletedAt(Instant.now());
        reviews.save(review);
    }

    private void run(Review review, String token) {
        String raw = github.diff(review.getRepoFullName(), review.getPrNumber(), token);
        ReviewableDiff diff = ReviewableDiff.parse(raw == null ? "" : raw, app.maxDiffChars());
        if (diff.isEmpty()) {
            review.setSummary(withSkipped("There is nothing to review in this change.", diff));
            return;
        }
        ReviewModel.ReviewResult result = model.review(diff.text());
        review.setSummary(withSkipped(result.summary(), diff));

        List<ReviewComment> found = comments.saveAll(result.findings().stream().map(f -> toComment(review, f)).toList());
        postToGitHub(review, diff, found, token);
    }

    /** One review per run: findings on changed lines go inline, the rest are listed in the body. */
    private void postToGitHub(Review review, ReviewableDiff diff, List<ReviewComment> found, String token) {
        String repo = review.getRepoFullName();
        String header = review.getSummary() + "\n\n**" + (found.isEmpty() ? "No issues found."
                : found.size() + (found.size() == 1 ? " issue found." : " issues found.")) + "**";

        List<GitHubClient.InlineComment> inline = new ArrayList<>();
        List<ReviewComment> elsewhere = new ArrayList<>();
        for (ReviewComment c : found) {
            if (c.getLineNumber() != null && diff.canComment(c.getFilePath(), c.getLineNumber())) {
                inline.add(new GitHubClient.InlineComment(c.getFilePath(), c.getLineNumber(), format(c)));
            } else {
                elsewhere.add(c);
            }
        }

        if (!github.createReview(repo, review.getPrNumber(), review.getHeadSha(), header + list(elsewhere), inline, token)) {
            // the pull request moved on since the diff was read: post everything in the body instead
            github.createReview(repo, review.getPrNumber(), review.getHeadSha(), header + list(found), List.of(), token);
        }
        found.forEach(c -> c.setPostedToGithub(true));
        comments.saveAll(found);
    }

    private static String list(List<ReviewComment> items) {
        StringBuilder body = new StringBuilder();
        items.forEach(c -> body.append("\n\n**`").append(c.getFilePath())
                .append(c.getLineNumber() == null ? "" : ":" + c.getLineNumber())
                .append("`**\n").append(format(c)));
        return body.toString();
    }

    private static String withSkipped(String summary, ReviewableDiff diff) {
        return diff.skipped().isEmpty() ? summary
                : summary + "\n\nNot reviewed: " + String.join(", ", diff.skipped()) + ".";
    }

    private String resolveToken(Review review, String userToken) {
        try {
            return installationOrUserToken(review, userToken);
        } catch (GitHubException e) {
            throw e;
        } catch (Exception e) {
            log.warn("GitHub App sign-in failed: {}", causes(e));
            throw new GitHubException("Could not sign in as the GitHub App. Check GITHUB_APP_ID and "
                    + "GITHUB_PRIVATE_KEY on the server.", 401);
        }
    }

    private String installationOrUserToken(Review review, String userToken) throws Exception {
        Long installation = review.getInstallationId();
        if (installation == null) {
            installation = appAuth.findInstallationId(review.getRepoFullName()).orElse(null);
        }
        if (installation != null) {
            return appAuth.getInstallationToken(installation);
        }
        if (userToken == null) {
            throw new GitHubException("The GitHub App is not installed on this repository", 404);
        }
        return userToken;
    }

    private static ReviewComment toComment(Review review, ReviewModel.Finding f) {
        ReviewComment c = new ReviewComment();
        c.setReview(review);
        c.setFilePath(f.file() == null ? "" : f.file());
        c.setLineNumber(f.line() > 0 ? f.line() : null);
        String severity = f.severity() == null ? "" : f.severity().toLowerCase(Locale.ROOT);
        c.setSeverity(SEVERITIES.contains(severity) ? severity : "suggestion");
        c.setComment(f.comment());
        c.setSuggestion(f.suggestion());
        return c;
    }

    static String format(ReviewComment c) {
        String icon = switch (c.getSeverity()) {
            case "error" -> "🔴";
            case "warning" -> "🟡";
            default -> "🔵";
        };
        String body = icon + " **" + c.getSeverity().toUpperCase(Locale.ROOT) + "**\n\n" + c.getComment();
        if (c.getSuggestion() != null && !c.getSuggestion().isBlank()) {
            body += "\n\n**Suggestion:** " + c.getSuggestion();
        }
        return body;
    }

    private void fail(Review review, String userMessage, Exception e) {
        review.setStatus(ReviewStatus.FAILED);
        review.setErrorMessage(userMessage);
        log.warn("Review {} of {}#{} failed: {} ({})", review.getId(), review.getRepoFullName(),
                review.getPrNumber(), userMessage, causes(e));
    }

    /** Exception types and where they were thrown. Messages are left out: they can echo keys or source code. */
    private static String causes(Throwable e) {
        StringBuilder out = new StringBuilder();
        for (Throwable t = e; t != null && out.length() < 600; t = t.getCause()) {
            out.append(out.isEmpty() ? "" : " <- ").append(t.getClass().getName());
            if (t.getStackTrace().length > 0) {
                out.append(" at ").append(t.getStackTrace()[0]);
            }
        }
        return out.toString();
    }
}
