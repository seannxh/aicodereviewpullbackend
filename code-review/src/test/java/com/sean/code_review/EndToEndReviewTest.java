package com.sean.code_review;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.model.entity.ReviewStatus;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.service.GitHubAppAuthService;
import com.sean.code_review.service.ReviewProcessor;
import com.sean.code_review.service.ReviewQueue;
import com.sean.code_review.service.ReviewerSwitch;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Signed webhook in, review posted out, with GitHub and the Claude API faked at the HTTP level. */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext
class EndToEndReviewTest {

    static final MockWebServer server = new MockWebServer();
    static final Map<String, String> bodies = new ConcurrentHashMap<>();
    static final Map<String, String> headers = new ConcurrentHashMap<>();
    static volatile String stopReason = "end_turn";
    static volatile int tokenStatus = 200;
    static volatile int postStatus = 200;
    /** The reviews GitHub already has on the pull request. */
    static volatile String onGitHub = "[]";
    static final AtomicInteger paidCalls = new AtomicInteger();
    static final AtomicInteger posts = new AtomicInteger();

    static final String DIFF = """
            diff --git a/A.java b/A.java
            --- a/A.java
            +++ b/A.java
            @@ -1,1 +1,2 @@
             class A {
            +  String q = "SELECT * FROM users WHERE id = " + id;
            """;

    static final String MODEL_JSON = """
            {"summary":"Adds a query.","findings":[
              {"file":"A.java","line":2,"severity":"error","comment":"SQL injection","suggestion":"Use a parameter"},
              {"file":"A.java","line":99,"severity":"warning","comment":"Outside the diff","suggestion":""}]}""";

    static {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path.endsWith("/access_tokens")) {
                    bodies.put("token", request.getBody().readUtf8());
                    return json("{\"token\":\"installation-token\"}").setResponseCode(tokenStatus);
                }
                if (path.contains("/reviews?")) {
                    return json(onGitHub);
                }
                if (path.endsWith("/reviews")) {
                    posts.incrementAndGet();
                    bodies.put("github", request.getBody().readUtf8());
                    headers.put("github", request.getHeader("Authorization"));
                    return json("{}").setResponseCode(postStatus);
                }
                if (path.endsWith("/v1/messages")) {
                    paidCalls.incrementAndGet();
                    bodies.put("claude", request.getBody().readUtf8());
                    headers.put("claude", request.getHeader("anthropic-beta"));
                    String text = MODEL_JSON.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
                    return json("{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-opus-5-5\","
                            + "\"content\":[{\"type\":\"text\",\"text\":\"" + text + "\"}],\"stop_reason\":\"" + stopReason
                            + "\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":1,\"output_tokens\":1}}");
                }
                return new MockResponse().setBody(DIFF);
            }
        });
        try {
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MockResponse json(String body) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        String key = Base64.getMimeEncoder(64, "\n".getBytes())
                .encodeToString(generator.generateKeyPair().getPrivate().getEncoded());
        registry.add("github.app.id", () -> "1");
        registry.add("github.app.private-key", () -> "-----BEGIN PRIVATE KEY-----\n" + key + "\n-----END PRIVATE KEY-----\n");
        registry.add("app.github-api-url", () -> server.url("/").toString());
        registry.add("claude.base-url", () -> server.url("/").toString().replaceAll("/$", ""));
    }

    @AfterAll
    static void shutdown() throws IOException {
        server.shutdown();
    }

    @Autowired MockMvc mvc;
    @Autowired ReviewRepository reviews;
    @Autowired ReviewCommentRepository comments;
    @Autowired ReviewerSwitch reviewer;
    @Autowired ReviewProcessor processor;
    @Autowired ReviewQueue queue;
    @Autowired GitHubAppAuthService appAuth;

    @BeforeEach
    void reset() {
        bodies.clear();
        stopReason = "end_turn";
        tokenStatus = 200;
        postStatus = 200;
        onGitHub = "[]";
        paidCalls.set(0);
        posts.set(0);
        reviewer.setMain(true, "octo");
        comments.deleteAll();
        reviews.deleteAll();
    }

    @Test
    void reviewsAPullRequestAndPostsInlineAndSummaryFindings() throws Exception {
        deliver("sha-1");

        Review review = reviews.findAll().get(0);
        assertEquals(ReviewStatus.COMPLETE, review.getStatus(), review.getErrorMessage());
        assertEquals("Adds a query.", review.getSummary());
        assertEquals(2, comments.count());

        String claude = bodies.get("claude");
        assertTrue(claude.contains("\"model\":\"claude-opus-5-5\""));
        assertTrue(claude.contains("\"output_config\""));
        assertTrue(claude.contains("\"fallbacks\":\"default\""));
        assertTrue(claude.contains("<diff>"));
        assertEquals("server-side-fallback-2026-07-01", headers.get("claude"));

        String posted = bodies.get("github");
        assertEquals("Bearer installation-token", headers.get("github"));
        // line 2 is in the diff so it is posted inline; line 99 is listed in the body
        assertTrue(posted.contains("\"line\":2"));
        assertFalse(posted.contains("\"line\":99"));
        assertTrue(posted.contains("A.java:99"));
    }

    @Test
    void eachRepositoryGetsATokenOfItsOwn() throws Exception {
        appAuth.getInstallationToken(42, "octo/first");
        assertEquals("{\"repositories\":[\"first\"]}", bodies.remove("token"));
        appAuth.getInstallationToken(42, "Octo/First"); // the same one, still valid
        assertNull(bodies.get("token"));
        appAuth.getInstallationToken(42, "octo/second");
        assertEquals("{\"repositories\":[\"second\"]}", bodies.get("token"));
    }

    @Test
    void aRefusalFailsTheReviewAndPostsNothing() throws Exception {
        stopReason = "refusal";

        deliver("sha-2");

        Review review = reviews.findAll().get(0);
        assertEquals(ReviewStatus.FAILED, review.getStatus());
        assertEquals("The AI service declined to review this change", review.getErrorMessage());
        assertNull(bodies.get("github"));
    }

    @Test
    void aRejectedAppSignInNamesTheSettingsToCheck() throws Exception {
        tokenStatus = 401;

        deliver("sha-3");

        Review review = reviews.findAll().get(0);
        assertEquals(ReviewStatus.FAILED, review.getStatus());
        assertTrue(review.getErrorMessage().contains("GITHUB_PRIVATE_KEY"), review.getErrorMessage());
    }

    @Test
    void findingsAreKeptWhenGitHubRefusesTheComments() throws Exception {
        for (int status : new int[] {403, 422}) {
            postStatus = status;
            comments.deleteAll();
            reviews.deleteAll();

            deliver("sha-post-" + status);

            Review review = reviews.findAll().get(0);
            assertEquals(ReviewStatus.COMPLETE, review.getStatus());
            assertTrue(review.getErrorMessage().contains("only shown here"), review.getErrorMessage());
            assertEquals(2, comments.count());
            assertTrue(comments.findAll().stream().noneMatch(c -> c.isPostedToGithub()));
        }
    }

    @Test
    void aQueuedReviewStopsBeforeThePaidCallWhenTheReviewerIsTurnedOff() {
        Review queued = new Review();
        queued.setRepoFullName("octo/mine");
        queued.setPrNumber(3);
        queued.setPrTitle("t");
        queued.setHeadSha("sha-off");
        queued.setInstallationId(42L);
        queued = reviews.save(queued);
        reviewer.setMain(false, "octo");

        processor.process(queued.getId(), null);

        Review review = reviews.findById(queued.getId()).orElseThrow();
        assertEquals(ReviewStatus.FAILED, review.getStatus());
        assertEquals("The reviewer was turned off before this review ran", review.getErrorMessage());
        assertNull(bodies.get("claude"));
        assertNull(bodies.get("github"));
    }

    @Test
    void aWaitingReviewRunsAfterARestart() {
        Review waiting = leftBehind(ReviewStatus.PENDING, r -> { });

        queue.onStart();

        assertEquals(ReviewStatus.COMPLETE, reload(waiting).getStatus());
        assertEquals(1, paidCalls.get());
        assertEquals(1, posts.get());
    }

    @Test
    void aReviewCutShortBeforeThePaidCallRunsAgain() {
        Review cut = leftBehind(ReviewStatus.PROCESSING, r -> { });

        queue.onStart();

        assertEquals(ReviewStatus.COMPLETE, reload(cut).getStatus());
        assertEquals(1, paidCalls.get());
        assertEquals(1, posts.get());
    }

    @Test
    void aReviewCutShortDuringThePaidCallIsNotPaidForAgainUntilSomeoneAsks() throws Exception {
        Review cut = leftBehind(ReviewStatus.PROCESSING, r -> r.setModelCalledAt(Instant.now()));

        queue.onStart();

        assertEquals(ReviewStatus.FAILED, reload(cut).getStatus());
        assertTrue(reload(cut).getErrorMessage().contains("don't pay twice"));
        assertEquals(0, paidCalls.get());
        assertEquals(0, posts.get());

        deliver("sha-cut"); // the same commit can be tried again
        assertEquals(2, reviews.count());
        assertEquals(1, paidCalls.get());
    }

    @Test
    void aReviewCutShortBeforePostingIsPostedWithoutPayingAgain() {
        Review cut = leftBehind(ReviewStatus.PROCESSING, this::alreadyRead);
        finding(cut);

        queue.onStart();

        assertEquals(ReviewStatus.COMPLETE, reload(cut).getStatus());
        assertEquals(0, paidCalls.get());
        assertEquals(1, posts.get());
        assertTrue(bodies.get("github").contains("Saved earlier"));
        assertTrue(comments.findAll().get(0).isPostedToGithub());
    }

    @Test
    void aReviewCutShortRightAfterPostingIsNotPostedTwice() throws Exception {
        deliver("sha-cut");
        String marker = new com.fasterxml.jackson.databind.ObjectMapper().readTree(bodies.get("github")).path("body").asText();
        Review cut = reviews.findAll().get(0);
        assertTrue(marker.contains(cut.getId()));
        // back to how it looked the moment before the result was recorded
        cut.setStatus(ReviewStatus.PROCESSING);
        cut.setLeaseUntil(Instant.now().minusSeconds(5));
        reviews.save(cut);
        comments.findAll().forEach(c -> {
            c.setPostedToGithub(false);
            comments.save(c);
        });
        onGitHub = "[{\"body\":\"someone else\"},{\"body\":\"<!-- review " + cut.getId() + " -->\"}]";

        queue.onStart();

        assertEquals(ReviewStatus.COMPLETE, reload(cut).getStatus());
        assertEquals(1, paidCalls.get());
        assertEquals(1, posts.get());
        assertTrue(comments.findAll().stream().allMatch(ReviewComment::isPostedToGithub));
    }

    @Test
    void aReviewAnotherServerIsStillRunningIsLeftAlone() {
        Review busy = leftBehind(ReviewStatus.PROCESSING, r -> r.setLeaseUntil(Instant.now().plusSeconds(60)));

        queue.onStart();

        assertEquals(ReviewStatus.PROCESSING, reload(busy).getStatus());
        assertEquals(0, paidCalls.get());
    }

    @Test
    void onlyOneOfManyDeliveriesAtTheSameMomentStartsAReview() throws Exception {
        int deliveries = 8;
        CountDownLatch go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(deliveries)) {
            List<Future<?>> sent = new ArrayList<>();
            for (int i = 0; i < deliveries; i++) {
                sent.add(pool.submit(() -> {
                    go.await();
                    send("sha-same").andExpect(status().is2xxSuccessful()); // 202 for the first, 200 for the rest
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : sent) {
                f.get();
            }
        }

        assertEquals(1, reviews.count());
        assertEquals(1, paidCalls.get());
        assertEquals(1, posts.get());
    }

    @Test
    void theDatabaseItselfRefusesASecondReviewOfACommit() {
        leftBehind(ReviewStatus.PENDING, r -> { });

        assertThrows(DataIntegrityViolationException.class, () -> leftBehind(ReviewStatus.PENDING, r -> { }));
    }

    /** A review as a stopped server would have left it. */
    private Review leftBehind(ReviewStatus status, java.util.function.Consumer<Review> change) {
        Review r = new Review();
        r.setRepoFullName("octo/mine");
        r.setPrNumber(3);
        r.setPrTitle("t");
        r.setHeadSha("sha-cut");
        r.setInstallationId(42L);
        r.setStatus(status);
        r.setActiveKey(Review.activeKey("octo/mine", 3, "sha-cut"));
        r.setLeaseUntil(status == ReviewStatus.PROCESSING ? Instant.now().minusSeconds(5) : null);
        change.accept(r);
        return reviews.saveAndFlush(r);
    }

    private void alreadyRead(Review r) {
        r.setModelCalledAt(Instant.now());
        r.setFindingsSavedAt(Instant.now());
        r.setSummary("Read before the restart.");
    }

    private void finding(Review review) {
        ReviewComment c = new ReviewComment();
        c.setReview(review);
        c.setFilePath("A.java");
        c.setLineNumber(2);
        c.setSeverity("error");
        c.setComment("Saved earlier");
        comments.save(c);
    }

    private Review reload(Review r) {
        return reviews.findById(r.getId()).orElseThrow();
    }

    private void deliver(String sha) throws Exception {
        send(sha).andExpect(status().isAccepted());
    }

    private ResultActions send(String sha) throws Exception {
        String payload = "{\"action\":\"opened\",\"number\":3,\"installation\":{\"id\":" + (tokenStatus == 200 ? 42 : 43) + "},"
                + "\"repository\":{\"full_name\":\"octo/mine\"},"
                + "\"pull_request\":{\"title\":\"t\",\"head\":{\"sha\":\"" + sha + "\"}}}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return mvc.perform(post("/api/webhooks/github")
                        .header("X-GitHub-Event", "pull_request")
                        .header("X-Hub-Signature-256", "sha256=" + HexFormat.of().formatHex(mac.doFinal(payload.getBytes())))
                        .content(payload));
    }
}
