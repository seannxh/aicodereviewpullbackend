package com.sean.code_review.service;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.model.entity.ReviewerRules;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.repository.ReviewerRulesRepository;
import com.sean.code_review.review.ReviewModel;
import com.sean.code_review.review.ReviewableDiff;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs one review, and picks it up again at the right step if a restart cut it short. Never logs source code or
 * model output.
 */
@Service
public class ReviewProcessor {

    private static final Logger log = LoggerFactory.getLogger(ReviewProcessor.class);
    /** Most serious first. */
    private static final List<String> SEVERITIES = List.of("error", "warning", "suggestion");
    /** How long a review stays with a server that stopped responding. {@link ReviewQueue} renews it well before. */
    static final Duration LEASE = Duration.ofSeconds(90);

    private final ReviewRepository reviews;
    private final ReviewCommentRepository comments;
    private final GitHubClient github;
    private final GitHubAppAuthService appAuth;
    private final ReviewModel model;
    private final ReviewerSwitch reviewer;
    private final ReviewerRulesRepository rules;
    private final AppProperties app;
    private final TransactionTemplate transaction;

    public ReviewProcessor(ReviewRepository reviews, ReviewCommentRepository comments, GitHubClient github,
                           GitHubAppAuthService appAuth, ReviewModel model, ReviewerSwitch reviewer, ReviewerRulesRepository rules,
                           AppProperties app, TransactionTemplate transaction) {
        this.reviews = reviews;
        this.comments = comments;
        this.github = github;
        this.appAuth = appAuth;
        this.model = model;
        this.reviewer = reviewer;
        this.rules = rules;
        this.app = app;
        this.transaction = transaction;
    }

    /** @param userToken the requester's own GitHub token for manual reviews; null for webhooks */
    public void process(String reviewId, String userToken) {
        if (reviews.claim(reviewId, Instant.now().plus(LEASE)) == 0) {
            return; // another worker has it
        }
        Review review = reviews.findById(reviewId).orElseThrow();
        try {
            if (review.getFindingsSavedAt() == null) {
                run(review, resolveToken(review, userToken));
            } else {
                finishPosting(review, userToken);
            }
            review.setStatus(ReviewStatus.COMPLETE);
        } catch (AlreadyPaidException e) {
            log.warn("Review {} is being run elsewhere, so it stops here", reviewId);
            return;
        } catch (ApiException | GitHubException | ReviewModel.ReviewModelException e) {
            fail(review, e.getMessage(), e);
        } catch (Exception e) {
            fail(review, "The review could not be completed", e);
        }
        review.setLeaseUntil(null);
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
        // checked last, right before the paid call: the switch may have been flipped while this review was queued
        if (!reviewer.isOnFor(review.getRepoFullName())) {
            throw new ApiException(HttpStatus.CONFLICT, "The reviewer was turned off before this review ran");
        }
        ReviewerRules wanted = rules.findById(ReviewerRules.ID).orElseGet(ReviewerRules::new);
        Instant now = Instant.now();
        if (reviews.allowPaidCall(review.getId(), now) == 0) {
            throw new AlreadyPaidException();
        }
        review.setModelCalledAt(now);
        ReviewModel.ReviewResult result = model.review(diff.text(), wanted.getInstructions());

        // everything that was paid for is saved in one step, before anything is posted
        review.setSummary(withSkipped(result.summary(), diff));
        review.setFindingsSavedAt(Instant.now());
        review.setLeaseUntil(Instant.now().plus(LEASE));
        List<ReviewComment> found = transaction.execute(status -> {
            reviews.save(review);
            return comments.saveAll(result.findings().stream().map(f -> toComment(review, f))
                    .filter(c -> SEVERITIES.indexOf(c.getSeverity()) <= SEVERITIES.indexOf(wanted.getMinSeverity()))
                    .toList());
        });
        post(review, diff, found, token);
    }

    /** Claude already read this change before a restart, so only what is missing on GitHub is done. */
    private void finishPosting(Review review, String userToken) {
        try {
            if (!reviewer.isOnFor(review.getRepoFullName())) {
                review.setErrorMessage("The reviewer was turned off, so the findings are only shown here.");
                return;
            }
            String token = resolveToken(review, userToken);
            List<ReviewComment> found = comments.findByReviewIdOrderByFilePathAscLineNumberAsc(review.getId());
            if (github.hasReviewContaining(review.getRepoFullName(), review.getPrNumber(), marker(review), token)) {
                markPosted(found);
                return;
            }
            String raw = github.diff(review.getRepoFullName(), review.getPrNumber(), token);
            post(review, ReviewableDiff.parse(raw == null ? "" : raw, app.maxDiffChars()), found, token);
        } catch (GitHubException e) {
            review.setErrorMessage("The findings are only shown here. Posting them failed: " + e.getMessage());
        }
    }

    private void post(Review review, ReviewableDiff diff, List<ReviewComment> found, String token) {
        try {
            if (!postToGitHub(review, diff, found, token)) {
                review.setErrorMessage("GitHub did not accept the comments, so the findings are only shown here.");
            }
        } catch (GitHubException e) {
            // the review itself worked (and was paid for), so keep it and say what is missing
            log.warn("Review {} could not be posted: {}", review.getId(), e.getMessage());
            review.setErrorMessage("The findings are only shown here. Posting them failed: " + e.getMessage());
        }
    }

    /**
     * One review per run: findings on changed lines go inline, the rest are listed in the body.
     * Returns false when GitHub rejects it.
     */
    private boolean postToGitHub(Review review, ReviewableDiff diff, List<ReviewComment> found, String token) {
        String repo = review.getRepoFullName();
        String header = review.getSummary() + "\n\n**" + (found.isEmpty() ? "No issues found."
                : found.size() + (found.size() == 1 ? " issue found." : " issues found.")) + "**";
        String footer = "\n\n" + marker(review);

        List<GitHubClient.InlineComment> inline = new ArrayList<>();
        List<ReviewComment> elsewhere = new ArrayList<>();
        for (ReviewComment c : found) {
            if (c.getLineNumber() != null && diff.canComment(c.getFilePath(), c.getLineNumber())) {
                inline.add(new GitHubClient.InlineComment(c.getFilePath(), c.getLineNumber(), format(c)));
            } else {
                elsewhere.add(c);
            }
        }

        boolean posted = github.createReview(repo, review.getPrNumber(), review.getHeadSha(),
                header + list(elsewhere) + footer, inline, token)
                // the pull request moved on since the diff was read: post everything in the body instead
                || github.createReview(repo, review.getPrNumber(), review.getHeadSha(),
                header + list(found) + footer, List.of(), token);
        if (!posted) {
            return false;
        }
        markPosted(found);
        return true;
    }

    private void markPosted(List<ReviewComment> found) {
        found.forEach(c -> c.setPostedToGithub(true));
        comments.saveAll(found);
    }

    /** GitHub hides this from readers. It shows, after a restart, whether this review was already posted. */
    static String marker(Review review) {
        return "<!-- review " + review.getId() + " -->";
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
            return appAuth.getInstallationToken(installation, review.getRepoFullName());
        }
        if (userToken == null && review.getRequestedBy() != null) {
            // sign-ins are never stored, so they don't survive a restart
            throw new GitHubException("The server restarted and no longer has your GitHub sign-in. "
                    + "Start the review again.", 401);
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
        review.setActiveKey(null);
        review.setErrorMessage(userMessage);
        log.warn("Review {} of {}#{} failed: {} ({})", review.getId(), review.getRepoFullName(),
                review.getPrNumber(), userMessage, causes(e));
    }

    /** This review already used its one paid call. */
    private static class AlreadyPaidException extends RuntimeException {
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
