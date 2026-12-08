package com.sean.code_review.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;
import java.util.Locale;

/**
 * Application settings.
 *
 * @param publicUrl          URL users open in the browser (the frontend). OAuth redirects go here.
 * @param allowedOwners      GitHub users/organisations whose repositories may be reviewed. Empty means none.
 * @param dailyReviewLimit   maximum reviews started in any 24 hour window (caps model spend)
 * @param githubApiUrl       GitHub REST API base URL
 * @param synchronousReviews run reviews on the calling thread (used by tests)
 */
@ConfigurationProperties("app")
public record AppProperties(
        @DefaultValue("http://localhost:5173") String publicUrl,
        @DefaultValue List<String> allowedOwners,
        @DefaultValue("50") int dailyReviewLimit,
        @DefaultValue("https://api.github.com") String githubApiUrl,
        @DefaultValue("false") boolean synchronousReviews) {

    public AppProperties {
        publicUrl = publicUrl.replaceAll("/+$", "");
        githubApiUrl = githubApiUrl.replaceAll("/+$", "");
        allowedOwners = allowedOwners.stream()
                .map(o -> o.trim().toLowerCase(Locale.ROOT))
                .filter(o -> !o.isEmpty())
                .toList();
    }

    /** @param repoFullName "owner/name" */
    public boolean isAllowedRepository(String repoFullName) {
        int slash = repoFullName.indexOf('/');
        return slash > 0 && allowedOwners.contains(repoFullName.substring(0, slash).toLowerCase(Locale.ROOT));
    }
}
