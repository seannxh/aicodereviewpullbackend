package com.sean.code_review.model.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** The reviewer is off for {@code scope} while a row exists. No rows means it is on everywhere. */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "reviewer_pauses")
public class ReviewerPause {

    /** {@code scope} value that turns the reviewer off for every repository. */
    public static final String EVERYTHING = "*";

    /** {@link #EVERYTHING} or a lower-case "owner/name". */
    @Id
    @Column(name = "scope")
    private String scope;

    /** GitHub login of whoever turned it off. */
    @Column(name = "paused_by", nullable = false)
    private String pausedBy;

    @Column(name = "paused_at", nullable = false)
    private Instant pausedAt;

    public ReviewerPause(String scope, String pausedBy) {
        this.scope = scope;
        this.pausedBy = pausedBy;
        this.pausedAt = Instant.now();
    }
}
