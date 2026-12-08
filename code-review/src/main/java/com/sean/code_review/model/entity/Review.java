package com.sean.code_review.model.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "reviews", indexes = {
        @Index(name = "idx_reviews_created", columnList = "created_at"),
        @Index(name = "idx_reviews_pr", columnList = "repo_full_name, pr_number, head_sha")
})
public class Review {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @Column(name = "repo_full_name", nullable = false)
    private String repoFullName;

    @Column(name = "pr_number", nullable = false)
    private Integer prNumber;

    @Column(name = "pr_title", length = 512)
    private String prTitle;

    /** Commit the review was run against; used to ignore duplicate webhook deliveries. */
    @Column(name = "head_sha", length = 64)
    private String headSha;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private ReviewStatus status = ReviewStatus.PENDING;

    /** GitHub App installation that sent the webhook; null for manual reviews. */
    @Column(name = "installation_id")
    private Long installationId;

    /** GitHub login that requested a manual review; null for webhook reviews. */
    @Column(name = "requested_by")
    private String requestedBy;

    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    @Column(name = "error_message", length = 512)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;
}
