package com.sean.code_review.dto;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;

import java.time.Instant;
import java.util.List;

/** API representation of a review. Entities are never serialised directly. */
public record ReviewDto(
        String id,
        String repoFullName,
        int prNumber,
        String prTitle,
        String prUrl,
        String headSha,
        String requestedBy,
        ReviewStatus status,
        String summary,
        String errorMessage,
        Instant createdAt,
        Instant completedAt,
        Counts counts,
        List<CommentDto> comments,
        boolean skipped) {

    public record Counts(long error, long warning, long suggestion, long resolved) {
    }

    public record CommentDto(String id, String filePath, Integer lineNumber, String severity, String comment,
                             String suggestion, boolean postedToGithub, String resolution) {
    }

    /** @param includeComments false for list views, which only need the counts */
    public static ReviewDto from(Review r, List<ReviewComment> comments, boolean includeComments) {
        return new ReviewDto(
                r.getId(), r.getRepoFullName(), r.getPrNumber(), r.getPrTitle(),
                "https://github.com/" + r.getRepoFullName() + "/pull/" + r.getPrNumber(),
                r.getHeadSha(), r.getRequestedBy(),
                r.getStatus(), r.getSummary(), r.getErrorMessage(), r.getCreatedAt(), r.getCompletedAt(),
                new Counts(count(comments, "error"), count(comments, "warning"), count(comments, "suggestion"),
                        comments.stream().filter(c -> c.getResolution() != null).count()),
                includeComments
                        ? comments.stream().map(c -> new CommentDto(c.getId(), c.getFilePath(), c.getLineNumber(),
                                c.getSeverity(), c.getComment(), c.getSuggestion(), c.isPostedToGithub(), c.getResolution())).toList()
                        : null,
                Boolean.TRUE.equals(r.getSkipped()));
    }

    private static long count(List<ReviewComment> comments, String severity) {
        return comments.stream().filter(c -> severity.equals(c.getSeverity())).count();
    }
}
