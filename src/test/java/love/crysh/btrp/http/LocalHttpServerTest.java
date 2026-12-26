package love.crysh.btrp.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.translation.TranslationClient;
import love.crysh.btrp.translation.TranslationService;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class LocalHttpServerTest {
    @Test
    void failedSessionResponseClosesTheUndeliveredSession() throws Exception {
        TranslationClient upstream = new TranslationClient() {
            @Override
            public Page fetchPage(Duration timeout) {
                return new Page() {
                    public long receivedAtNanos() { return 0; }
                    public Duration ttl() { return Duration.ofHours(1); }
                };
            }

            @Override
            public PreparedTranslation prepareTranslation(Page page, Input input) {
                throw new AssertionError("Unexpected translation");
            }
        };

        try (var service = new TranslationService(upstream, () -> 0, 1);
             var server = new LocalHttpServer(0, Json.mapper(), service, 0)) {
            server.start();
            var exchange = new FailingSessionExchange(server.uri().getAuthority());

            server.handle(exchange);

            assertEquals(201, exchange.getResponseCode());
            assertTrue(exchange.writeAttempted);
            assertNotNull(service.createSession().sessionId(), "The failed 201 must not hold the only slot");
        }
    }

    private static final class FailingSessionExchange extends HttpExchange {
        private final Headers request = new Headers();
        private final Headers response = new Headers();
        private int status = -1;
        private boolean writeAttempted;

        FailingSessionExchange(String host) {
            request.set("Host", host);
            request.set("Content-Type", "application/json");
        }

        @Override public Headers getRequestHeaders() { return request; }
        @Override public Headers getResponseHeaders() { return response; }
        @Override public URI getRequestURI() { return URI.create("/sessions"); }
        @Override public String getRequestMethod() { return "POST"; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() {}
        @Override public InputStream getRequestBody() {
            return new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8));
        }
        @Override public OutputStream getResponseBody() {
            return new OutputStream() {
                @Override public void write(int b) throws IOException {
                    writeAttempted = true;
                    throw new IOException("Fixture client disconnected");
                }
            };
        }
        @Override public void sendResponseHeaders(int status, long length) { this.status = status; }
        @Override public InetSocketAddress getRemoteAddress() { return null; }
        @Override public int getResponseCode() { return status; }
        @Override public InetSocketAddress getLocalAddress() { return null; }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) {}
        @Override public void setStreams(InputStream input, OutputStream output) {}
        @Override public HttpPrincipal getPrincipal() { return null; }
    }
}
