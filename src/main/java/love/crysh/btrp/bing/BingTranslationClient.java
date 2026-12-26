package love.crysh.btrp.bing;

import com.fasterxml.jackson.databind.ObjectMapper;
import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.translation.TranslationClient;
import love.crysh.btrp.translation.TranslationException;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.CharacterCodingException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;

public final class BingTranslationClient implements TranslationClient {
    private static final System.Logger LOG = System.getLogger(BingTranslationClient.class.getName());
    private static final int MAX_PAGE = 4 * 1024 * 1024;
    private static final int MAX_TRANSLATION = 1024 * 1024;
    public static final URI ORIGIN = URI.create("https://cn.bing.com");

    private final HttpClient client;
    private final BingRequestFactory requests;
    private final BingPageParser pages;
    private final BingResponseParser responses;
    private final LongSupplier nanoTime;

    public BingTranslationClient(HttpClient client, ObjectMapper mapper, URI origin, LongSupplier nanoTime) {
        this.client = client;
        this.requests = new BingRequestFactory(origin);
        this.pages = new BingPageParser(mapper);
        this.responses = new BingResponseParser(mapper);
        this.nanoTime = nanoTime;
    }

    @Override
    public Page fetchPage(Duration timeout) {
        byte[] body = receive(send(requests.page(timeout), MAX_PAGE), timeout, "PAGE_FETCH");
        long receivedAt = nanoTime.getAsLong();
        try {
            return pages.parse(Json.utf8(body), receivedAt);
        } catch (CharacterCodingException e) {
            throw new TranslationException(ErrorCode.UPSTREAM_ERROR, "Invalid upstream page encoding");
        }
    }

    @Override
    public PreparedTranslation prepareTranslation(Page page, Input input) {
        var parameters = (BingPageParameters) page;
        var body = requests.translationBody(parameters, input);
        return (sequence, timeout) -> {
            var exchange = send(requests.translation(parameters, body, sequence, timeout), MAX_TRANSLATION);
            return () -> responses.parse(receive(exchange, timeout, "TRANSLATE"), input.to());
        };
    }

    private Exchange send(HttpRequest request, int limit) {
        long startedAt = System.nanoTime();
        var future = client.sendAsync(request, info -> {
            if (info.statusCode() != 200) {
                return HttpResponse.BodySubscribers.mapping(HttpResponse.BodySubscribers.ofInputStream(),
                        stream -> new WireBody(null, stream));
            }
            var bounded = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), limit);
            return HttpResponse.BodySubscribers.mapping(bounded.apply(info), bytes -> new WireBody(bytes, null));
        });
        return new Exchange(future, startedAt);
    }

    private byte[] receive(Exchange exchange, Duration timeout, String stage) {
        var future = exchange.future();
        long startedAt = exchange.startedAt();
        HttpResponse<WireBody> response;
        try {
            response = future.get(timeout.toNanos() - (System.nanoTime() - startedAt), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            cancel(future);
            throw new TranslationException(ErrorCode.UPSTREAM_TIMEOUT, "Upstream operation timed out");
        } catch (InterruptedException e) {
            cancel(future);
            Thread.currentThread().interrupt();
            throw new TranslationException(ErrorCode.UPSTREAM_ERROR, "Upstream operation interrupted");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof HttpTimeoutException) {
                throw new TranslationException(ErrorCode.UPSTREAM_TIMEOUT, "Upstream operation timed out");
            }
            throw new TranslationException(ErrorCode.UPSTREAM_ERROR, "Upstream communication failed");
        }
        int status = response.statusCode();
        LOG.log(System.Logger.Level.DEBUG, "{0} status={1} ms={2}", stage, status,
                Duration.ofNanos(System.nanoTime() - startedAt).toMillis());
        if (status == 200) {
            return response.body().bytes();
        }
        discard(response.body());
        String retry = response.headers().firstValue("Retry-After").map(BingTranslationClient::retryAfter).orElse(null);
        throw switch (status) {
            case 403 -> new TranslationException(ErrorCode.UPSTREAM_FORBIDDEN, "Upstream refused the request", retry, status);
            case 429 -> new TranslationException(ErrorCode.UPSTREAM_RATE_LIMITED, "Upstream rate limited the request", retry, status);
            default -> new TranslationException(ErrorCode.UPSTREAM_ERROR, "Upstream returned an unexpected status", retry, status);
        };
    }

    private static void cancel(CompletableFuture<HttpResponse<WireBody>> future) {
        if (!future.cancel(true)) {
            future.thenAccept(response -> discard(response.body()));
        }
    }

    private static void discard(WireBody body) {
        if (body.unread() != null) {
            try {
                body.unread().close();
            } catch (IOException ignored) {
                // Do not replace a status that was already received.
            }
        }
    }

    private static String retryAfter(String value) {
        if (value.matches("[0-9]{1,19}")) {
            try {
                Long.parseLong(value);
                return value;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (value.matches("[A-Z][a-z]{2}, [0-9]{2} [A-Z][a-z]{2} [0-9]{4} [0-9]{2}:[0-9]{2}:[0-9]{2} GMT")) {
            try {
                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME);
                return value;
            } catch (DateTimeParseException e) {
                return null;
            }
        }
        return null;
    }

    private record WireBody(byte[] bytes, InputStream unread) {}
    private record Exchange(CompletableFuture<HttpResponse<WireBody>> future, long startedAt) {}
}
