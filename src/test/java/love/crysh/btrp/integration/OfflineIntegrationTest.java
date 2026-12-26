package love.crysh.btrp.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.bing.BingTranslationClient;
import love.crysh.btrp.http.LocalHttpServer;
import love.crysh.btrp.translation.TranslationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class OfflineIntegrationTest {
    private static final String ID = "/sessions";
    private static final String CLOSE = "/sessions/close";
    private static final String TRANSLATE = "/translate";
    private static final String OPTIONS = "/translate/options";
    private final ObjectMapper mapper = Json.mapper();
    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger pages = new AtomicInteger();
    private final List<Submission> posts = new CopyOnWriteArrayList<>();
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    private final CountDownLatch bodyStarted = new CountDownLatch(1);
    private volatile int pageStatus = 200;
    private volatile int postStatus = 200;
    private volatile String postBody;
    private volatile boolean stallBody;
    private HttpServer stub;
    private ExecutorService stubExecutor;
    private LocalHttpServer app;
    private HttpClient browser;
    private HttpClient upstreamClient;

    @BeforeEach
    void start() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        stubExecutor = Executors.newVirtualThreadPerTaskExecutor();
        stub.setExecutor(stubExecutor);
        stub.createContext("/translator", this::page);
        stub.createContext("/ttranslatev3", this::translate);
        stub.start();
        URI origin = URI.create("http://127.0.0.1:" + stub.getAddress().getPort());
        browser = HttpClient.newHttpClient();
        upstreamClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(1)).build();
        var upstream = new BingTranslationClient(upstreamClient, mapper, origin, clock::get);
        var service = new TranslationService(upstream, clock::get, 2, 2,
                Duration.ofSeconds(5), Duration.ofSeconds(2));
        app = new LocalHttpServer(0, mapper, service, 0);
        app.start();
    }

    @AfterEach
    void stop() {
        releaseBody.countDown();
        if (app != null) app.close();
        if (browser != null) browser.shutdownNow();
        if (upstreamClient != null) upstreamClient.shutdownNow();
        if (stub != null) stub.stop(0);
        if (stubExecutor != null) stubExecutor.shutdownNow();
    }

    @Test
    void listsSnapshotOptionsWithoutASessionOrUpstreamRequests() throws Exception {
        var response = call("GET", OPTIONS, null);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("application/json; charset=utf-8", response.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var catalog = read(response);
        assertEquals(4, catalog.size());
        assertEquals("2026-12-26", catalog.path("snapshotDate").asText());
        var from = catalog.path("from");
        var to = catalog.path("to");
        assertEquals(180, from.size());
        assertEquals(179, to.size());
        assertEquals("auto-detect", from.get(0).path("value").asText());
        assertEquals("\u81ea\u52a8\u68c0\u6d4b", from.get(0).path("label").asText());
        for (int i = 0; i < to.size(); i++) {
            assertEquals(from.get(i + 1), to.get(i));
        }
        var tone = catalog.path("tone");
        assertEquals(2, tone.size());
        assertEquals("Casual", tone.path("default").asText());
        assertEquals(List.of("Standard", "Casual", "Formal"),
                tone.path("options").valueStream().map(option -> option.path("value").asText()).toList());

        var wrongMethod = call("POST", OPTIONS, "{}");
        assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED");
        assertEquals("GET", wrongMethod.headers().firstValue("Allow").orElseThrow());
        assertError(call("GET", OPTIONS + "?lang=en", null), 400, "INVALID_REQUEST");
        assertEquals(0, pages.get());
        assertTrue(posts.isEmpty());
    }

    @Test
    void omitsToneOnlyForStandardAndStillForwardsValuesOutsideTheCatalog() throws Exception {
        String id = create();
        for (String tone : List.of("Standard", "standard", "Custom")) {
            var body = Map.of("sessionId", id, "text", "test", "from", "unlisted", "to", "en", "tone", tone);
            assertEquals(200, call("POST", TRANSLATE, mapper.writeValueAsString(body)).statusCode());
        }
        assertEquals(3, posts.size());
        assertFalse(posts.getFirst().form().containsKey("tone"));
        assertEquals("standard", posts.get(1).form().get("tone"));
        assertEquals("Custom", posts.get(2).form().get("tone"));
        assertTrue(posts.stream().allMatch(p -> "unlisted".equals(p.form().get("fromLang"))));
    }

    @Test
    void createsOnceAndReusesTheMatchingUpstreamParametersWithoutForwardingCredentials() throws Exception {
        assertEquals(200, call("GET", "/health", null).statusCode());
        assertEquals(0, pages.get());
        String id = create();
        String text = "  A&B + C = 50% # \"\n\u4f60\u597d \ud83d\ude42  ";
        var first = send(translateRequest(id, text, "en", "zh-Hans", false)
                .header("Authorization", "Bearer local-only")
                .header("Cookie", "local=fixture")
                .build());
        assertEquals(200, first.statusCode());
        assertEquals("fixture-zh-Hans", read(first).path("text").asText());
        assertEquals("en", read(first).path("from").asText());
        assertEquals(3, read(first).size());
        assertEquals(200, send(translateRequest(id, "second", "zh-Hans", "en", true).build()).statusCode());
        assertEquals(1, pages.get());
        assertEquals(2, posts.size());
        var wire = posts.getFirst();
        assertEquals(Map.of("isVertical", "1", "IG", "00000000000000000000000000000001",
                "IID", "translator.1", "SFX", "1"), wire.query());
        assertEquals(Map.of("fromLang", "en", "to", "zh-Hans", "tone", "Casual",
                "text", text, "token", "fixture-1", "key", "101"), wire.form());
        assertTrue(wire.rawForm().contains("%2B"));
        assertNull(wire.cookie());
        assertNull(wire.authorization());
        assertEquals("2", posts.get(1).query().get("SFX"));
        assertEquals("Formal", posts.get(1).form().get("tone"));
        assertEquals("fixture-1", posts.get(1).form().get("token"));
    }

    @Test
    void isolatesSessionsAndClosesIdempotentlyBeforeAllowingNewCreations() throws Exception {
        String first = create();
        String second = create();
        assertNotEquals(first, second);
        assertError(call("POST", ID, "{}"), 503, "SERVER_BUSY");
        assertEquals(2, pages.get());
        assertEquals(204, close(first).statusCode());
        assertEquals(204, close(first).statusCode());
        assertError(send(translateRequest(first, "x", "en", "zh-Hans", false).build()),
                404, "SESSION_NOT_FOUND");
        String third = create();
        assertEquals(200, send(translateRequest(second, "second", "en", "zh-Hans", false).build()).statusCode());
        assertEquals(200, send(translateRequest(third, "third", "en", "zh-Hans", false).build()).statusCode());
        assertEquals(List.of("fixture-2", "fixture-3"), posts.stream().map(p -> p.form().get("token")).toList());
        assertEquals(List.of("1", "1"), posts.stream().map(p -> p.query().get("SFX")).toList());
    }

    @Test
    void returnsExactRoutesMediaErrorsAndMalformedJsonBeforeUpstreamCalls() throws Exception {
        assertError(call("POST", "/translate/extra", "{}"), 404, "NOT_FOUND");
        assertError(call("GET", "/%68ealth", null), 404, "NOT_FOUND");
        var wrongMethod = call("GET", ID, null);
        assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED");
        assertEquals("POST", wrongMethod.headers().firstValue("Allow").orElseThrow());
        assertError(call("GET", "/health?x=1", null), 400, "INVALID_REQUEST");
        assertError(call("POST", ID, "{\"extra\":true}"), 400, "INVALID_REQUEST");
        for (String body : List.of("{", "[]", "{} {}", "{\"x\":1,\"x\":2}",
                "{\"sessionId\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"from\":\"en\",\"to\":\"fr\",\"text\":\"\\uD800\"}",
                "{\"sessionId\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"from\":\"en\",\"to\":\"fr\",\"text\":3}",
                "{\"sessionId\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"from\":\"en\",\"to\":\"fr\",\"text\":\"   \"}",
                "{\"sessionId\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"from\":\"en\",\"to\":\"fr\",\"text\":\"ok\",\"tone\":null}",
                "{\"sessionId\":\"AAAAAAAAAAAAAAAAAAAAAA\",\"from\":\"en\",\"to\":\"fr\",\"text\":\"ok\",\"token\":\"x\"}")) {
            assertError(call("POST", TRANSLATE, body), 400, "INVALID_REQUEST");
        }
        var wrongType = send(HttpRequest.newBuilder(app.uri().resolve(ID)).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build());
        assertError(wrongType, 415, "UNSUPPORTED_MEDIA_TYPE");
        var invalidUtf8 = send(post(ID, HttpRequest.BodyPublishers.ofByteArray(new byte[]{'{', (byte) 0xFF, '}'})).build());
        assertError(invalidUtf8, 400, "INVALID_REQUEST");
        var excess = send(post(ID, HttpRequest.BodyPublishers.ofByteArray(new byte[1024 * 1024 + 1])).build());
        assertError(excess, 413, "PAYLOAD_TOO_LARGE");
        try (var raw = new Socket("127.0.0.1", app.uri().getPort())) {
            raw.setSoTimeout(2000);
            raw.getOutputStream().write(("GET /health HTTP/1.1\r\nHost: untrusted.invalid:"
                    + app.uri().getPort() + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            assertTrue(new String(raw.getInputStream().readAllBytes(), StandardCharsets.UTF_8).contains("400 Bad Request"));
        }
        assertEquals(0, pages.get());
        assertEquals(0, posts.size());
    }

    @Test
    void preservesUpstreamRejectionsAndNeverRefreshesOrRetries() throws Exception {
        pageStatus = 403;
        assertError(call("POST", ID, "{}"), 403, "UPSTREAM_FORBIDDEN");
        pageStatus = 302;
        assertError(call("POST", ID, "{}"), 502, "UPSTREAM_ERROR");
        pageStatus = 200;
        String id = create();
        postStatus = 429;
        var rateLimited = send(translateRequest(id, "x", "en", "fr", false).build());
        assertError(rateLimited, 429, "UPSTREAM_RATE_LIMITED");
        assertEquals("30", rateLimited.headers().firstValue("Retry-After").orElseThrow());
        postStatus = 401;
        assertError(send(translateRequest(id, "x", "en", "fr", false).build()), 502, "UPSTREAM_ERROR");
        postStatus = 200;
        postBody = "{\"ShowCaptcha\":false}";
        assertError(send(translateRequest(id, "x", "en", "fr", false).build()), 502, "UPSTREAM_ERROR");
        assertEquals(3, pages.get());
        assertEquals(List.of("1", "2", "3"), posts.stream().map(p -> p.query().get("SFX")).toList());
    }

    @Test
    void expiredSessionDoesNotContactUpstream() throws Exception {
        String id = create();
        clock.set(Duration.ofHours(1).toNanos());
        assertError(send(translateRequest(id, "x", "en", "fr", false).build()), 404, "SESSION_NOT_FOUND");
        assertEquals(1, pages.get());
        assertTrue(posts.isEmpty());
        assertEquals(204, close(id).statusCode());
    }

    @Test
    void limitsFullUpstreamBodySizeAndReadTime() throws Exception {
        String id = create();
        postBody = "x".repeat(1024 * 1024 + 1);
        assertError(send(translateRequest(id, "x", "en", "fr", false).build()), 502, "UPSTREAM_ERROR");
        stallBody = true;
        var request = browser.sendAsync(translateRequest(id, "x", "en", "fr", false).build(),
                HttpResponse.BodyHandlers.ofString());
        try {
            assertTrue(bodyStarted.await(2, TimeUnit.SECONDS));
            assertError(request.get(5, TimeUnit.SECONDS), 504, "UPSTREAM_TIMEOUT");
        } finally {
            releaseBody.countDown();
        }
        assertEquals(1, pages.get());
        assertEquals(2, posts.size());
    }

    private void page(HttpExchange exchange) throws IOException {
        try (exchange) {
            int n = pages.incrementAndGet();
            int status = pageStatus;
            if (status == 302) exchange.getResponseHeaders().set("Location", "/translator");
            exchange.getResponseHeaders().set("Set-Cookie", "upstream=ignored");
            String html = """
                    <div data-iid="translator.%d" id="rich_tta"></div>
                    <script>var _G={IG:"%032x"}; var params_AbusePreventionHelper=[%d,"fixture-%d",3600000];</script>
                    """.formatted(n, n, 100 + n, n);
            write(exchange, status, html);
        }
    }

    private void translate(HttpExchange exchange) throws IOException {
        try (exchange) {
            String encoded = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var form = decode(encoded);
            posts.add(new Submission(decode(exchange.getRequestURI().getRawQuery()), form, encoded,
                    exchange.getRequestHeaders().getFirst("Cookie"), exchange.getRequestHeaders().getFirst("Authorization")));
            if (stallBody) {
                exchange.sendResponseHeaders(200, 0);
                exchange.getResponseBody().write('[');
                exchange.getResponseBody().flush();
                bodyStarted.countDown();
                try {
                    releaseBody.await(7, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            int status = postStatus;
            if (status == 429) exchange.getResponseHeaders().set("Retry-After", "30");
            String body = postBody != null ? postBody : mapper.writeValueAsString(List.of(
                    Map.of("translations", List.of(Map.of("text", "fixture-" + form.get("to"), "to", form.get("to"))))));
            write(exchange, status, body);
        }
    }

    private static void write(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static Map<String, String> decode(String values) {
        Map<String, String> result = new HashMap<>();
        for (String entry : values.split("&")) {
            if (!entry.isEmpty()) {
                String[] parts = entry.split("=", 2);
                result.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private String create() throws Exception {
        var response = call("POST", ID, "{}");
        assertEquals(201, response.statusCode(), response.body());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var body = read(response);
        assertEquals(2, body.size());
        assertEquals(3600, body.path("expiresInSeconds").asLong());
        assertTrue(body.path("sessionId").asText().matches("[A-Za-z0-9_-]{22}"));
        return body.path("sessionId").asText();
    }

    private HttpResponse<String> close(String id) throws Exception {
        return call("POST", CLOSE, mapper.writeValueAsString(Map.of("sessionId", id)));
    }

    private HttpRequest.Builder translateRequest(String id, String text, String from, String to, boolean tone)
            throws IOException {
        Map<String, String> fields = new HashMap<>(Map.of("sessionId", id, "text", text, "from", from, "to", to));
        if (tone) fields.put("tone", "Formal");
        return post(TRANSLATE, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(fields)));
    }

    private HttpRequest.Builder post(String endpoint, HttpRequest.BodyPublisher body) {
        return HttpRequest.newBuilder(app.uri().resolve(endpoint)).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json; charset=utf-8").POST(body);
    }

    private HttpResponse<String> call(String method, String endpoint, String body) throws Exception {
        return send(body == null ? HttpRequest.newBuilder(app.uri().resolve(endpoint)).method(method,
                HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(8)).build()
                : post(endpoint, HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return browser.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private JsonNode read(HttpResponse<String> response) throws IOException {
        return mapper.readTree(response.body());
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws IOException {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, read(response).path("error").path("code").asText());
    }

    private record Submission(Map<String, String> query, Map<String, String> form, String rawForm,
                              String cookie, String authorization) {}
}
