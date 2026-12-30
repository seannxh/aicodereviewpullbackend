package com.sean.code_review.controller;

import com.sean.code_review.config.AppProperties;
import com.sean.code_review.exception.ApiException;
import com.sean.code_review.model.entity.ReviewerRules;
import com.sean.code_review.repository.ReviewerRulesRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;

/** Guidance added to every review. It reaches the model as instructions, so only allowed owners may see or set it. */
@RestController
@RequestMapping("/api/reviewer/rules")
public class RulesController {

    private static final int MAX_LENGTH = 2000;
    private static final List<String> SEVERITIES = List.of("suggestion", "warning", "error");

    public record Rules(String instructions, String minSeverity) {
    }

    private final ReviewerRulesRepository repository;
    private final AppProperties app;

    public RulesController(ReviewerRulesRepository repository, AppProperties app) {
        this.repository = repository;
        this.app = app;
    }

    @GetMapping
    public Rules get(@AuthenticationPrincipal OAuth2User user) {
        requireOwner(user);
        ReviewerRules rules = repository.findById(ReviewerRules.ID).orElseGet(ReviewerRules::new);
        return new Rules(rules.getInstructions(), rules.getMinSeverity());
    }

    @PutMapping
    public Rules put(@RequestBody Rules request, @AuthenticationPrincipal OAuth2User user) {
        requireOwner(user);
        String instructions = request.instructions() == null ? "" : request.instructions().strip();
        if (instructions.length() > MAX_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Keep the instructions under " + MAX_LENGTH + " characters");
        }
        if (!SEVERITIES.contains(String.valueOf(request.minSeverity()))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Choose suggestion, warning or error");
        }
        ReviewerRules rules = repository.findById(ReviewerRules.ID).orElseGet(ReviewerRules::new);
        rules.setInstructions(instructions);
        rules.setMinSeverity(request.minSeverity());
        rules.setUpdatedAt(Instant.now());
        repository.save(rules);
        return new Rules(instructions, request.minSeverity());
    }

    private void requireOwner(OAuth2User user) {
        if (!app.isAllowedOwner(user.getAttribute("login"))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only the owner of this reviewer can see or change its rules");
        }
    }
}
