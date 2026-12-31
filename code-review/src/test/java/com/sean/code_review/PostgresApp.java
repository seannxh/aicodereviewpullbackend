package com.sean.code_review;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.stream.Stream;

/**
 * Starts the app the way production does, with the real application.properties, on the PostgreSQL that CI runs.
 * Locally: docker compose up -d, and set UPGRADE_TEST_DB_URL to jdbc:postgresql://localhost:5432/codereview.
 */
public final class PostgresApp {

    public static final String URL_VARIABLE = "UPGRADE_TEST_DB_URL";

    /** Nothing here is real, and nothing outside this machine is reached. */
    private static final List<String> SETTINGS = List.of(
            "--spring.config.location=file:src/main/resources/application.properties", "--PORT=0",
            "--SPRING_DATASOURCE_USERNAME=postgres", "--SPRING_DATASOURCE_PASSWORD=localdev",
            "--APP_PUBLIC_URL=http://app.test", "--ALLOWED_GITHUB_OWNERS=octo", "--SESSION_COOKIE_SECURE=false",
            "--GITHUB_WEBHOOK_SECRET=test", "--GITHUB_CLIENT_ID=test", "--GITHUB_CLIENT_SECRET=test",
            "--CLAUDE_API_KEY=test", "--CLAUDE_BASE_URL=http://localhost:1", "--app.github-api-url=http://localhost:1",
            "--app.synchronous-reviews=true");

    /** An empty schema of its own for one test, with a connection to it. */
    public static Connection emptySchema(String name) throws SQLException {
        Connection db = DriverManager.getConnection(url(name), "postgres", "localdev");
        try (var sql = db.createStatement()) {
            sql.execute("drop schema if exists " + name + " cascade; create schema " + name);
        }
        return db;
    }

    /** @param more settings that win over the ones above */
    public static ConfigurableApplicationContext start(String schema, String... more) {
        List<String> names = Stream.of(more).map(s -> s.substring(0, s.indexOf('=') + 1)).toList();
        return new SpringApplicationBuilder(CodeReviewApplication.class).run(Stream.of(
                        Stream.of("--SPRING_DATASOURCE_URL=" + url(schema)), Stream.of(more),
                        SETTINGS.stream().filter(s -> names.stream().noneMatch(s::startsWith)))
                .flatMap(s -> s).toArray(String[]::new));
    }

    private static String url(String schema) {
        return System.getenv(URL_VARIABLE) + "?currentSchema=" + schema;
    }

    private PostgresApp() {
    }
}
