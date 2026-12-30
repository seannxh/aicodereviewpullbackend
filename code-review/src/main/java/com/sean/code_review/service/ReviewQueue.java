package com.sean.code_review.service;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The line of waiting reviews. The line itself is the PENDING rows in the database, so a restart loses nothing: the
 * next start picks up where the last one stopped.
 */
@Component
public class ReviewQueue {

    private static final Logger log = LoggerFactory.getLogger(ReviewQueue.class);

    private final ReviewRepository reviews;
    private final ReviewProcessor processor;
    private final TaskExecutor workers;

    /** Requesters' own GitHub tokens, for manual reviews. Kept in memory only, never stored. */
    private final Map<String, String> userTokens = new ConcurrentHashMap<>();
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;
    /** When to look once more for reviews left behind; null when there is nothing to look for. */
    private volatile Instant lookAgainAt;

    public ReviewQueue(ReviewRepository reviews, ReviewProcessor processor,
                       @Qualifier("reviewExecutor") TaskExecutor workers) {
        this.reviews = reviews;
        this.processor = processor;
        this.workers = workers;
    }

    /** Call this before the review is committed, so a worker can't take it without its token. */
    public void remember(String reviewId, String userToken) {
        if (userToken != null) {
            userTokens.put(reviewId, userToken);
        }
    }

    /** @param review already saved as PENDING */
    public Review start(Review review) {
        workers.execute(this::runWaiting);
        return reviews.findById(review.getId()).orElse(review);
    }

    private void runWaiting() {
        while (!stopping) {
            Optional<Review> next = reviews.findFirstByStatusOrderByCreatedAtAsc(ReviewStatus.PENDING);
            if (next.isEmpty()) {
                return;
            }
            String id = next.get().getId();
            running.add(id);
            try {
                processor.process(id, userTokens.get(id));
            } catch (RuntimeException e) {
                // most likely the database went away, so its state is unknown: sort it out once its lease is over
                log.warn("Review {} stopped halfway ({}), looking again soon", id, e.getClass().getSimpleName());
                lookAgainAt = Instant.now().plus(ReviewProcessor.LEASE).plusSeconds(10);
                return;
            } finally {
                running.remove(id);
                userTokens.remove(id);
            }
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        // during a deploy the old server can still be working for a moment, so look once more when it must be done
        lookAgainAt = Instant.now().plus(ReviewProcessor.LEASE).plusSeconds(10);
        pickUpLeftBehind();
    }

    @EventListener(ContextClosedEvent.class)
    public void onStop() {
        stopping = true;
    }

    /** Touches the database only while a review is running or one may have been left behind. */
    @Scheduled(fixedDelay = 20_000, initialDelay = 20_000)
    public void tick() {
        Set<String> mine = Set.copyOf(running);
        if (!mine.isEmpty()) {
            reviews.extendLease(mine, Instant.now().plus(ReviewProcessor.LEASE));
        }
        Instant due = lookAgainAt;
        if (due != null && Instant.now().isAfter(due)) {
            lookAgainAt = null;
            pickUpLeftBehind();
        }
    }

    /** Sorts out what a stopped server left, so that nothing is lost and nothing is paid for twice. */
    void pickUpLeftBehind() {
        for (Review review : reviews.findByStatus(ReviewStatus.PROCESSING)) {
            Instant lease = review.getLeaseUntil();
            if (lease != null && lease.isAfter(Instant.now())) {
                lookAgainAt = lease.plusSeconds(10);
                continue; // its server is still working
            }
            // no lease: started by a version that didn't record how far it got
            boolean mayBePaid = lease == null || review.getModelCalledAt() != null;
            if (mayBePaid && review.getFindingsSavedAt() == null) {
                giveUp(review, "The server restarted while Claude was reading this change. "
                        + "It was not run again by itself, so you don't pay twice. Start it again when you want to.");
            } else {
                reviews.putBack(review.getId(), Instant.now());
            }
        }
        reviews.findByStatus(ReviewStatus.PENDING).stream().filter(r -> r.getActiveKey() == null).forEach(this::addKey);
        workers.execute(this::runWaiting);
    }

    /** Reviews saved before the duplicate rule existed have no key yet. */
    private void addKey(Review review) {
        String key = Review.activeKey(review.getRepoFullName(), review.getPrNumber(), review.getHeadSha());
        if (key == null) {
            return;
        }
        try {
            review.setActiveKey(key);
            reviews.saveAndFlush(review);
        } catch (DataIntegrityViolationException e) {
            giveUp(review, "Another review of the same commit is already waiting.");
        }
    }

    private void giveUp(Review review, String why) {
        review.setStatus(ReviewStatus.FAILED);
        review.setActiveKey(null);
        review.setLeaseUntil(null);
        review.setErrorMessage(why);
        review.setCompletedAt(Instant.now());
        reviews.save(review);
        log.warn("Review {} was cut short by a restart", review.getId());
    }
}
