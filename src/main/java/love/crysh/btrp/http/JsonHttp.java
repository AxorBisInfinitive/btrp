package love.crysh.btrp.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.translation.TranslationException;

import java.io.IOException;
import java.util.Map;
import java.util.regex.Pattern;

final class JsonHttp {
    private static final int MAX_REQUEST_BYTES = 1024 * 1024;
    private static final Pattern MEDIA_TYPE = Pattern.compile(
            "application/json(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?",
            Pattern.CASE_INSENSITIVE);
    private final ObjectMapper mapper;

    JsonHttp(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode readObject(HttpExchange exchange) {
        var types = exchange.getRequestHeaders().get("Content-Type");
        if (types == null || types.size() != 1 || !MEDIA_TYPE.matcher(types.getFirst().strip()).matches()) {
            throw new TranslationException(ErrorCode.UNSUPPORTED_MEDIA_TYPE, "Expected UTF-8 application/json");
        }

        try (var input = exchange.getRequestBody()) {
            String length = exchange.getRequestHeaders().getFirst("Content-Length");
            if (length != null && Long.parseLong(length) > MAX_REQUEST_BYTES) {
                throw tooLarge();
            }
            byte[] body = input.readNBytes(MAX_REQUEST_BYTES + 1);
            if (body.length > MAX_REQUEST_BYTES) {
                throw tooLarge();
            }
            JsonNode root = mapper.readTree(Json.utf8(body));
            if (root == null || !root.isObject()) {
                throw new TranslationException(ErrorCode.INVALID_REQUEST, "Expected one JSON object");
            }
            return root;
        } catch (IOException | NumberFormatException e) {
            throw new TranslationException(ErrorCode.INVALID_REQUEST, "Invalid UTF-8 JSON request");
        }
    }

    void write(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    void error(HttpExchange exchange, TranslationException e) throws IOException {
        if (e.retryAfter() != null) {
            exchange.getResponseHeaders().set("Retry-After", e.retryAfter());
        }
        write(exchange, e.code().status(), Map.of("error", Map.of("code", e.code().name(), "message", e.getMessage())));
    }

    private static TranslationException tooLarge() {
        return new TranslationException(ErrorCode.PAYLOAD_TOO_LARGE, "Request body exceeds the local limit");
    }
}
