package com.sean.code_review.model.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "review_comments", indexes = @Index(name = "idx_comments_review", columnList = "review_id"))
public class ReviewComment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "review_id")
    private Review review;

    @Column(name = "file_path", length = 1024)
    private String filePath;

    @Column(name = "line_number")
    private Integer lineNumber;

    /** "error", "warning" or "suggestion" */
    @Column(name = "severity", length = 16)
    private String severity;

    @Column(name = "comment", columnDefinition = "TEXT")
    private String comment;

    @Column(name = "suggestion", columnDefinition = "TEXT")
    private String suggestion;

    /** "fixed" or "dismissed" once someone has dealt with it; null while open. */
    @Column(name = "resolution", length = 16)
    private String resolution;

    @Column(name = "posted_to_github", nullable = false)
    private boolean postedToGithub;
}
