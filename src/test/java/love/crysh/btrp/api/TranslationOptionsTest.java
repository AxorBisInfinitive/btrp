package love.crysh.btrp.api;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TranslationOptionsTest {
    private static final String HEADER = "snapshotDate\t2026-12-26\nkind\tvalue\tlabel\n";

    @Test
    void keepsRowOrderAndAllowsDirectionalOptionsWithoutSharingLabels() throws Exception {
        var options = TranslationOptions.parse(HEADER + """
                from\tauto-detect\tAuto-detect
                from\ten\tSource English
                both\tzh-Hans\tChinese
                to\ten\tTarget English
                tone\tCasual\tCasual
                """);

        assertEquals(List.of("auto-detect", "en", "zh-Hans"), values(options.from()));
        assertEquals(List.of("zh-Hans", "en"), values(options.to()));
        assertEquals("Source English", options.from().get(1).label());
        assertEquals("Target English", options.to().get(1).label());
        assertThrows(UnsupportedOperationException.class, () -> options.to().clear());
    }

    @ParameterizedTest
    @ValueSource(strings = {"both\ten\tDuplicate", "from\ten\tDuplicate", "to\ten\tDuplicate",
            "tone\tCasual\tDuplicate", "both\tauto-detect\tAuto", "to\tauto-detect\tAuto",
            "other\tfr\tFrench", "both\tfr\t", "both\tfr", "both\tfr\tFrench\tExtra",
            "both\tfr\tFrench\u0000", "both\tfr fr\tFrench"})
    void reportsBadRowsWithResourceAndLineNumber(String row) {
        var error = assertThrows(IOException.class, () -> TranslationOptions.parse(
                HEADER + "both\ten\tEnglish\ntone\tCasual\tCasual\n" + row));

        assertTrue(error.getMessage().startsWith("/btrp/translation-options.tsv:5: "));
    }

    @Test
    void rejectsInvalidMetadataAndMissingDefault() {
        var date = assertThrows(IOException.class, () -> TranslationOptions.parse(
                HEADER.replace("2026-12-26", "2026-02-30")));
        var header = assertThrows(IOException.class, () -> TranslationOptions.parse(
                HEADER.replace("kind\tvalue\tlabel", "value\tlabel")));
        var noDefault = assertThrows(IOException.class, () -> TranslationOptions.parse(
                HEADER + "both\ten\tEnglish\ntone\tFormal\tFormal\n"));

        assertTrue(date.getMessage().contains(".tsv:1:"));
        assertTrue(header.getMessage().contains(".tsv:2:"));
        assertTrue(noDefault.getMessage().contains("default tone"));
    }

    private static List<String> values(List<TranslationOptions.Option> options) {
        return options.stream().map(TranslationOptions.Option::value).toList();
    }
}
