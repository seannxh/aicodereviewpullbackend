package com.sean.code_review.model.entity;

import com.fasterxml.jackson.annotation.JsonValue;

public enum ReviewStatus {
    PENDING, PROCESSING, COMPLETE, FAILED;

    /** The API exposes lower-case values ("pending", "complete", ...). */
    @JsonValue
    public String value() {
        return name().toLowerCase();
    }
}
