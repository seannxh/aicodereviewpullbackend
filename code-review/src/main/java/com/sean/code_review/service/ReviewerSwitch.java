package com.sean.code_review.service;

import com.sean.code_review.model.entity.ReviewerPause;
import com.sean.code_review.repository.ReviewerPauseRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Optional;

/** The on/off switch: one for everything and one per repository. Stored, so it survives restarts. */
@Service
public class ReviewerSwitch {

    private static final Logger log = LoggerFactory.getLogger(ReviewerSwitch.class);

    private final ReviewerPauseRepository pauses;

    public ReviewerSwitch(ReviewerPauseRepository pauses) {
        this.pauses = pauses;
    }

    /** True when neither the main switch nor the repository's own switch is off. */
    public boolean isOnFor(String repo) {
        return !pauses.existsById(ReviewerPause.EVERYTHING) && repositoryPause(repo).isEmpty();
    }

    public Optional<ReviewerPause> mainPause() {
        return pauses.findById(ReviewerPause.EVERYTHING);
    }

    public Optional<ReviewerPause> repositoryPause(String repo) {
        return pauses.findById(scope(repo));
    }

    public void setMain(boolean on, String login) {
        set(ReviewerPause.EVERYTHING, on, login);
    }

    public void setRepository(String repo, boolean on, String login) {
        set(scope(repo), on, login);
    }

    private void set(String scope, boolean on, String login) {
        if (on) {
            pauses.deleteById(scope);
        } else if (!pauses.existsById(scope)) {
            pauses.save(new ReviewerPause(scope, login));
        }
        log.info("Reviewer turned {} for {} by {}", on ? "on" : "off", scope, login);
    }

    private static String scope(String repo) {
        return repo.toLowerCase(Locale.ROOT);
    }
}
