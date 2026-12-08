package com.sean.code_review.service;

public class GitHubException extends RuntimeException {

    private final int status;

    public GitHubException(String message, int status) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
