package com.sean.code_review.exception;

import com.sean.code_review.service.GitHubException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/** One JSON error shape ({@code status}, {@code message}) with no internals. */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> api(ApiException e) {
        return body(e.status(), e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    public ResponseEntity<Map<String, Object>> badRequest(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "Malformed request");
    }

    /** The app session is fine but the GitHub token behind it is missing, expired or could not be refreshed. */
    @ExceptionHandler(OAuth2AuthorizationException.class)
    public ResponseEntity<Map<String, Object>> gitHubSignInExpired(OAuth2AuthorizationException e) {
        return body(HttpStatus.UNAUTHORIZED, "Your GitHub sign-in expired. Sign in again.");
    }

    @ExceptionHandler(GitHubException.class)
    public ResponseEntity<Map<String, Object>> gitHub(GitHubException e) {
        return e.status() == 401
                ? body(HttpStatus.UNAUTHORIZED, "Your GitHub sign-in expired. Sign in again.")
                : body(HttpStatus.BAD_GATEWAY, e.getMessage());
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Map<String, Object>> unexpected(RuntimeException e) {
        log.error("Unhandled error", e);
        return body(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong");
    }

    private static ResponseEntity<Map<String, Object>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("status", status.value(), "message", message));
    }
}
