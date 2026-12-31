package com.sean.code_review.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Logs how the tables are built (never what is in them), to write the first Flyway migration against. Temporary. */
@Component
public class TableLayoutLog {

    private static final Logger log = LoggerFactory.getLogger(TableLayoutLog.class);

    private final JdbcTemplate db;

    public TableLayoutLog(JdbcTemplate db) {
        this.db = db;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void write() {
        try {
            db.queryForList("""
                    select table_name || ': ' || string_agg(column_name || ' ' || data_type
                             || coalesce('(' || character_maximum_length || ')', '')
                             || case is_nullable when 'NO' then ' not null' else '' end
                             || coalesce(' default ' || column_default, ''), ', ' order by ordinal_position)
                    from information_schema.columns where table_schema = 'public' group by table_name order by 1""",
                    String.class).forEach(t -> log.info("LAYOUT table {}", t));
            db.queryForList("select indexdef from pg_indexes where schemaname = 'public' order by 1", String.class)
                    .forEach(i -> log.info("LAYOUT index {}", i));
            db.queryForList("""
                    select conrelid::regclass || ' ' || conname || ' ' || pg_get_constraintdef(oid) from pg_constraint
                    where connamespace = 'public'::regnamespace order by 1""", String.class)
                    .forEach(c -> log.info("LAYOUT constraint {}", c));
        } catch (RuntimeException e) {
            log.info("LAYOUT not available: {}", e.getClass().getSimpleName());
        }
    }
}
