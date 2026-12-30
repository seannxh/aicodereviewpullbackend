package com.sean.code_review.controller;

import com.sean.code_review.dto.ReviewDto;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.service.CodeSnippets;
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

    private static final List<String> RESOLUTIONS = List.of("open", "fixed", "dismissed");

    public record ReviewRequest(String repository, int prNumber) {
    }

    public record ResolutionRequest(String resolution) {
    }

    private final ReviewRepository reviews;
    private final ReviewCommentRepository comments;
    private final ReviewService reviewService;
    private final RepositoryAccessService access;
    private final CodeSnippets snippets;

    public ReviewController(ReviewRepository reviews, ReviewCommentRepository comments,
                            ReviewService reviewService, RepositoryAccessService access,
                            CodeSnippets snippets) {
        this.reviews = reviews;
        this.comments = comments;
        this.reviewService = reviewService;
        this.access = access;
        this.snippets = snippets;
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
        Review review = readable(id, user, client);
        return ReviewDto.from(review, comments.findByReviewIdOrderByFilePathAscLineNumberAsc(id), true);
    }

    /** The code around each finding, keyed by comment id. */
    @GetMapping("/{id}/code")
    public Map<String, CodeSnippets.Snippet> code(@PathVariable String id, @AuthenticationPrincipal OAuth2User user,
                                                  @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        Review review = readable(id, user, client);
        return snippets.around(review, comments.findByReviewIdOrderByFilePathAscLineNumberAsc(id), token(client));
    }

    /** Marks a finding as fixed or dismissed, or opens it again. Needs write access. */
    @PutMapping("/{id}/comments/{commentId}")
    public ReviewDto resolve(@PathVariable String id, @PathVariable String commentId,
                             @RequestBody ResolutionRequest request, @AuthenticationPrincipal OAuth2User user,
                             @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        Review review = readable(id, user, client);
        if (!RESOLUTIONS.contains(String.valueOf(request.resolution()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Choose open, fixed or dismissed");
        }
        if (!access.canWrite(login(user), review.getRepoFullName(), token(client))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You need write access to change a finding");
        }
        List<ReviewComment> found = comments.findByReviewIdOrderByFilePathAscLineNumberAsc(id);
        ReviewComment comment = found.stream().filter(c -> c.getId().equals(commentId)).findFirst()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Finding not found"));
        comment.setResolution("open".equals(request.resolution()) ? null : request.resolution());
        comments.save(comment);
        return ReviewDto.from(review, found, true);
    }

    @PostMapping
    public ResponseEntity<ReviewDto> create(@RequestBody ReviewRequest request, @AuthenticationPrincipal OAuth2User user,
                                            @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        Review review = reviewService.requestManual(request.repository(), request.prNumber(), login(user), token(client));
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(ReviewDto.from(review, List.of(), false));
    }

    /** Same answer for "doesn't exist" and "not yours", so ids can't be probed. */
    private Review readable(String id, OAuth2User user, OAuth2AuthorizedClient client) {
        return reviews.findById(id)
                .filter(r -> access.canRead(login(user), r.getRepoFullName(), token(client)))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Review not found"));
    }

    private static String login(OAuth2User user) {
        return user.getAttribute("login");
    }

    private static String token(OAuth2AuthorizedClient client) {
        return client.getAccessToken().getTokenValue();
    }
}
