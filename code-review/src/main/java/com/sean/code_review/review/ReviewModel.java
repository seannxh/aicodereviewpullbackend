package com.sean.code_review.review;

import java.util.List;

/** The language model that reads a diff and reports findings. */
public interface ReviewModel {

    /** @param instructions extra guidance from the reviewer's owner; may be blank */
    ReviewResult review(String diff, String instructions);

    record ReviewResult(String summary, List<Finding> findings) {
    }

    record Finding(String file, int line, String severity, String comment, String suggestion) {
    }

    /** A failure whose message is safe to store and show to users. */
    class ReviewModelException extends RuntimeException {
        public ReviewModelException(String message) {
            super(message);
        }

        public ReviewModelException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
