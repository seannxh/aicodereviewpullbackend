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

    /** In a pull request title, asks for no automatic review. */
    private static final Pattern SKIP = Pattern.compile("\\[(skip review|review skip)]", Pattern.CASE_INSENSITIVE);
    private static final List<ReviewStatus> RUNNING = List.of(ReviewStatus.PENDING, ReviewStatus.PROCESSING);

    private final ReviewRepository reviews;
    private final ReviewProcessor processor;
    private final GitHubClient github;
    private final RepositoryAccessService access;
    private final ReviewerSwitch reviewer;
    private final AppProperties app;

    public ReviewService(ReviewRepository reviews, ReviewProcessor processor, GitHubClient github,
                         RepositoryAccessService access, ReviewerSwitch reviewer, AppProperties app) {
        this.reviews = reviews;
        this.processor = processor;
        this.github = github;
        this.access = access;
        this.reviewer = reviewer;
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
        requireOn(repo);
        GitHubClient.PullRequest pr;
        try {
            pr = github.pullRequest(repo, prNumber, userToken);
        } catch (GitHubException e) {
            if (e.status() == 404) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Pull request not found");
            }
            throw e;
        }
        // GitHub follows renames and ignores case, so check and store the name it answered with
        String actual = pr.repository();
        if (!app.isAllowedRepository(actual)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Reviews are not enabled for this repository owner");
        }
        requireOn(actual);

        Review review;
        synchronized (this) {
            // a double click, or a webhook that got here first, must not pay for the same review twice
            Optional<Review> running = reviews.findFirstByRepoFullNameAndPrNumberAndHeadShaAndStatusIn(
                    actual, prNumber, pr.headSha(), RUNNING);
            if (running.isPresent()) {
                return running.get();
            }
            if (limitReached()) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "The daily review limit has been reached");
            }
            review = newReview(actual, prNumber, pr.title(), pr.headSha());
            review.setRequestedBy(login);
            review = reviews.save(review);
        }
        return start(review, userToken);
    }

    private void requireOn(String repo) {
        if (!reviewer.isOnFor(repo)) {
            throw new ApiException(HttpStatus.CONFLICT, "The reviewer is turned off. Turn it on to start a review.");
        }
    }

    /** A review triggered by a signed webhook. Empty (with no work done) when it should be ignored. */
    public Optional<Review> requestFromWebhook(String repo, int prNumber, String title, String headSha, long installationId) {
        if (!app.isAllowedRepository(repo)) {
            log.info("Ignoring webhook: repository owner is not in ALLOWED_GITHUB_OWNERS");
            return Optional.empty();
        }
        if (!reviewer.isOnFor(repo)) {
            log.info("Ignoring webhook: the reviewer is turned off");
            return Optional.empty();
        }
        if (SKIP.matcher(title).find()) {
            return Optional.empty();
        }
        return queueOnce(repo, prNumber, title, headSha, installationId).map(r -> start(r, null));
    }

    /** One at a time, so two deliveries for the same commit cannot both pass the duplicate check. */
    private synchronized Optional<Review> queueOnce(String repo, int prNumber, String title, String headSha,
                                                    long installationId) {
        if (reviews.existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(repo, prNumber, headSha, ReviewStatus.FAILED)) {
            return Optional.empty();
        }
        if (limitReached()) {
            log.warn("Ignoring webhook: daily review limit reached");
            return Optional.empty();
        }
        Review review = newReview(repo, prNumber, title, headSha);
        review.setInstallationId(installationId > 0 ? installationId : null);
        return Optional.of(reviews.save(review));
    }

    public long reviewsInLastDay() {
        return reviews.countByCreatedAtAfter(Instant.now().minus(Duration.ofDays(1)));
    }

    private boolean limitReached() {
        return reviewsInLastDay() >= app.dailyReviewLimit();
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
        List<Review> stuck = reviews.findByStatusIn(RUNNING);
        stuck.forEach(r -> {
            r.setStatus(ReviewStatus.FAILED);
            r.setErrorMessage("Interrupted by a server restart");
        });
        reviews.saveAll(stuck);
    }
}
