package com.sean.code_review.service;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Answers "may this user see / write to this repository?" by asking GitHub with the user's own token. */
@Service
public class RepositoryAccessService {

    private static final Duration TTL = Duration.ofMinutes(5);

    private record Entry(GitHubClient.Permissions permissions, Instant expiresAt) {
    }

    private final GitHubClient github;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public RepositoryAccessService(GitHubClient github) {
        this.github = github;
    }

    public boolean canRead(String login, String repo, String token) {
        return lookup(login, repo, token).read();
    }

    public boolean canWrite(String login, String repo, String token) {
        return lookup(login, repo, token).write();
    }

    private GitHubClient.Permissions lookup(String login, String repo, String token) {
        String key = login + "|" + repo;
        Entry entry = cache.get(key);
        if (entry == null || Instant.now().isAfter(entry.expiresAt())) {
            GitHubClient.Permissions permissions =
                    github.permissions(repo, token).orElse(new GitHubClient.Permissions(false, false));
            entry = new Entry(permissions, Instant.now().plus(TTL));
            Instant now = Instant.now();
            cache.values().removeIf(e -> now.isAfter(e.expiresAt()));
            cache.put(key, entry);
        }
        return entry.permissions();
    }
}
