package com.sean.code_review.security;

import com.sean.code_review.PostgresApp;
import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** On PostgreSQL. One database through the life of a key: none yet, the first one, a swap, and the old one gone. */
@EnabledIfEnvironmentVariable(named = PostgresApp.URL_VARIABLE, matches = "jdbc:postgresql:.+")
class FindingsLockTest {

    private ConfigurableApplicationContext app;

    @BeforeEach
    void emptyDatabase() throws Exception {
        PostgresApp.emptySchema("findings").close();
    }

    @AfterEach
    void stop() {
        if (app != null) {
            app.close();
        }
    }

    @Test
    void findingsStayReadableFromNoKeyToASwappedOne() {
        start("", "");
        save("before the key", 130); // more than one batch
        assertTrue(stored().stream().allMatch(s -> s.startsWith("before the key")));

        start(DataCipherTest.KEY, "");
        String first = app.getBean(DataCipher.class).currentPrefix();
        assertTrue(stored().stream().allMatch(s -> s.startsWith(first)));
        assertReadable("before the key", 130);
        save("with the key", 1);
        assertTrue(stored().stream().allMatch(s -> s.startsWith(first)));

        start(DataCipherTest.NEXT, DataCipherTest.KEY);
        String second = app.getBean(DataCipher.class).currentPrefix();
        assertNotEquals(first, second);
        assertTrue(stored().stream().allMatch(s -> s.startsWith(second)));

        start(DataCipherTest.NEXT, ""); // the old key is no longer needed
        assertReadable("before the key", 130);
        assertReadable("with the key", 1);
        assertEquals(0, app.getBean(FindingsLock.class).lockTheRest());
    }

    @Test
    void itRefusesToStartWithoutTheKeyThatLockedTheFindings() {
        start(DataCipherTest.KEY, "");
        save("locked", 1);
        List<String> before = stored();

        for (String wrong : new String[] {"", DataCipherTest.NEXT}) {
            Throwable e = assertThrows(Exception.class, () -> start(wrong, ""));
            while (e.getCause() != null) {
                e = e.getCause();
            }
            assertTrue(e.getMessage().contains("Put it back in DATA_ENCRYPTION_KEY"), e.getMessage());
        }

        start(DataCipherTest.KEY, "");
        assertEquals(before, stored());
        assertReadable("locked", 1);
    }

    private void start(String key, String oldKeys) {
        stop();
        app = null;
        app = PostgresApp.start("findings", "--DATA_ENCRYPTION_KEY=" + key, "--DATA_ENCRYPTION_OLD_KEYS=" + oldKeys);
    }

    private void save(String text, int howMany) {
        Review r = new Review();
        r.setRepoFullName("octo/mine");
        r.setPrNumber(1);
        r.setStatus(ReviewStatus.COMPLETE);
        r.setSummary(text + " summary");
        Review review = app.getBean(ReviewRepository.class).save(r);
        app.getBean(ReviewCommentRepository.class).saveAll(Stream.generate(() -> {
            ReviewComment c = new ReviewComment();
            c.setReview(review);
            c.setSeverity("error");
            c.setComment(text + " comment");
            c.setSuggestion(text + " suggestion");
            return c;
        }).limit(howMany).toList());
    }

    private void assertReadable(String text, int howMany) {
        assertTrue(app.getBean(ReviewRepository.class).findAll().stream().anyMatch(r -> r.getSummary().equals(text + " summary")));
        assertEquals(howMany, app.getBean(ReviewCommentRepository.class).findAll().stream()
                .filter(c -> c.getComment().equals(text + " comment") && c.getSuggestion().equals(text + " suggestion")).count());
    }

    private List<String> stored() {
        return app.getBean(JdbcTemplate.class).queryForList("select summary from reviews union all select comment from review_comments "
                + "union all select suggestion from review_comments", String.class).stream().sorted().toList();
    }
}
