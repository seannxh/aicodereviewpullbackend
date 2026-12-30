package com.sean.code_review;

import com.sean.code_review.model.entity.Review;
import com.sean.code_review.model.entity.ReviewComment;
import com.sean.code_review.repository.ReviewCommentRepository;
import com.sean.code_review.repository.ReviewRepository;
import com.sean.code_review.review.ReviewModel;
import com.sean.code_review.service.GitHubClient;
import com.sean.code_review.service.GitHubException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SecurityAndAccessTest {

    @Autowired MockMvc mvc;
    @Autowired ReviewRepository reviews;
    @Autowired ReviewCommentRepository comments;
    @Autowired ClientRegistrationRepository registrations;
    @MockitoBean GitHubClient github;
    @MockitoBean ReviewModel model;

    @BeforeEach
    void stubs() {
        // "alice" can see and write octo/mine; she cannot see octo/secret
        when(github.permissions(eq("octo/mine"), anyString()))
                .thenReturn(Optional.of(new GitHubClient.Permissions(true, true)));
        when(github.permissions(eq("octo/secret"), anyString())).thenReturn(Optional.empty());
        when(github.permissions(eq("octo/readonly"), anyString()))
                .thenReturn(Optional.of(new GitHubClient.Permissions(true, false)));
        when(github.pullRequest(anyString(), anyInt(), anyString()))
                .thenReturn(new GitHubClient.PullRequest("octo/mine", "Add feature", "abc123", false));
        when(github.diff(anyString(), anyInt(), any())).thenReturn("diff --git a/A.java b/A.java");
        when(model.review(anyString(), anyString())).thenReturn(new ReviewModel.ReviewResult("ok", List.of()));
    }

    private RequestPostProcessor alice() {
        return signedIn("alice");
    }

    private Review saved(String repo) {
        Review r = new Review();
        r.setRepoFullName(repo);
        r.setPrNumber(1);
        r.setPrTitle("t");
        r.setHeadSha("s");
        return reviews.save(r);
    }

    @Test
    void apiRequiresSignIn() throws Exception {
        mvc.perform(get("/api/reviews")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void healthIsPublicAndOtherEndpointsAreNot() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/actuator/env").with(alice())).andExpect(status().isForbidden());
    }

    @Test
    void meReturnsTheSignedInUser() throws Exception {
        mvc.perform(get("/api/auth/me").with(alice()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.githubUsername").value("alice"));
    }

    @Test
    void usersOnlySeeReviewsForRepositoriesTheyCanRead() throws Exception {
        Review mine = saved("octo/mine");
        Review secret = saved("octo/secret");

        mvc.perform(get("/api/reviews").with(alice()))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].repoFullName").value("octo/mine"));
        mvc.perform(get("/api/reviews/" + mine.getId()).with(alice())).andExpect(status().isOk());
        mvc.perform(get("/api/reviews/" + secret.getId()).with(alice())).andExpect(status().isNotFound());
    }

    @Test
    void manualReviewNeedsCsrfTokenAllowedOwnerAndWriteAccess() throws Exception {
        String ok = "{\"repository\":\"https://github.com/octo/mine\",\"prNumber\":7}";
        mvc.perform(post("/api/reviews").with(alice()).contentType(MediaType.APPLICATION_JSON).content(ok))
                .andExpect(status().isForbidden()); // no CSRF token
        mvc.perform(request("{\"repository\":\"stranger/repo\",\"prNumber\":1}")).andExpect(status().isForbidden());
        mvc.perform(request("{\"repository\":\"octo/readonly\",\"prNumber\":1}")).andExpect(status().isNotFound());
        mvc.perform(request("{\"repository\":\"octo/../../user\",\"prNumber\":1}")).andExpect(status().isBadRequest());
        mvc.perform(request("{\"repository\":\"octo/mine\",\"prNumber\":0}")).andExpect(status().isBadRequest());
        assertEquals(0, reviews.count());

        mvc.perform(request(ok)).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("complete"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String json) {
        return post("/api/reviews").with(alice()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    @Test
    void webhookRejectsBadSignatures() throws Exception {
        mvc.perform(post("/api/webhooks/github").header("X-GitHub-Event", "pull_request")
                        .header("X-Hub-Signature-256", "sha256=00").content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/webhooks/github").header("X-GitHub-Event", "pull_request").content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void webhookReviewsAllowedOwnersOnceAndIgnoresOthers() throws Exception {
        // installation id 0: with no App configured the processor fails the review, but it is queued exactly once
        mvc.perform(webhook(payload("stranger/repo"))).andExpect(status().isOk());
        assertEquals(0, reviews.count());

        mvc.perform(webhook(payload("octo/mine"))).andExpect(status().isAccepted());
        assertEquals(1, reviews.count());
    }

    @Test
    void aWebhookReviewWithoutAWorkingAppSaysWhy() throws Exception {
        mvc.perform(webhook(payload("octo/mine"))).andExpect(status().isAccepted());

        assertEquals("The GitHub App is not installed on this repository", reviews.findAll().get(0).getErrorMessage());
    }

    @Test
    void turningEverythingOffStopsWebhookAndManualReviewsWithoutCallingTheModel() throws Exception {
        mvc.perform(toggle("/api/reviewer", "octo", "{\"on\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.on").value(false))
                .andExpect(jsonPath("$.offBy").value("octo"));

        mvc.perform(webhook(payload("octo/mine"))).andExpect(status().isOk());
        mvc.perform(request(MANUAL)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("turned off")));
        assertEquals(1, reviews.count());
        assertEquals("The reviewer was off when this pull request changed.", reviews.findAll().get(0).getErrorMessage());
        verify(model, never()).review(anyString(), anyString());

        mvc.perform(toggle("/api/reviewer", "octo", "{\"on\":true}")).andExpect(jsonPath("$.on").value(true));
        mvc.perform(request(MANUAL)).andExpect(status().isAccepted());
        assertEquals(2, reviews.count()); // the skipped one was another pull request, so it stays listed
    }

    @Test
    void onlyAnAllowedOwnerCanFlipTheMainSwitch() throws Exception {
        mvc.perform(toggle("/api/reviewer", "alice", "{\"on\":false}")).andExpect(status().isForbidden());
        mvc.perform(put("/api/reviewer").with(signedIn("octo")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"on\":false}")).andExpect(status().isForbidden()); // no CSRF token
        // a body without a value must not count as "off"
        mvc.perform(toggle("/api/reviewer", "octo", "{}")).andExpect(status().isBadRequest());

        mvc.perform(get("/api/reviewer").with(alice()))
                .andExpect(jsonPath("$.on").value(true))
                .andExpect(jsonPath("$.canChange").value(false));
    }

    @Test
    void oneRepositoryCanBeTurnedOffByPeopleWhoCanWriteToIt() throws Exception {
        saved("octo/mine");
        saved("octo/secret");
        // GitHub ignores case in names, so the switch has to as well
        when(github.permissions(eq("Octo/Mine"), anyString()))
                .thenReturn(Optional.of(new GitHubClient.Permissions(true, true)));
        mvc.perform(toggle("/api/reviewer/repositories", "alice", "{\"repository\":\"octo/readonly\",\"on\":false}"))
                .andExpect(status().isNotFound());

        mvc.perform(toggle("/api/reviewer/repositories", "alice", "{\"repository\":\"Octo/Mine\",\"on\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.on").value(true))
                .andExpect(jsonPath("$.repositories", hasSize(1))) // octo/secret is not visible to alice
                .andExpect(jsonPath("$.repositories[0].on").value(false));

        mvc.perform(webhook(payload("octo/mine"))).andExpect(status().isOk());
        verify(model, never()).review(anyString(), anyString());
        mvc.perform(webhook(payload("octo/other"))).andExpect(status().isAccepted());
    }

    @Test
    void aTitleCanAskToSkipTheReview() throws Exception {
        String body = payload("octo/mine").replace("\"title\":\"t\"", "\"title\":\"Bump deps [Skip Review]\"");
        mvc.perform(webhook(body)).andExpect(status().isOk());
        mvc.perform(webhook(body.replace("\"sha\":\"", "\"sha\":\"next"))).andExpect(status().isOk());

        // one entry however many commits were skipped, and it doesn't use up the daily limit
        mvc.perform(get("/api/reviews").with(alice()))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].skipped").value(true))
                .andExpect(jsonPath("$[0].status").value("failed"))
                .andExpect(jsonPath("$[0].errorMessage").value("Its title asks to skip the review."));
        mvc.perform(get("/api/reviewer").with(alice())).andExpect(jsonPath("$.reviewsToday").value(0));
        verify(model, never()).review(anyString(), anyString());
    }

    @Test
    void aSkippedPullRequestIsReviewedOnlyWhenSomeoneAsks() throws Exception {
        when(github.diff(anyString(), anyInt(), any())).thenReturn(CHANGE);
        String skipped = payload("octo/mine").replace("\"title\":\"t\"", "\"title\":\"t [skip review]\"");
        mvc.perform(webhook(skipped)).andExpect(status().isOk());
        int number = reviews.findAll().get(0).getPrNumber();

        mvc.perform(request("{\"repository\":\"octo/mine\",\"prNumber\":" + number + "}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.skipped").value(false))
                .andExpect(jsonPath("$.status").value("complete"));

        assertEquals(1, reviews.count()); // the review took the place of the skipped entry
        verify(model, times(1)).review(anyString(), anyString());
    }

    @Test
    void aFailedReviewCanBeRetriedAndNeverRetriesItself() throws Exception {
        when(github.diff(anyString(), anyInt(), any())).thenReturn(CHANGE);
        when(model.review(anyString(), anyString()))
                .thenThrow(new ReviewModel.ReviewModelException("The AI service could not be reached"))
                .thenReturn(new ReviewModel.ReviewResult("ok", List.of()));
        mvc.perform(request(MANUAL)).andExpect(jsonPath("$.status").value("failed"));
        verify(model, times(1)).review(anyString(), anyString());

        mvc.perform(request(MANUAL)).andExpect(jsonPath("$.status").value("complete"));
        verify(model, times(2)).review(anyString(), anyString());
    }

    @Test
    void askingTwiceWhileAReviewIsRunningReturnsTheSameOne() throws Exception {
        Review running = saved("octo/mine"); // still pending
        running.setPrNumber(7);
        running.setHeadSha("abc123");
        reviews.save(running);

        mvc.perform(request(MANUAL)).andExpect(status().isAccepted()).andExpect(jsonPath("$.id").value(running.getId()));
        assertEquals(1, reviews.count());
    }

    @Test
    void aFinishedReviewCanBeAskedForAgain() throws Exception {
        mvc.perform(request(MANUAL)).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("complete"));
        mvc.perform(request(MANUAL)).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("complete"));

        assertEquals(2, reviews.count());
        // only the newest one holds the commit's place
        assertEquals(1, reviews.findAll().stream().filter(r -> r.getActiveKey() != null).count());
    }

    @Test
    void aTransferredRepositoryIsCheckedUnderItsNewOwner() throws Exception {
        when(github.pullRequest(anyString(), anyInt(), anyString()))
                .thenReturn(new GitHubClient.PullRequest("stranger/mine", "Add feature", "abc123", false));
        mvc.perform(request(MANUAL)).andExpect(status().isForbidden());
        assertEquals(0, reviews.count());
    }

    @Test
    void anExpiredGitHubTokenAsksForANewSignIn() throws Exception {
        saved("octo/mine");
        when(github.permissions(eq("octo/mine"), anyString())).thenThrow(new GitHubException("HTTP 401", 401));
        mvc.perform(get("/api/reviews").with(alice())).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Sign in again")));
    }

    private ReviewComment finding(Review review, String path, int line) {
        ReviewComment c = new ReviewComment();
        c.setReview(review);
        c.setFilePath(path);
        c.setLineNumber(line);
        c.setSeverity("error");
        c.setComment("problem");
        return comments.save(c);
    }

    @Test
    void aFindingCanBeMarkedFixedAndOpenedAgain() throws Exception {
        Review review = saved("octo/mine");
        String path = "/api/reviews/" + review.getId() + "/comments/" + finding(review, "A.java", 2).getId();

        mvc.perform(toggle(path, "alice", "{\"resolution\":\"fixed\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.comments[0].resolution").value("fixed"))
                .andExpect(jsonPath("$.counts.resolved").value(1));
        mvc.perform(toggle(path, "alice", "{\"resolution\":\"open\"}")).andExpect(jsonPath("$.counts.resolved").value(0));
        mvc.perform(toggle(path, "alice", "{}")).andExpect(status().isBadRequest());

        Review readonly = saved("octo/readonly");
        String other = "/api/reviews/" + readonly.getId() + "/comments/" + finding(readonly, "A.java", 2).getId();
        mvc.perform(toggle(other, "alice", "{\"resolution\":\"fixed\"}")).andExpect(status().isForbidden());
    }

    @Test
    void codeAroundAFindingIsReadWithTheViewersToken() throws Exception {
        Review review = saved("octo/mine");
        ReviewComment inFile = finding(review, "src/A.java", 2);
        finding(review, "src/A.java", 99);          // past the end of the file
        finding(review, "../../user", 1);           // must never reach GitHub
        when(github.file(eq("octo/mine"), eq("src/A.java"), eq("s"), anyString()))
                .thenReturn(Optional.of("one\ntwo\nthree"));

        mvc.perform(get("/api/reviews/" + review.getId() + "/code").with(alice())).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$['" + inFile.getId() + "'].firstLine").value(1))
                .andExpect(jsonPath("$['" + inFile.getId() + "'].lines", hasSize(3)));
        verify(github, never()).file(anyString(), contains(".."), anyString(), anyString());
        mvc.perform(get("/api/reviews/" + saved("octo/secret").getId() + "/code").with(alice()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rulesReachTheModelAndDropLesserFindings() throws Exception {
        mvc.perform(toggle("/api/reviewer/rules", "alice", "{\"instructions\":\"x\",\"minSeverity\":\"error\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/reviewer/rules").with(alice())).andExpect(status().isForbidden());
        mvc.perform(toggle("/api/reviewer/rules", "octo", "{\"instructions\":\"x\",\"minSeverity\":\"loud\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(toggle("/api/reviewer/rules", "octo",
                "{\"instructions\":\" Focus on money \",\"minSeverity\":\"warning\"}")).andExpect(status().isOk());

        when(github.diff(anyString(), anyInt(), any())).thenReturn(
                "diff --git a/A.java b/A.java\n--- a/A.java\n+++ b/A.java\n@@ -1,1 +1,2 @@\n a\n+b\n");
        when(model.review(anyString(), eq("Focus on money"))).thenReturn(new ReviewModel.ReviewResult("ok", List.of(
                new ReviewModel.Finding("A.java", 2, "warning", "keep", ""),
                new ReviewModel.Finding("A.java", 2, "suggestion", "drop", ""))));
        when(github.createReview(anyString(), anyInt(), any(), anyString(), anyList(), anyString())).thenReturn(true);

        mvc.perform(request(MANUAL)).andExpect(status().isAccepted());
        assertEquals(1, comments.count());
        assertEquals("keep", comments.findAll().get(0).getComment());
    }

    private static final String CHANGE =
            "diff --git a/A.java b/A.java\n--- a/A.java\n+++ b/A.java\n@@ -1,1 +1,2 @@\n a\n+b\n";
    private static final String MANUAL = "{\"repository\":\"octo/mine\",\"prNumber\":7}";

    private RequestPostProcessor signedIn(String login) {
        return oauth2Login()
                .clientRegistration(registrations.findByRegistrationId("github"))
                .attributes(a -> a.putAll(Map.of("login", login, "avatar_url", "http://a/x.png")));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder toggle(
            String path, String login, String json) {
        return put(path).with(signedIn(login)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String payload(String repo) {
        return "{\"action\":\"opened\",\"number\":3,\"repository\":{\"full_name\":\"" + repo + "\"},"
                + "\"pull_request\":{\"title\":\"t\",\"draft\":false,\"head\":{\"sha\":\"abc\"}}}";
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder webhook(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-webhook-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        return post("/api/webhooks/github").header("X-GitHub-Event", "pull_request")
                .header("X-Hub-Signature-256", signature).content(body);
    }
}
