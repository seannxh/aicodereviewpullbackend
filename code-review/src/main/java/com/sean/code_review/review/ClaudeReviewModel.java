package com.sean.code_review.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class ClaudeReviewModel implements ReviewModel {

    private final String apiKey;
    private final String apiUrl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(30))
            .readTimeout(Duration.ofSeconds(120))
            .build();

    public ClaudeReviewModel(@Value("${claude.api.key}") String apiKey,
                             @Value("${claude.api.url:https://api.anthropic.com/v1/messages}") String apiUrl) {
        this.apiKey = apiKey;
        this.apiUrl = apiUrl;
    }

    @Override
    public ReviewResult review(String diff) {
        String prompt = """
                You are a senior code reviewer. Analyze this PR diff and find issues.
                Respond with a JSON array only, no other text:
                [{"file": "path/to/file.java", "line": 42, "severity": "error",
                  "comment": "Description of the issue", "suggestion": "How to fix it"}]
                Severity levels: "error", "warning", "suggestion". If no issues found return: []

                Diff:
                """ + diff;
        try {
            String requestBody = mapper.writeValueAsString(Map.of(
                    "model", "claude-sonnet-4-5",
                    "max_tokens", 4096,
                    "messages", List.of(Map.of("role", "user", "content", prompt))));
            Request request = new Request.Builder()
                    .url(apiUrl)
                    .post(RequestBody.create(requestBody, MediaType.parse("application/json")))
                    .addHeader("x-api-key", apiKey)
                    .addHeader("anthropic-version", "2023-06-01")
                    .build();
            try (Response response = http.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    throw new ReviewModelException("The AI service returned HTTP " + response.code());
                }
                return parse(response.body().string());
            }
        } catch (IOException e) {
            throw new ReviewModelException("The AI service could not be reached", e);
        }
    }

    private ReviewResult parse(String response) throws IOException {
        String text = mapper.readTree(response).path("content").path(0).path("text").asText().trim();
        if (text.startsWith("```")) {
            text = text.replaceAll("```json\\s*", "").replaceAll("```\\s*", "").trim();
        }
        // an unreadable reply is a failure, not a clean review with no findings
        if (!text.startsWith("[")) {
            throw new ReviewModelException("The AI service returned an unreadable response");
        }
        List<Finding> findings = new ArrayList<>();
        for (JsonNode node : mapper.readTree(text)) {
            findings.add(new Finding(node.path("file").asText(), node.path("line").asInt(),
                    node.path("severity").asText(), node.path("comment").asText(), node.path("suggestion").asText()));
        }
        return new ReviewResult(null, findings);
    }
}
