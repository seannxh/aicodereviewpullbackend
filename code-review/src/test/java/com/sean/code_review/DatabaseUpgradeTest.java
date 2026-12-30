package com.sean.code_review;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

/** Starts the app on a database from before the duplicate rule, with duplicates already in it. */
class DatabaseUpgradeTest {

    private static final String OLD_TABLE = """
            create table reviews (
              id varchar(255) not null primary key,
              repo_full_name varchar(255) not null,
              pr_number integer not null,
              pr_title varchar(512),
              head_sha varchar(64),
              status varchar(16) not null check (status in ('PENDING','PROCESSING','COMPLETE','FAILED')),
              installation_id bigint,
              requested_by varchar(255),
              summary text,
              error_message varchar(512),
              created_at timestamp(6) with time zone not null,
              completed_at timestamp(6) with time zone)""";

    @Test
    void h2() throws Exception {
        upgrade("jdbc:h2:mem:upgrade;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    }

    /** The same database as production. CI starts one; locally: docker compose up -d. */
    @Test
    @EnabledIfEnvironmentVariable(named = "UPGRADE_TEST_DB_URL", matches = "jdbc:postgresql:.+")
    void postgres() throws Exception {
        upgrade(System.getenv("UPGRADE_TEST_DB_URL"), "postgres", "localdev");
    }

    private static void upgrade(String url, String user, String password) throws Exception {
        try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement()) {
            // H2 can't use a hand-written check after the connection that made it closes; PostgreSQL keeps it
            sql.execute(url.startsWith("jdbc:h2") ? OLD_TABLE.replaceFirst(" check \\(status in .*\\)\\)", "") : OLD_TABLE);
            insertOld(sql, "done-1", "sha-1", "COMPLETE");
            insertOld(sql, "done-2", "sha-1", "COMPLETE");
            insertOld(sql, "failed", "sha-1", "FAILED");
            insertOld(sql, "halfway", "sha-2", "PROCESSING");
            insertOld(sql, "waiting-1", "sha-3", "PENDING");
            insertOld(sql, "waiting-2", "sha-3", "PENDING");
        }

        // twice, because every deploy after the first starts on a database that already has the rule
        for (int start = 1; start <= 2; start++) {
            try (var app = new SpringApplicationBuilder(CodeReviewApplication.class).run(
                    "--server.port=0", "--spring.jpa.hibernate.ddl-auto=update", "--spring.datasource.url=" + url,
                    "--spring.datasource.username=" + user, "--spring.datasource.password=" + password)) {
                JdbcTemplate db = app.getBean(JdbcTemplate.class);
                assertEquals(6, db.queryForObject("select count(*) from reviews", Integer.class));
                assertEquals("COMPLETE", status(db, "done-1"));
                assertEquals("COMPLETE", status(db, "done-2"));
                // an old version may already have paid for this one, so it isn't run again by itself
                assertEquals("FAILED", status(db, "halfway"));
                assertEquals(1, db.queryForObject(
                        "select count(*) from reviews where error_message like 'Another review of the same commit%'",
                        Integer.class));

                String key = "octo/mine#1@new-" + start;
                insertNew(db, "first", key);
                assertThrows(DuplicateKeyException.class, () -> insertNew(db, "second", key));
                db.update("delete from reviews where active_key = ?", key);
            }
        }
    }

    private static String status(JdbcTemplate db, String id) {
        return db.queryForObject("select status from reviews where id = ?", String.class, id);
    }

    private static void insertOld(java.sql.Statement sql, String id, String sha, String status) throws Exception {
        sql.execute("insert into reviews (id, repo_full_name, pr_number, head_sha, status, created_at) values ('"
                + id + "', 'octo/mine', 1, '" + sha + "', '" + status + "', current_timestamp)");
    }

    private static void insertNew(JdbcTemplate db, String id, String key) {
        db.update("insert into reviews (id, repo_full_name, pr_number, status, created_at, active_key) "
                + "values (?, 'octo/mine', 1, 'COMPLETE', current_timestamp, ?)", id, key);
    }
}
