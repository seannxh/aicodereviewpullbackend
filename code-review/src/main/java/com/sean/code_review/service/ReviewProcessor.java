package com.sean.code_review.service;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.review.ReviewModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Instant;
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

    public ReviewProcessor(ReviewRepository reviews, ReviewCommentRepository comments, GitHubClient github,
                           GitHubAppAuthService appAuth, ReviewModel model) {
        this.reviews = reviews;
        this.comments = comments;
        this.github = github;
        this.appAuth = appAuth;
        this.model = model;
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
        String diff = github.diff(review.getRepoFullName(), review.getPrNumber(), token);
        if (diff == null || diff.isBlank()) {
            review.setSummary("There are no changes to review.");
            return;
        }
        ReviewModel.ReviewResult result = model.review(diff);
        review.setSummary(result.summary());

        List<ReviewComment> found = comments.saveAll(result.findings().stream().map(f -> toComment(review, f)).toList());
        if (!found.isEmpty()) {
            postToGitHub(review, found, token);
        }
    }

    private void postToGitHub(Review review, List<ReviewComment> found, String token) {
        String repo = review.getRepoFullName();
        String header = "AI review found " + found.size() + (found.size() == 1 ? " issue." : " issues.");
        List<GitHubClient.InlineComment> inline = found.stream()
                .filter(c -> c.getLineNumber() != null && !c.getFilePath().isBlank())
                .map(c -> new GitHubClient.InlineComment(c.getFilePath(), c.getLineNumber(), format(c)))
                .toList();

        if (!github.createReview(repo, review.getPrNumber(), review.getHeadSha(), header, inline, token)) {
            // GitHub rejects the whole review if one line is outside the diff: fall back to a summary comment
            StringBuilder body = new StringBuilder(header).append('\n');
            found.forEach(c -> body.append("\n**`").append(c.getFilePath()).append(':').append(c.getLineNumber())
                    .append("`**\n").append(format(c)).append('\n'));
            github.createReview(repo, review.getPrNumber(), review.getHeadSha(), body.toString(), List.of(), token);
        }
        found.forEach(c -> c.setPostedToGithub(true));
        comments.saveAll(found);
    }

    private String resolveToken(Review review, String userToken) throws Exception {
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
                review.getPrNumber(), userMessage, e.getClass().getSimpleName());
    }
}
