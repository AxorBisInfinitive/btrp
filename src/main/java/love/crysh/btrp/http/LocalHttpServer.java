package love.crysh.btrp.http;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.TranslateRequest;
import love.crysh.btrp.api.TranslationOptions;
import love.crysh.btrp.translation.TranslationException;
import love.crysh.btrp.translation.TranslationService;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class LocalHttpServer implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(LocalHttpServer.class.getName());
    private static final Map<String, String> METHODS = Map.of(
            "/health", "GET", "/sessions", "POST", "/translate", "POST",
            "/translate/options", "GET", "/sessions/close", "POST");

    private final HttpServer server;
    private final ExecutorService executor;
    private final TranslationService service;
    private final TranslationOptions options;
    private final JsonHttp json;
    private final int stopSeconds;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicLong requests = new AtomicLong();

    public LocalHttpServer(int port, ObjectMapper mapper, TranslationService service, int stopSeconds) throws IOException {
        this.options = TranslationOptions.load();
        this.service = service;
        this.json = new JsonHttp(mapper);
        this.stopSeconds = stopSeconds;
        var address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        this.server = HttpServer.create(address, 32);
        this.executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", this::handle);
    }

    public void start() {
        server.start();
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void handle(HttpExchange exchange) {
        long id = requests.incrementAndGet();
        long startedAt = System.nanoTime();
        int status = 0;
        try (exchange) {
            try {
                status = dispatch(exchange);
            } catch (TranslationException e) {
                status = e.code().status();
                LOG.log(e.upstreamStatus() == null ? System.Logger.Level.DEBUG : System.Logger.Level.INFO,
                        "request={0} code={1} upstreamStatus={2}",
                        id, e.code(), e.upstreamStatus());
                json.error(exchange, e);
            } catch (RuntimeException e) {
                status = 500;
                LOG.log(System.Logger.Level.ERROR, "request={0} unexpected local failure type={1}",
                        id, e.getClass().getSimpleName());
                json.error(exchange, new TranslationException(ErrorCode.INTERNAL_ERROR, "Internal server error"));
            }
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "request={0} HTTP connection ended", id);
        } finally {
            LOG.log(System.Logger.Level.INFO, "request={0} status={1} ms={2}",
                    id, status, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt));
        }
    }

    private int dispatch(HttpExchange exchange) throws IOException {
        URI target = exchange.getRequestURI();
        if (!validHost(exchange) || target.isAbsolute() || target.getRawAuthority() != null) {
            throw new TranslationException(ErrorCode.INVALID_REQUEST, "Invalid local HTTP target");
        }
        String path = target.getRawPath();
        String method = path == null ? null : METHODS.get(path);
        if (method == null) {
            throw new TranslationException(ErrorCode.NOT_FOUND, "Endpoint not found");
        }
        if (!method.equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().set("Allow", method);
            throw new TranslationException(ErrorCode.METHOD_NOT_ALLOWED, "Method not allowed");
        }
        if (target.getRawQuery() != null) {
            throw new TranslationException(ErrorCode.INVALID_REQUEST, "Query parameters are not supported");
        }

        switch (path) {
            case "/health" -> {
                json.write(exchange, 200, Map.of("status", "ok"));
                return 200;
            }
            case "/sessions" -> {
                if (!json.readObject(exchange).isEmpty()) {
                    throw new TranslationException(ErrorCode.INVALID_REQUEST, "Expected an empty JSON object");
                }
                var session = service.createSession();
                boolean delivered = false;
                try {
                    json.write(exchange, 201, session);
                    delivered = true;
                } finally {
                    if (!delivered) {
                        service.closeSession(session.sessionId());
                    }
                }
                return 201;
            }
            case "/translate" -> {
                var request = TranslateRequest.parse(json.readObject(exchange));
                json.write(exchange, 200, service.translate(request));
                return 200;
            }
            case "/translate/options" -> {
                json.write(exchange, 200, options);
                return 200;
            }
            case "/sessions/close" -> {
                var request = json.readObject(exchange);
                if (request.size() != 1 || !request.has("sessionId")) {
                    throw new TranslationException(ErrorCode.INVALID_REQUEST, "Expected only sessionId");
                }
                service.closeSession(TranslateRequest.sessionId(request));
                exchange.getResponseHeaders().set("Cache-Control", "no-store");
                exchange.sendResponseHeaders(204, -1);
                return 204;
            }
            default -> throw new IllegalStateException("Missing handler for a registered route");
        }
    }

    private boolean validHost(HttpExchange exchange) {
        var headers = exchange.getRequestHeaders().get("Host");
        if (headers == null || headers.size() != 1) {
            return false;
        }
        String host = headers.getFirst();
        int port = server.getAddress().getPort();
        return host.equalsIgnoreCase("localhost:" + port) || host.equals("127.0.0.1:" + port)
                || (port == 80 && (host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1")));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        server.stop(stopSeconds);
        service.close();
        executor.shutdownNow();
        try {
            executor.awaitTermination(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
