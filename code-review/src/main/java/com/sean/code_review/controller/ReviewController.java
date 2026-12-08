package com.sean.code_review.controller;

import com.sean.code_review.dto.ReviewDto;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.service.RepositoryAccessService;
import com.sean.code_review.service.ReviewService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Every read is filtered by what the signed-in user can see on GitHub. */
@RestController
@RequestMapping("/api/reviews")
public class ReviewController {

    public record ReviewRequest(String repository, int prNumber) {
    }

    private final ReviewRepository reviews;
    private final ReviewCommentRepository comments;
    private final ReviewService reviewService;
    private final RepositoryAccessService access;

    public ReviewController(ReviewRepository reviews, ReviewCommentRepository comments,
                            ReviewService reviewService, RepositoryAccessService access) {
        this.reviews = reviews;
        this.comments = comments;
        this.reviewService = reviewService;
        this.access = access;
    }

    @GetMapping
    public List<ReviewDto> list(@AuthenticationPrincipal OAuth2User user,
                                @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        List<Review> visible = reviews.findTop200ByOrderByCreatedAtDesc().stream()
                .filter(r -> access.canRead(login(user), r.getRepoFullName(), token(client)))
                .toList();
        Map<String, List<ReviewComment>> byReview = comments.findByReviewIdIn(visible.stream().map(Review::getId).toList())
                .stream().collect(Collectors.groupingBy(c -> c.getReview().getId()));
        return visible.stream()
                .map(r -> ReviewDto.from(r, byReview.getOrDefault(r.getId(), List.of()), false))
                .toList();
    }

    @GetMapping("/{id}")
    public ReviewDto get(@PathVariable String id, @AuthenticationPrincipal OAuth2User user,
                         @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        // same answer for "doesn't exist" and "not yours", so ids can't be probed
        Review review = reviews.findById(id)
                .filter(r -> access.canRead(login(user), r.getRepoFullName(), token(client)))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Review not found"));
        return ReviewDto.from(review, comments.findByReviewIdOrderByFilePathAscLineNumberAsc(id), true);
    }

    @PostMapping
    public ResponseEntity<ReviewDto> create(@RequestBody ReviewRequest request, @AuthenticationPrincipal OAuth2User user,
                                            @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        Review review = reviewService.requestManual(request.repository(), request.prNumber(), login(user), token(client));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ReviewDto.from(review, List.of(), false));
    }

    private static String login(OAuth2User user) {
        return user.getAttribute("login");
    }

    private static String token(OAuth2AuthorizedClient client) {
        return client.getAccessToken().getTokenValue();
    }
}
