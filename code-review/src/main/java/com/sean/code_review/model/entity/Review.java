package com.sean.code_review.model.entity;

import com.sean.code_review.security.LockedText;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.Locale;

@Getter
@Setter
@Entity
@Table(name = "reviews", indexes = {
        @Index(name = "idx_reviews_created", columnList = "created_at"),
        @Index(name = "idx_reviews_pr", columnList = "repo_full_name, pr_number, head_sha"),
        @Index(name = "uq_reviews_active_key", columnList = "active_key", unique = true)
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

    @Convert(converter = LockedText.Summary.class)
    @Column(name = "summary", columnDefinition = "TEXT")
    private String summary;

    @Column(name = "error_message", length = 512)
    private String errorMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    /**
     * Holds this commit's one place. The unique index on it lets only one review of a commit be waiting, running or
     * the current result. Null once a review fails or is replaced by a newer one, which frees the place.
     */
    @Column(name = "active_key")
    private String activeKey;

    /** True for a pull request that was not reviewed on purpose. Stored as FAILED, with the reason as its message. */
    @Column(name = "skipped")
    private Boolean skipped;

    /** While a server is running this review it keeps moving this forward. In the past means that server is gone. */
    @Column(name = "lease_until")
    private Instant leaseUntil;

    /** Set just before Claude is called, so a review is never paid for twice. */
    @Column(name = "model_called_at")
    private Instant modelCalledAt;

    /** Set together with the saved findings: from here on only posting to GitHub is left. */
    @Column(name = "findings_saved_at")
    private Instant findingsSavedAt;

    /** A pull request has one skipped entry at most, whatever number of commits were skipped. */
    public static String skippedKey(String repoFullName, int prNumber) {
        return repoFullName.toLowerCase(Locale.ROOT) + "#" + prNumber + "@skipped";
    }

    /** Null when the commit is unknown, because then nothing can be called a duplicate. */
    public static String activeKey(String repoFullName, int prNumber, String headSha) {
        return headSha == null || headSha.isBlank() ? null
                : repoFullName.toLowerCase(Locale.ROOT) + "#" + prNumber + "@" + headSha;
    }
}
