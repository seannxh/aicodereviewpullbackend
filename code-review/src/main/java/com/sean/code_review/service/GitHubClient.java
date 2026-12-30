package com.sean.code_review.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sean.code_review.config.AppProperties;
import okhttp3.*;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Thin GitHub REST client. Every call takes the token to act with; there is no shared fallback token. */
@Component
public class GitHubClient {

    private static final MediaType JSON = MediaType.parse("application/json");
    private static final String ACCEPT = "application/vnd.github+json";

    private final String baseUrl;
    private final OkHttpClient http = new OkHttpClient.Builder().callTimeout(Duration.ofSeconds(60)).build();
    private final ObjectMapper mapper = new ObjectMapper();

    public GitHubClient(AppProperties app) {
        this.baseUrl = app.githubApiUrl();
    }

    /** @param repository "owner/name" as GitHub spells it, which can differ from what was asked for */
    public record PullRequest(String repository, String title, String headSha, boolean draft) {
    }

    public record Permissions(boolean read, boolean write) {
    }

    public record InlineComment(String path, int line, String body) {
    }

    /** Empty when the repository does not exist or the token cannot see it. An expired token or a rate limit throws. */
    public Optional<Permissions> permissions(String repo, String token) {
        try (Response response = get("/repos/" + repo, token, ACCEPT)) {
            boolean rateLimited = response.code() == 429
                    || (response.code() == 403 && "0".equals(response.header("X-RateLimit-Remaining")));
            if (rateLimited) {
                throw new GitHubException("GitHub is limiting requests right now. Try again in a few minutes.", 429);
            }
            if (response.code() == 404 || response.code() == 403) {
                return Optional.empty();
            }
            JsonNode permissions = mapper.readTree(requireOk(response)).path("permissions");
            return Optional.of(new Permissions(permissions.path("pull").asBoolean(), permissions.path("push").asBoolean()));
        } catch (IOException e) {
            throw unreachable();
        }
    }

    public PullRequest pullRequest(String repo, int number, String token) {
        try (Response response = get("/repos/" + repo + "/pulls/" + number, token, ACCEPT)) {
            JsonNode pr = mapper.readTree(requireOk(response));
            return new PullRequest(pr.path("base").path("repo").path("full_name").asText(repo),
                    pr.path("title").asText(), pr.path("head").path("sha").asText(), pr.path("draft").asBoolean());
        } catch (IOException e) {
            throw unreachable();
        }
    }

    public String diff(String repo, int number, String token) {
        try (Response response = get("/repos/" + repo + "/pulls/" + number, token, "application/vnd.github.v3.diff")) {
            if (response.code() == 406) {
                throw new GitHubException("This pull request is too large for GitHub to share its changes. "
                        + "Try a smaller one.", 406);
            }
            return requireOk(response);
        } catch (IOException e) {
            throw unreachable();
        }
    }

    /** A file's text at one commit. Empty when it isn't there or the token can't see it. */
    public Optional<String> file(String repo, String path, String sha, String token) {
        HttpUrl url = HttpUrl.get(baseUrl + "/repos/" + repo + "/contents").newBuilder()
                .addPathSegments(path)
                .addQueryParameter("ref", sha)
                .build();
        Request request = builder("/", token, "application/vnd.github.raw+json").url(url).build();
        try (Response response = http.newCall(request).execute()) {
            return response.isSuccessful() ? Optional.of(response.body().string()) : Optional.empty();
        } catch (IOException e) {
            throw unreachable();
        }
    }

    /** Posts one pull request review. Returns false if GitHub rejects it as invalid (HTTP 422). */
    public boolean createReview(String repo, int number, String commitSha, String body,
                                List<InlineComment> comments, String token) {
        try {
            String payload = mapper.writeValueAsString(Map.of(
                    "commit_id", commitSha,
                    "event", "COMMENT",
                    "body", body,
                    "comments", comments.stream()
                            .map(c -> Map.of("path", c.path(), "line", c.line(), "side", "RIGHT", "body", c.body()))
                            .toList()));
            Request request = builder("/repos/" + repo + "/pulls/" + number + "/reviews", token, ACCEPT)
                    .post(RequestBody.create(payload, JSON))
                    .build();
            try (Response response = http.newCall(request).execute()) {
                if (response.code() == 422) {
                    return false;
                }
                requireOk(response);
                return true;
            }
        } catch (IOException e) {
            throw unreachable();
        }
    }

    /** True when one of the pull request's reviews contains this text. */
    public boolean hasReviewContaining(String repo, int number, String text, String token) {
        try {
            for (int page = 1; ; page++) {
                String path = "/repos/" + repo + "/pulls/" + number + "/reviews?per_page=100&page=" + page;
                try (Response response = get(path, token, ACCEPT)) {
                    JsonNode found = mapper.readTree(requireOk(response));
                    for (JsonNode review : found) {
                        if (review.path("body").asText().contains(text)) {
                            return true;
                        }
                    }
                    if (found.size() < 100) {
                        return false;
                    }
                }
            }
        } catch (IOException e) {
            throw unreachable();
        }
    }

    private Response get(String path, String token, String accept) throws IOException {
        return http.newCall(builder(path, token, accept).build()).execute();
    }

    private Request.Builder builder(String path, String token, String accept) {
        return new Request.Builder()
                .url(baseUrl + path)
                .header("Authorization", "Bearer " + token)
                .header("Accept", accept)
                .header("X-GitHub-Api-Version", "2022-11-28");
    }

    private static String requireOk(Response response) throws IOException {
        if (!response.isSuccessful()) {
            throw new GitHubException("GitHub request failed (HTTP " + response.code() + ")", response.code());
        }
        return response.body().string();
    }

    private static GitHubException unreachable() {
        return new GitHubException("GitHub is unreachable", 0);
    }
}
