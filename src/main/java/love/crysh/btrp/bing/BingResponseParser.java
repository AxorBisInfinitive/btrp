package love.crysh.btrp.bing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.translation.TranslationException;

import java.io.IOException;

final class BingResponseParser {
    private final ObjectMapper mapper;

    BingResponseParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    String parse(byte[] body, String expectedLanguage) {
        JsonNode root;
        try {
            root = mapper.readTree(Json.utf8(body));
        } catch (IOException e) {
            throw invalid();
        }
        if (root == null || !root.isArray() || root.isEmpty()) {
            throw invalid();
        }
        JsonNode translations = root.get(0).path("translations");
        if (!translations.isArray() || translations.isEmpty()) {
            throw invalid();
        }
        JsonNode primary = translations.get(0);
        JsonNode text = primary.path("text");
        JsonNode to = primary.path("to");
        if (!text.isTextual() || text.textValue().isEmpty() || !to.isTextual()
                || !expectedLanguage.equalsIgnoreCase(to.textValue())
                || text.textValue().codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw invalid();
        }
        return text.textValue();
    }

    private static TranslationException invalid() {
        return new TranslationException(ErrorCode.UPSTREAM_ERROR, "Invalid upstream translation response");
    }
}
