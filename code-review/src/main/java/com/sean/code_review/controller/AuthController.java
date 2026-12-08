package com.sean.code_review.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AuthController {

    public record Me(String githubUsername, String name, String avatarUrl) {
    }

    @GetMapping("/api/auth/me")
    public Me me(@AuthenticationPrincipal OAuth2User user) {
        return new Me(user.getAttribute("login"), user.getAttribute("name"), user.getAttribute("avatar_url"));
    }
}
