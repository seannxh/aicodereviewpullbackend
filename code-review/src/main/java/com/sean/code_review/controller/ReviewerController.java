package com.sean.code_review.controller;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.ReviewerPause;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.service.RepositoryAccessService;
import com.sean.code_review.service.ReviewService;
import com.sean.code_review.service.ReviewerSwitch;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

/** Turns the reviewer on and off, for everything or for one repository. */
@RestController
@RequestMapping("/api/reviewer")
public class ReviewerController {

    public record SwitchRequest(Boolean on) {
    }

    public record RepositorySwitchRequest(String repository, Boolean on) {
    }

    /** @param canChange whether the signed-in user may flip this switch */
    public record RepositoryState(String repository, boolean on, boolean canChange, String offBy, Instant offSince) {
    }

    public record State(boolean on, boolean canChange, String offBy, Instant offSince,
                        long reviewsToday, int dailyLimit, List<RepositoryState> repositories) {
    }

    private final ReviewerSwitch reviewer;
    private final ReviewRepository reviews;
    private final ReviewService reviewService;
    private final RepositoryAccessService access;
    private final AppProperties app;

    public ReviewerController(ReviewerSwitch reviewer, ReviewRepository reviews, ReviewService reviewService,
                              RepositoryAccessService access, AppProperties app) {
        this.reviewer = reviewer;
        this.reviews = reviews;
        this.reviewService = reviewService;
        this.access = access;
        this.app = app;
    }

    @GetMapping
    public State state(@AuthenticationPrincipal OAuth2User user,
                       @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        String login = user.getAttribute("login");
        String token = client.getAccessToken().getTokenValue();
        ReviewerPause main = reviewer.mainPause().orElse(null);
        List<RepositoryState> repositories = reviews.findRepositoryNames().stream()
                .filter(repo -> access.canRead(login, repo, token))
                .map(repo -> repositoryState(repo, access.canWrite(login, repo, token)))
                .toList();
        return new State(main == null, app.isAllowedOwner(login),
                main == null ? null : main.getPausedBy(), main == null ? null : main.getPausedAt(),
                reviewService.reviewsInLastDay(), app.dailyReviewLimit(), repositories);
    }

    /** Everything, for everyone: only accounts on the owner allowlist may change it. */
    @PutMapping
    public State setMain(@RequestBody SwitchRequest request, @AuthenticationPrincipal OAuth2User user,
                         @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        String login = user.getAttribute("login");
        if (!app.isAllowedOwner(login)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only the owner of this reviewer can turn it on or off");
        }
        reviewer.setMain(required(request.on()), login);
        return state(user, client);
    }

    /** One repository: anyone who can write to it. */
    @PutMapping("/repositories")
    public State setRepository(@RequestBody RepositorySwitchRequest request, @AuthenticationPrincipal OAuth2User user,
                               @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        String login = user.getAttribute("login");
        String repo = ReviewService.normalizeRepository(request.repository());
        if (!app.isAllowedRepository(repo) || !access.canWrite(login, repo, client.getAccessToken().getTokenValue())) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Repository not found, or you don't have write access");
        }
        reviewer.setRepository(repo, required(request.on()), login);
        return state(user, client);
    }

    private RepositoryState repositoryState(String repo, boolean canChange) {
        ReviewerPause pause = reviewer.repositoryPause(repo).orElse(null);
        return new RepositoryState(repo, pause == null, canChange,
                pause == null ? null : pause.getPausedBy(), pause == null ? null : pause.getPausedAt());
    }

    /** A missing value must not quietly turn the reviewer off. */
    private static boolean required(Boolean on) {
        if (on == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "\"on\" must be true or false");
        }
        return on;
    }
}
