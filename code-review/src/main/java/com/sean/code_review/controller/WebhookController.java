package com.sean.code_review.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sean.code_review.config.WebhookSignatureValidator;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.service.ReviewService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/api/webhooks")
public class WebhookController {

    private static final Set<String> ACTIONS = Set.of("opened", "synchronize", "reopened", "ready_for_review");

    private final WebhookSignatureValidator signatures;
    private final ReviewService reviewService;
    private final ObjectMapper mapper = new ObjectMapper();

    public WebhookController(WebhookSignatureValidator signatures, ReviewService reviewService) {
        this.signatures = signatures;
        this.reviewService = reviewService;
    }

    @PostMapping("/github")
    public ResponseEntity<String> github(@RequestHeader("X-GitHub-Event") String event,
                                         @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
                                         @RequestBody String payload) {
        if (!signatures.isValid(payload, signature)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid signature");
        }
        if (!"pull_request".equals(event)) {
            return ResponseEntity.ok("Event ignored");
        }
        JsonNode root;
        try {
            root = mapper.readTree(payload);
        } catch (JsonProcessingException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Malformed payload");
        }
        JsonNode pr = root.path("pull_request");
        if (!ACTIONS.contains(root.path("action").asText()) || pr.path("draft").asBoolean()) {
            return ResponseEntity.ok("Action ignored");
        }
        String repo = root.path("repository").path("full_name").asText();
        int number = root.path("number").asInt();
        String sha = pr.path("head").path("sha").asText();
        if (repo.isBlank() || number < 1 || sha.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Malformed payload");
        }
        return reviewService.requestFromWebhook(repo, number, pr.path("title").asText(), sha,
                        root.path("installation").path("id").asLong(0))
                .map(r -> ResponseEntity.status(HttpStatus.ACCEPTED).body("Review queued for PR #" + number))
                .orElseGet(() -> ResponseEntity.ok("Nothing to review"));
    }
}
