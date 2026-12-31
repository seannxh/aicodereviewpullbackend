package com.sean.code_review.security;

import com.sean.code_review.PostgresApp;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** On PostgreSQL. A real sign-in through a fake GitHub, then a restart: the whole server stops and a new one starts on the same data. */
@EnabledIfEnvironmentVariable(named = PostgresApp.URL_VARIABLE, matches = "jdbc:postgresql:.+")
class SignInAfterRestartTest {

    private final MockWebServer github = new MockWebServer();
    private final Queue<String> tokensSeen = new ConcurrentLinkedQueue<>();
    private final OkHttpClient browser = new OkHttpClient.Builder().followRedirects(false).build();
    private final Map<String, String> cookies = new TreeMap<>();
    private ConfigurableApplicationContext app;

    @BeforeEach
    void startGitHub() throws Exception {
        PostgresApp.emptySchema("sign_ins").close();
        github.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String body = switch (request.getPath()) {
                    case "/token" -> "{\"access_token\":\"gh-secret-token\",\"token_type\":\"bearer\",\"scope\":\"\"}";
                    case "/user" -> "{\"id\":7,\"login\":\"alice\",\"name\":\"Alice\",\"avatar_url\":\"\"}";
                    default -> {
                        tokensSeen.add(String.valueOf(request.getHeader("Authorization")));
                        yield "{\"permissions\":{\"pull\":true,\"push\":true}}";
                    }
                };
                return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
            }
        });
        github.start();
    }

    @AfterEach
    void stop() throws IOException {
        if (app != null) {
            app.close();
        }
        github.shutdown();
    }

    @Test
    void aRestartKeepsPeopleSignedInAndTheirTokenWorking() throws Exception {
        start(DataCipherTest.KEY, "");
        assertEquals(401, get("/api/auth/me").code());
        signIn();
        assertTrue(body("/api/auth/me").contains("alice"));

        start(DataCipherTest.KEY, "");
        assertTrue(body("/api/auth/me").contains("alice"));
        db().update("insert into reviews (id, repo_full_name, pr_number, status, created_at) "
                + "values ('r', 'octo/mine', 1, 'COMPLETE', current_timestamp)");
        assertTrue(body("/api/reviews").contains("octo/mine"));
        assertTrue(tokensSeen.contains("Bearer gh-secret-token"));

        // and after swapping the key, as long as the old one is still listed
        start(DataCipherTest.NEXT, DataCipherTest.KEY);
        assertTrue(body("/api/auth/me").contains("alice"));
    }

    @Test
    void nothingInTheTableIsReadableOrEnoughToSignIn() throws Exception {
        start(DataCipherTest.KEY, "");
        signIn();

        List<byte[]> stored = db().queryForList("select attribute_bytes from spring_session_attributes", byte[].class);
        assertFalse(stored.isEmpty());
        for (byte[] bytes : stored) {
            String text = new String(bytes, StandardCharsets.ISO_8859_1);
            assertFalse(text.contains("gh-secret-token") || text.contains("alice") || text.contains("java"), text);
        }

        String id = db().queryForObject("select session_id from spring_session", String.class);
        cookies.put("SESSION", Base64.getEncoder().encodeToString(id.getBytes()));
        assertEquals(401, get("/api/auth/me").code());
        cookies.put("SESSION", Base64.getEncoder().encodeToString((id + ".forged").getBytes()));
        assertEquals(401, get("/api/auth/me").code());
    }

    @Test
    void aLostKeyMeansSigningInAgainNotAnError() throws Exception {
        start(DataCipherTest.KEY, "");
        signIn();

        start(DataCipherTest.NEXT, "");
        assertEquals(401, get("/api/auth/me").code());
        signIn();
        assertTrue(body("/api/auth/me").contains("alice"));
    }

    @Test
    void withoutAKeyItStartsAndStoresNoSignIn() throws Exception {
        start("", "");
        signIn();
        assertTrue(body("/api/auth/me").contains("alice"));
        assertEquals(0, db().queryForObject("select count(*) from spring_session", Integer.class));
    }

    @Test
    void signingOutDeletesTheStoredSignIn() throws Exception {
        start(DataCipherTest.KEY, "");
        signIn();
        get("/api/auth/me"); // hands out the CSRF cookie
        var out = new Request.Builder().url(url("/api/auth/logout")).header("Cookie", cookieHeader())
                .header("X-XSRF-TOKEN", cookies.getOrDefault("XSRF-TOKEN", ""))
                .post(okhttp3.RequestBody.create("", null)).build();
        try (Response response = browser.newCall(out).execute()) {
            assertEquals(204, response.code());
        }
        assertEquals(0, db().queryForObject("select count(*) from spring_session_attributes", Integer.class));
    }

    private void start(String key, String oldKeys) {
        if (app != null) {
            app.close();
        }
        String fake = github.url("/").toString();
        app = PostgresApp.start("sign_ins", "--app.github-api-url=" + fake,
                "--DATA_ENCRYPTION_KEY=" + key, "--DATA_ENCRYPTION_OLD_KEYS=" + oldKeys,
                "--spring.security.oauth2.client.provider.github.token-uri=" + fake + "token",
                "--spring.security.oauth2.client.provider.github.user-info-uri=" + fake + "user");
    }

    private void signIn() throws IOException {
        cookies.clear();
        Response toGitHub = get("/oauth2/authorization/github");
        assertEquals("read:user", okhttp3.HttpUrl.get(toGitHub.header("Location")).queryParameter("scope"));
        String state = okhttp3.HttpUrl.get(Objects.requireNonNull(toGitHub.header("Location"))).queryParameter("state");
        Response back = get("/login/oauth2/code/github?code=x&state=" + java.net.URLEncoder.encode(state, StandardCharsets.UTF_8));
        assertEquals("http://app.test/dashboard", back.header("Location"));
    }

    private Response get(String path) throws IOException {
        Request request = new Request.Builder().url(url(path)).header("Cookie", cookieHeader()).build();
        try (Response response = browser.newCall(request).execute()) {
            for (String cookie : response.headers("Set-Cookie")) {
                String[] pair = cookie.split(";", 2)[0].split("=", 2);
                cookies.put(pair[0], pair[1]);
            }
            return response.newBuilder().body(okhttp3.ResponseBody.create(response.body().string(), null)).build();
        }
    }

    private String body(String path) throws IOException {
        Response response = get(path);
        assertEquals(200, response.code());
        return response.body().string();
    }

    private String url(String path) {
        return "http://localhost:" + app.getEnvironment().getProperty("local.server.port") + path;
    }

    private String cookieHeader() {
        return cookies.entrySet().stream().map(c -> c.getKey() + "=" + c.getValue()).collect(Collectors.joining("; "));
    }

    private JdbcTemplate db() {
        return app.getBean(JdbcTemplate.class);
    }
}
