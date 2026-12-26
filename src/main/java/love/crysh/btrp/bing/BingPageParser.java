package love.crysh.btrp.bing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.translation.TranslationException;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

final class BingPageParser {
    // A stray quote outside an attribute value must not swallow subsequent tags.
    private static final String TAG_TAIL = "(?:=\\s*(?:\"[^\"]*\"|'[^']*'|[^\\s<>]++)|[^<>=]++|=)*+";
    private static final Pattern MARKUP = Pattern.compile(
            "<!--.*?(?:-->|\\z)|<(script|style)\\b" + TAG_TAIL + ">(.*?)</\\1\\s*>"
                    + "|<([a-z][\\w:-]*)\\b(" + TAG_TAIL + ")>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "\\s+([^\\s=/'\"<>]+)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+)))?");
    private static final Pattern GLOBAL = Pattern.compile("(?<![\\w$.])(?:window\\s*\\.\\s*)?_G\\s*=\\s*(?=\\{)");
    private static final Pattern IG_FIELD = Pattern.compile("\\s*(?:IG|\"IG\"|'IG')\\s*:\\s*");
    private static final Pattern IG_VALUE = Pattern.compile("(['\"])([a-fA-F0-9]{32})\\1");
    private static final Pattern AUTH = Pattern.compile("\\bvar\\s+params_AbusePreventionHelper\\s*=\\s*(?=\\[)");
    private static final Pattern IID = Pattern.compile("[A-Za-z0-9_.:-]+");
    private final ObjectMapper mapper;

    BingPageParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    BingPageParameters parse(String html, long receivedAt) {
        String ig = null;
        String iid = null;
        JsonNode parameters = null;
        var tags = MARKUP.matcher(html);
        while (tags.find()) {
            if ("script".equalsIgnoreCase(tags.group(1))) {
                String script = tags.group(2);
                if (!script.contains("_G") && !script.contains("params_AbusePreventionHelper")) {
                    continue;
                }
                String code = maskNonCode(script);
                var globals = GLOBAL.matcher(code);
                while (globals.find()) {
                    int start = globals.end();
                    int end = closingAt(code, start, '{', '}');
                    String candidate = findIg(script, code, start + 1, end);
                    if (candidate != null) {
                        if (ig != null) {
                            throw invalid();
                        }
                        ig = candidate;
                    }
                }
                var auth = AUTH.matcher(code);
                while (auth.find()) {
                    if (parameters != null) {
                        throw invalid();
                    }
                    int start = auth.end();
                    int end = closingAt(code, start, '[', ']');
                    try {
                        parameters = mapper.readTree(script.substring(start, end + 1));
                    } catch (JsonProcessingException e) {
                        throw invalid();
                    }
                }
            } else if (tags.group(3) != null) {
                var attributes = ATTRIBUTE.matcher(tags.group(4));
                String id = null;
                String candidate = null;
                int ids = 0;
                int iids = 0;
                while (attributes.find()) {
                    String value = attributes.group(2) != null ? attributes.group(2)
                            : attributes.group(3) != null ? attributes.group(3) : attributes.group(4);
                    switch (attributes.group(1).toLowerCase(Locale.ROOT)) {
                        case "id" -> {
                            ids++;
                            if ("rich_tta".equals(value)) {
                                id = value;
                            }
                        }
                        case "data-iid" -> {
                            iids++;
                            candidate = value;
                        }
                        default -> { }
                    }
                }
                if (id != null) {
                    if (iid != null || ids != 1 || iids != 1 || candidate == null
                            || !IID.matcher(candidate).matches()) {
                        throw invalid();
                    }
                    iid = candidate;
                }
            }
        }

        if (ig == null || iid == null || parameters == null || !parameters.isArray() || parameters.size() != 3
                || !positiveLong(parameters.get(0)) || !parameters.get(1).isTextual()
                || parameters.get(1).textValue().isEmpty() || !positiveLong(parameters.get(2))) {
            throw invalid();
        }
        String token = parameters.get(1).textValue();
        if (token.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw invalid();
        }
        return new BingPageParameters(ig, iid, parameters.get(0).longValue(), token,
                Duration.ofMillis(parameters.get(2).longValue()), receivedAt);
    }

    private static String findIg(String source, String code, int start, int end) {
        String result = null;
        int depth = 0;
        for (int i = start; i < end; i++) {
            char c = code.charAt(i);
            if (depth == 0 && (i == start || c == ',')) {
                int offset = skipWhitespace(code, i == start ? i : i + 1, end);
                var field = IG_FIELD.matcher(source).region(offset, end);
                if (field.lookingAt()) {
                    var value = IG_VALUE.matcher(source).region(field.end(), end);
                    if (result != null || !value.lookingAt()) {
                        throw invalid();
                    }
                    int after = skipWhitespace(code, value.end(), end);
                    if (after < end && code.charAt(after) != ',') {
                        throw invalid();
                    }
                    result = value.group(2);
                }
            }
            if (c == '{' || c == '[' || c == '(') depth++;
            else if (c == '}' || c == ']' || c == ')') depth--;
        }
        return result;
    }

    private static int skipWhitespace(String source, int position, int end) {
        while (position < end && Character.isWhitespace(source.charAt(position))) {
            position++;
        }
        return position;
    }

    private static String maskNonCode(String source) {
        char[] code = source.toCharArray();
        boolean expectsOperand = true;
        var templateDepths = new ArrayDeque<Integer>();
        int templateStart = -1;
        for (int i = 0; i < source.length();) {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (!templateDepths.isEmpty() && templateDepths.peek() == 0) {
                if (c == '\\') {
                    i += 2;
                } else if (c == '$' && next == '{') {
                    templateDepths.pop();
                    templateDepths.push(1);
                    expectsOperand = true;
                    i += 2;
                } else {
                    if (c == '`') {
                        templateDepths.pop();
                        if (templateDepths.isEmpty()) {
                            Arrays.fill(code, templateStart, i + 1, '\0');
                            templateStart = -1;
                        }
                        expectsOperand = false;
                    }
                    i++;
                }
            } else if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && next == '/') {
                int end = i + 2;
                while (end < source.length() && !lineBreak(source.charAt(end))) end++;
                Arrays.fill(code, i, end, ' ');
                i = end;
            } else if (c == '/' && next == '*') {
                int closing = source.indexOf("*/", i + 2);
                int end = closing < 0 ? source.length() : closing + 2;
                Arrays.fill(code, i, end, ' ');
                i = end;
            } else if (c == '`') {
                if (templateDepths.isEmpty()) {
                    templateStart = i;
                }
                templateDepths.push(0);
                i++;
            } else if (c == '\'' || c == '"') {
                int end = quotedEnd(source, i, c);
                Arrays.fill(code, i, end, '\0');
                i = end;
                expectsOperand = false;
            } else if (c == '/' && expectsOperand && next != '=') {
                int end = regexEnd(source, i);
                if (end < 0) {
                    i++;
                } else {
                    Arrays.fill(code, i, end, '\0');
                    i = end;
                    expectsOperand = false;
                }
            } else if (Character.isJavaIdentifierStart(c)) {
                int start = i++;
                while (i < source.length() && Character.isJavaIdentifierPart(source.charAt(i))) i++;
                expectsOperand = switch (source.substring(start, i)) {
                    case "await", "case", "delete", "do", "else", "in", "instanceof",
                         "new", "return", "throw", "typeof", "void", "yield" -> true;
                    default -> false;
                };
            } else if ((c == '+' || c == '-') && next == c) {
                i += 2;
            } else {
                if (!templateDepths.isEmpty() && (c == '{' || c == '}')) {
                    int depth = templateDepths.pop();
                    templateDepths.push(depth + (c == '{' ? 1 : -1));
                }
                expectsOperand = c != ')' && c != ']' && c != '}' && c != '.' && !Character.isDigit(c);
                i++;
            }
        }
        if (templateStart >= 0) {
            Arrays.fill(code, templateStart, code.length, '\0');
        }
        return new String(code);
    }

    private static int quotedEnd(String source, int opening, char quote) {
        for (int i = opening + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '\\') i++;
            else if (c == quote) return i + 1;
        }
        return source.length();
    }

    private static int regexEnd(String source, int opening) {
        boolean inClass = false;
        for (int i = opening + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (lineBreak(c)) return -1;
            if (c == '\\') i++;
            else if (c == '[') inClass = true;
            else if (c == ']') inClass = false;
            else if (c == '/' && !inClass) return i + 1;
        }
        return -1;
    }

    private static boolean lineBreak(char c) {
        return c == '\n' || c == '\r' || c == 0x2028 || c == 0x2029;
    }

    private static int closingAt(String source, int start, char open, char close) {
        int depth = 0;
        for (int i = start; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == open) {
                depth++;
            } else if (c == close && --depth == 0) {
                return i;
            }
        }
        throw invalid();
    }

    private static boolean positiveLong(JsonNode node) {
        return node.isIntegralNumber() && node.canConvertToLong() && node.longValue() > 0;
    }

    private static TranslationException invalid() {
        return new TranslationException(ErrorCode.UPSTREAM_ERROR, "Invalid upstream page parameters");
    }
}
