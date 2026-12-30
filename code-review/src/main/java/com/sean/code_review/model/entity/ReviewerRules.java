package com.sean.code_review.model.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** What the owner wants from every review. One row; no row means the defaults below. */
@Getter
@Setter
@Entity
@Table(name = "reviewer_rules")
public class ReviewerRules {

    public static final String ID = "main";

    @Id
    @Column(name = "id", length = 16)
    private String id = ID;

    /** Extra guidance for the model, written by the owner. */
    @Column(name = "instructions", columnDefinition = "TEXT")
    private String instructions = "";

    /** Least serious finding to keep: "suggestion" (everything), "warning" or "error". */
    @Column(name = "min_severity", length = 16)
    private String minSeverity = "suggestion";

    @Column(name = "updated_at")
    private Instant updatedAt;
}
