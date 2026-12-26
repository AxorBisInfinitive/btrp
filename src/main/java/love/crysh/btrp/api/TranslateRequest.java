package love.crysh.btrp.api;

import com.fasterxml.jackson.databind.JsonNode;
import love.crysh.btrp.translation.TranslationException;

import java.util.Set;
import java.util.regex.Pattern;

public record TranslateRequest(String sessionId, String from, String to, String text, String tone) {
    static final String DEFAULT_TONE = "Casual";
    private static final Set<String> FIELDS = Set.of("sessionId", "from", "to", "text", "tone");
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_-]{22}");

    public static TranslateRequest parse(JsonNode object) {
        var names = object.fieldNames();
        while (names.hasNext()) {
            if (!FIELDS.contains(names.next())) {
                throw invalid("Unknown request field");
            }
        }
        String sessionId = sessionId(object);
        String from = language(object, "from");
        String to = language(object, "to");
        String text = string(object, "text");
        if (text.isBlank()) {
            throw invalid("Text must not be blank");
        }
        String tone = object.has("tone") ? string(object, "tone") : DEFAULT_TONE;
        if (tone.isEmpty() || tone.length() > 64) {
            throw invalid("Invalid tone");
        }
        return new TranslateRequest(sessionId, from, to, text, tone);
    }

    public static String sessionId(JsonNode object) {
        String id = string(object, "sessionId");
        if (!SESSION_ID.matcher(id).matches()) {
            throw invalid("Invalid sessionId");
        }
        return id;
    }

    private static String language(JsonNode object, String field) {
        String value = string(object, field);
        if (value.isEmpty() || value.length() > 64
                || space(value.codePointAt(0)) || space(value.codePointBefore(value.length()))
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw invalid("Invalid " + field + " language code");
        }
        return value;
    }

    private static boolean space(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }

    private static String string(JsonNode object, String field) {
        JsonNode node = object.get(field);
        if (node == null) {
            throw invalid("Missing required field: " + field);
        }
        if (!node.isTextual()) {
            throw invalid("Expected a string for " + field);
        }
        String value = node.textValue();
        if (value.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw invalid("Invalid Unicode in " + field);
        }
        return value;
    }

    private static TranslationException invalid(String message) {
        return new TranslationException(ErrorCode.INVALID_REQUEST, message);
    }

    @Override
    public String toString() {
        return "TranslateRequest[redacted]";
    }
}
