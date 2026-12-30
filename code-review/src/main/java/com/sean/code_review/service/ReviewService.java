package com.sean.code_review.service;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Decides whether a review may start, then puts it in the queue. */
@Service
public class ReviewService {

    private static final Logger log = LoggerFactory.getLogger(ReviewService.class);
    private static final Pattern REPOSITORY =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}/(?!\\.{1,2}$)[A-Za-z0-9._-]{1,100}");

    /** In a pull request title, asks for no automatic review. */
    private static final Pattern SKIP = Pattern.compile("\\[(skip review|review skip)]", Pattern.CASE_INSENSITIVE);
    private static final List<ReviewStatus> RUNNING = List.of(ReviewStatus.PENDING, ReviewStatus.PROCESSING);

    private final ReviewRepository reviews;
    private final ReviewQueue queue;
    private final GitHubClient github;
    private final RepositoryAccessService access;
    private final ReviewerSwitch reviewer;
    private final AppProperties app;
    private final TransactionTemplate transaction;

    public ReviewService(ReviewRepository reviews, ReviewQueue queue, GitHubClient github,
                         RepositoryAccessService access, ReviewerSwitch reviewer, AppProperties app,
                         TransactionTemplate transaction) {
        this.reviews = reviews;
        this.queue = queue;
        this.github = github;
        this.access = access;
        this.reviewer = reviewer;
        this.app = app;
        this.transaction = transaction;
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

        // a double click, or a webhook that got here first, must not pay for the same review twice
        Optional<Review> running = findRunning(actual, prNumber, pr.headSha());
        if (running.isPresent()) {
            return running.get();
        }
        Review review = newReview(actual, prNumber, pr.title(), pr.headSha());
        review.setRequestedBy(login);
        try {
            return queue.start(saveWithinLimit(review, true, userToken));
        } catch (DataIntegrityViolationException e) {
            // someone else asked between the check and the save, and the database let only one in
            return findRunning(actual, prNumber, pr.headSha()).orElseThrow(() -> e);
        }
    }

    private Optional<Review> findRunning(String repo, int prNumber, String headSha) {
        return reviews.findFirstByRepoFullNameAndPrNumberAndHeadShaAndStatusIn(repo, prNumber, headSha, RUNNING);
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
            recordSkip(repo, prNumber, title, headSha, "The reviewer was off when this pull request changed.");
            return Optional.empty();
        }
        if (SKIP.matcher(title).find()) {
            recordSkip(repo, prNumber, title, headSha, "Its title asks to skip the review.");
            return Optional.empty();
        }
        if (hasReview(repo, prNumber, headSha)) {
            return Optional.empty();
        }
        Review review = newReview(repo, prNumber, title, headSha);
        review.setInstallationId(installationId > 0 ? installationId : null);
        try {
            return Optional.of(queue.start(saveWithinLimit(review, false, null)));
        } catch (DataIntegrityViolationException e) {
            if (hasReview(repo, prNumber, headSha)) {
                return Optional.empty(); // the same delivery twice at once: the database let only one in
            }
            throw e;
        } catch (ApiException e) {
            log.warn("Ignoring webhook: {}", e.getMessage());
            recordSkip(repo, prNumber, title, headSha, "The daily review limit was reached.");
            return Optional.empty();
        }
    }

    /** Shows the pull request as skipped, so someone can still ask for its review. Nothing starts by itself. */
    private void recordSkip(String repo, int prNumber, String title, String headSha, String why) {
        if (hasReview(repo, prNumber, headSha)) {
            return;
        }
        Review skip = newReview(repo, prNumber, title, headSha);
        skip.setActiveKey(Review.skippedKey(repo, prNumber));
        skip.setStatus(ReviewStatus.FAILED);
        skip.setSkipped(true);
        skip.setErrorMessage(why);
        skip.setCompletedAt(skip.getCreatedAt());
        reviews.findFirstByActiveKey(skip.getActiveKey()).ifPresent(old -> skip.setId(old.getId()));
        try {
            reviews.saveAndFlush(skip);
        } catch (DataIntegrityViolationException e) {
            log.info("This pull request was marked as skipped by another delivery at the same moment");
        }
    }

    /** A failed review doesn't count, so a commit can be tried again. */
    private boolean hasReview(String repo, int prNumber, String headSha) {
        return reviews.existsByRepoFullNameAndPrNumberAndHeadShaAndStatusNot(repo, prNumber, headSha, ReviewStatus.FAILED);
    }

    /**
     * One at a time, so the daily limit is exact. Duplicates don't depend on this: the database refuses them.
     *
     * @param again also when this commit already has a finished review, which then gives up its place
     */
    private synchronized Review saveWithinLimit(Review review, boolean again, String userToken) {
        if (limitReached()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "The daily review limit has been reached");
        }
        return transaction.execute(status -> {
            if (again) {
                reviews.releaseFinished(review.getActiveKey());
            }
            // it is being reviewed after all
            reviews.deleteSkipped(Review.skippedKey(review.getRepoFullName(), review.getPrNumber()));
            Review saved = reviews.saveAndFlush(review);
            queue.remember(saved.getId(), userToken);
            return saved;
        });
    }

    public long reviewsInLastDay() {
        return reviews.countStartedAfter(Instant.now().minus(Duration.ofDays(1)));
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
        review.setActiveKey(Review.activeKey(repo, prNumber, headSha));
        return review;
    }
}
