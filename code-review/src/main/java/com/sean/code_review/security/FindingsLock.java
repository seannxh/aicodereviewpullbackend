package com.sean.code_review.security;

import com.sean.code_review.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Brings stored findings up to date with the data key: on every start it locks what was saved before there was a key,
 * and moves what an old key locked over to the current one. After that the old key can be removed.
 */
@Component
public class FindingsLock {

    private static final Logger log = LoggerFactory.getLogger(FindingsLock.class);
    private static final int BATCH = 100;

    private record Place(String table, String column) {
        String name() {
            return table + "." + column;
        }
    }

    private static final List<Place> PLACES = List.of(new Place("reviews", "summary"),
            new Place("review_comments", "comment"), new Place("review_comments", "suggestion"));

    private final JdbcTemplate db;
    private final DataCipher cipher;
    private final boolean synchronous;

    /** Refuses to start when stored findings need a key that is missing, instead of failing on every page. */
    public FindingsLock(JdbcTemplate db, DataCipher cipher, AppProperties app) {
        this.db = db;
        this.cipher = cipher;
        this.synchronous = app.synchronousReviews();
        for (Place p : PLACES) {
            for (String start : db.queryForList("select distinct substring(" + p.column() + " from 1 for "
                    + (DataCipher.PREFIX.length() + DataCipher.KEY_ID_LENGTH) + ") from " + p.table()
                    + " where " + p.column() + " like '" + DataCipher.PREFIX + "%'", String.class)) {
                if (!cipher.hasKey(start.substring(DataCipher.PREFIX.length()))) {
                    throw new IllegalStateException("Stored findings are locked with a key this server doesn't have. "
                            + "Put it back in DATA_ENCRYPTION_KEY, or in DATA_ENCRYPTION_OLD_KEYS after a swap.");
                }
            }
        }
        if (!cipher.isOn()) {
            log.warn("DATA_ENCRYPTION_KEY is not set: findings are stored unlocked and a restart signs everyone out");
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onStart() {
        if (synchronous) {
            lockTheRest();
        } else {
            Thread.startVirtualThread(this::lockTheRest);
        }
    }

    /** Safe to stop halfway: every row is either as it was or locked with the current key, and readable both ways. */
    int lockTheRest() {
        if (!cipher.isOn()) {
            return 0;
        }
        int locked = 0;
        for (Place p : PLACES) {
            String find = "select id, " + p.column() + " from " + p.table() + " where " + p.column()
                    + " is not null and " + p.column() + " not like '" + cipher.currentPrefix() + "%' limit " + BATCH;
            List<Object[]> rows;
            do {
                rows = db.query(find, (row, i) -> new Object[] {row.getString(2), row.getString(1), row.getString(2)});
                for (Object[] row : rows) {
                    String text = cipher.open((String) row[0], p.name());
                    row[0] = cipher.lock(text, p.name());
                    if (!text.equals(cipher.open((String) row[0], p.name()))) {
                        throw new IllegalStateException("A locked value did not open again, so nothing was replaced");
                    }
                }
                // a row that changed in the meantime is left alone and found again
                db.batchUpdate("update " + p.table() + " set " + p.column() + " = ? where id = ? and " + p.column() + " = ?", rows);
                locked += rows.size();
            } while (rows.size() == BATCH);
        }
        log.info("Findings are locked with the current key ({} brought up to date). No other key is needed now.", locked);
        return locked;
    }
}
