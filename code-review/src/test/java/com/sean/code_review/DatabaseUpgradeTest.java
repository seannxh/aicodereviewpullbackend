package com.sean.code_review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Starts the app on PostgreSQL, the same database as production, with Hibernate checking every table.
 */
@EnabledIfEnvironmentVariable(named = PostgresApp.URL_VARIABLE, matches = "jdbc:postgresql:.+")
class DatabaseUpgradeTest {

    /** What the live database looked like on December 30, 2026, right before Flyway. */
    private static final String LIVE = "/db/live-2026-12-30.sql";

    @Test
    void theLiveTablesAreTakenOverWithoutTouchingTheirRows() throws Exception {
        try (Connection db = PostgresApp.emptySchema("live"); var sql = db.createStatement()) {
            sql.execute(resource(LIVE));
            insert(sql, "done-1", "sha-1", "COMPLETE");
            insert(sql, "done-2", "sha-1", "COMPLETE");
            insert(sql, "failed", "sha-1", "FAILED");
            insert(sql, "halfway", "sha-2", "PROCESSING");
            insert(sql, "waiting-1", "sha-3", "PENDING");
            insert(sql, "waiting-2", "sha-3", "PENDING");
            sql.execute("insert into review_comments (id, review_id, comment, posted_to_github) values ('c', 'done-1', 'old', true)");
        }

        // twice, because every deploy after the first starts on a database that Flyway already knows
        for (int start = 1; start <= 2; start++) {
            try (var app = PostgresApp.start("live")) {
                JdbcTemplate db = app.getBean(JdbcTemplate.class);
                assertEquals("BASELINE", db.queryForObject("select type from flyway_schema_history where version = '1'", String.class));
                assertEquals(6, db.queryForObject("select count(*) from reviews", Integer.class));
                assertEquals("old", db.queryForObject("select comment from review_comments where id = 'c'", String.class));
                assertEquals("COMPLETE", status(db, "done-1"));
                assertEquals("COMPLETE", status(db, "done-2"));
                // an old version may already have paid for this one, so it isn't run again by itself
                assertEquals("FAILED", status(db, "halfway"));

                String key = "octo/mine#1@new-" + start;
                insertNew(db, "first", key);
                assertThrows(DuplicateKeyException.class, () -> insertNew(db, "second", key));
                db.update("delete from reviews where active_key = ?", key);
            }
        }
    }

    @Test
    void aNewDatabaseGetsTheSameTablesAsTheLiveOne() throws Exception {
        List<String> live;
        try (Connection db = PostgresApp.emptySchema("live_copy"); var sql = db.createStatement()) {
            sql.execute(resource(LIVE));
        }
        PostgresApp.emptySchema("fresh").close();
        try (var app = PostgresApp.start("fresh")) {
            assertEquals("SQL", app.getBean(JdbcTemplate.class)
                    .queryForObject("select type from flyway_schema_history where version = '1'", String.class));
        }
        try (var app = PostgresApp.start("live_copy")) {
            live = layout(app.getBean(JdbcTemplate.class), "live_copy");
        }
        try (var app = PostgresApp.start("fresh")) {
            assertEquals(String.join("\n", live), String.join("\n", layout(app.getBean(JdbcTemplate.class), "fresh")));
        }
        assertTrue(live.size() > 30, "the layout was read");
    }

    /** Every column, index and constraint, as one line each. */
    private static List<String> layout(JdbcTemplate db, String schema) {
        List<String> lines = new ArrayList<>(db.queryForList("""
                select table_name || ' ' || column_name || ' ' || data_type || ' ' || coalesce(character_maximum_length, 0)
                       || ' ' || is_nullable || ' ' || coalesce(column_default, '')
                from information_schema.columns where table_schema = ? order by 1""", String.class, schema));
        lines.addAll(db.queryForList("select replace(indexdef, ?, '') from pg_indexes where schemaname = ? order by 1",
                String.class, schema + ".", schema));
        lines.addAll(db.queryForList("""
                select conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) from pg_constraint
                where connamespace = ?::regnamespace order by 1""", String.class, schema));
        return lines;
    }

    private static String resource(String path) throws Exception {
        try (var in = DatabaseUpgradeTest.class.getResourceAsStream(path)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String status(JdbcTemplate db, String id) {
        return db.queryForObject("select status from reviews where id = ?", String.class, id);
    }

    private static void insert(java.sql.Statement sql, String id, String sha, String status) throws Exception {
        sql.execute("insert into reviews (id, repo_full_name, pr_number, head_sha, status, created_at) values ('"
                + id + "', 'octo/mine', 1, '" + sha + "', '" + status + "', current_timestamp)");
    }

    private static void insertNew(JdbcTemplate db, String id, String key) {
        db.update("insert into reviews (id, repo_full_name, pr_number, status, created_at, active_key) "
                + "values (?, 'octo/mine', 1, 'COMPLETE', current_timestamp, ?)", id, key);
    }
}
