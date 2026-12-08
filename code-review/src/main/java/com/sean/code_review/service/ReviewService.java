package com.sean.code_review.service;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Decides whether a review may start, then hands it to the background processor. */
@Service
public class ReviewService {

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);
    private static final Pattern REPOSITORY =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}/(?!\\.{1,2}$)[A-Za-z0-9._-]{1,100}");

    private final ReviewRepository reviews;
    private final ReviewProcessor processor;
    private final GitHubClient github;
    private final RepositoryAccessService access;
    private final AppProperties app;

    public ReviewService(ReviewRepository reviews, ReviewProcessor processor, GitHubClient github,
                         RepositoryAccessService access, AppProperties app) {
        this.reviews = reviews;
        this.processor = processor;
        this.github = github;
        this.access = access;
        this.app = app;
        if (app.allowedOwners().isEmpty()) {
            log.warn("ALLOWED_GITHUB_OWNERS is empty: no repository will be reviewed");
        }
    }

    /** Accepts "owner/name" or a github.com URL. Anything else is rejected before it reaches a GitHub URL. */
    public static String normalizeRepository(String input) {
        String value = input == null ? "" : input.trim()
                .replaceFirst("^https?://(www\\.)?github\\.com/", "")
                .replaceFirst("/pull/\\d+/?$", "")
                .replaceFirst("/+$", "")
                .replaceFirst("\\.git$", "");
        if (!REPOSITORY.matcher(value).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Enter a repository as owner/name or a GitHub URL");
        }
        return value;
    }

    /** A review requested from the dashboard: the requester needs write access to the repository. */
    public Review requestManual(String repository, int prNumber, String login, String userToken) {
        String repo = normalizeRepository(repository);
        if (prNumber < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Pull request number must be positive");
        }
        if (!app.isAllowedRepository(repo)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Reviews are not enabled for this repository owner");
        }
        if (!access.canWrite(login, repo, userToken)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Repository not found, or you don't have write access");
        }
        if (limitReached()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "The daily review limit has been reached");
        }
        GitHubClient.PullRequest pr;
        try {
            pr = github.pullRequest(repo, prNumber, userToken);
        } catch (GitHubException e) {
            throw e.status() == 404
                    ? new ApiException(HttpStatus.NOT_FOUND, "Pull request not found")
                    : new ApiException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
        Review review = newReview(repo, prNumber, pr.title(), pr.headSha());
        review.setRequestedBy(login);
        return start(reviews.save(review), userToken);
    }

    /** A review triggered by a signed webhook. Empty (with no work done) when it should be ignored. */
    public Optional<Review> requestFromWebhook(String repo, int prNumber, String title, String headSha, long installationId) {
        if (!app.isAllowedRepository(repo)) {
            log.info("Ignoring webhook: repository owner is not in ALLOWED_GITHUB_OWNERS");
            return Optional.empty();
        }
        if (reviews.existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(repo, prNumber, headSha, ReviewStatus.FAILED)) {
            return Optional.empty();
        }
        if (limitReached()) {
            log.warn("Ignoring webhook: daily review limit reached");
            return Optional.empty();
        }
        Review review = newReview(repo, prNumber, title, headSha);
        review.setInstallationId(installationId > 0 ? installationId : null);
        return Optional.of(start(reviews.save(review), null));
    }

    private boolean limitReached() {
        return reviews.countByCreatedAtAfter(Instant.now().minus(Duration.ofDays(1))) >= app.dailyReviewLimit();
    }

    private static Review newReview(String repo, int prNumber, String title, String headSha) {
        Review review = new Review();
        review.setRepoFullName(repo);
        review.setPrNumber(prNumber);
        review.setPrTitle(title.length() > 500 ? title.substring(0, 500) : title);
        review.setHeadSha(headSha);
        return review;
    }

    private Review start(Review review, String userToken) {
        try {
            processor.process(review.getId(), userToken);
        } catch (TaskRejectedException e) {
            review.setStatus(ReviewStatus.FAILED);
            review.setErrorMessage("Too many reviews are queued. Try again shortly.");
            return reviews.save(review);
        }
        return reviews.findById(review.getId()).orElse(review);
    }

    /** Work in flight is lost on restart, so don't leave it showing as running forever. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedReviews() {
        List<Review> stuck = reviews.findByStatusIn(List.of(ReviewStatus.PENDING, ReviewStatus.PROCESSING));
        stuck.forEach(r -> {
            r.setStatus(ReviewStatus.FAILED);
            r.setErrorMessage("Interrupted by a server restart");
        });
        reviews.saveAll(stuck);
    }
}
