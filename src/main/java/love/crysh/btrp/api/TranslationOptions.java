package love.crysh.btrp.api;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public record TranslationOptions(String snapshotDate, List<Option> from, List<Option> to, Tone tone) {
    private static final String RESOURCE = "/btrp/translation-options.tsv";
    private static final String DATE_PREFIX = "snapshotDate\t";
    private static final String HEADER = "kind\tvalue\tlabel";
    private static final Pattern VALUE = Pattern.compile("[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*");

    public record Option(String value, String label) {}

    public record Tone(@JsonProperty("default") String defaultValue, List<Option> options) {}

    public static TranslationOptions load() throws IOException {
        try (var stream = TranslationOptions.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) {
                throw new IOException("Missing resource " + RESOURCE);
            }
            String contents;
            try {
                contents = Json.utf8(stream.readAllBytes());
            } catch (IOException e) {
                throw new IOException("Cannot read " + RESOURCE + " as UTF-8", e);
            }
            return parse(contents);
        }
    }

    static TranslationOptions parse(String contents) throws IOException {
        List<String> lines = contents.lines().toList();
        String snapshotDate = snapshotDate(lines.isEmpty() ? "" : lines.getFirst());
        if (lines.size() < 2 || !HEADER.equals(lines.get(1))) {
            throw invalid(2, "Expected kind, value and label columns");
        }

        Map<String, Option> from = new LinkedHashMap<>();
        Map<String, Option> to = new LinkedHashMap<>();
        Map<String, Option> tone = new LinkedHashMap<>();
        for (int i = 2; i < lines.size(); i++) {
            int line = i + 1;
            String[] fields = lines.get(i).split("\t", -1);
            if (fields.length != 3 || fields[1].length() > 64 || !VALUE.matcher(fields[1]).matches()
                    || fields[2].isBlank() || fields[2].codePoints().anyMatch(Character::isISOControl)) {
                throw invalid(line, "Invalid option row");
            }
            var option = new Option(fields[1], fields[2]);
            switch (fields[0]) {
                case "both" -> {
                    add(from, option, line, "from");
                    addTarget(to, option, line);
                }
                case "from" -> add(from, option, line, "from");
                case "to" -> addTarget(to, option, line);
                case "tone" -> add(tone, option, line, "tone");
                default -> throw invalid(line, "Unknown option kind");
            }
        }
        if (from.isEmpty() || to.isEmpty() || !tone.containsKey(TranslateRequest.DEFAULT_TONE)) {
            throw new IOException(RESOURCE + ": Expected both language lists and the default tone");
        }
        return new TranslationOptions(snapshotDate, List.copyOf(from.values()), List.copyOf(to.values()),
                new Tone(TranslateRequest.DEFAULT_TONE, List.copyOf(tone.values())));
    }

    private static String snapshotDate(String line) throws IOException {
        if (line.startsWith(DATE_PREFIX)) {
            try {
                return LocalDate.parse(line.substring(DATE_PREFIX.length())).toString();
            } catch (DateTimeParseException ignored) {
                // Use the same diagnostic for missing and malformed dates.
            }
        }
        throw invalid(1, "Expected snapshotDate followed by an ISO date");
    }

    private static void addTarget(Map<String, Option> to, Option option, int line) throws IOException {
        if ("auto-detect".equals(option.value())) {
            throw invalid(line, "auto-detect is only allowed as a source language");
        }
        add(to, option, line, "to");
    }

    private static void add(Map<String, Option> options, Option option, int line, String field) throws IOException {
        if (options.putIfAbsent(option.value(), option) != null) {
            throw invalid(line, "Duplicate value in " + field + ": " + option.value());
        }
    }

    private static IOException invalid(int line, String message) {
        return new IOException(RESOURCE + ":" + line + ": " + message);
    }
}
