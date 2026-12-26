package love.crysh.btrp.bing;

import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.Json;
import love.crysh.btrp.translation.TranslationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class BingParsersTest {
    private static final String HEX = "1234567890ABCDEF1234567890ABCDEF";
    private final BingPageParser pages = new BingPageParser(Json.mapper());
    private final BingResponseParser responses = new BingResponseParser(Json.mapper());

    @Test
    void extractsOnlyTheMainComponentAndGlobalIg() {
        String html = """
                <!-- <div id="rich_tta" data-iid="fake"> -->
                <script>var s = '<div id="rich_tta" data-iid="wrong">';</script>
                <div id='other' data-iid="SERP.9999"></div>
                <div
                  data-iid='translator.5023' id='rich_tta')">
                  <div id="nested" data-iid="SERP.9998"></div>
                </div>
                <script>
                window._G = {ST:(typeof si_ST!=="undefined"?si_ST:new Date),
                    extra:{IG:"0987654321FEDCBA0987654321FEDCBA"}, IG:"%s"};
                var params_AbusePreventionHelper = [
                    123, "escaped\\"]abc", 3600000
                ];
                </script>
                """.formatted(HEX);
        var result = pages.parse(html, 100);
        assertEquals(HEX, result.ig());
        assertEquals("translator.5023", result.iid());
        assertEquals(123, result.key());
        assertEquals("escaped\"]abc", result.token());
        assertEquals(Duration.ofHours(1), result.ttl());
        assertEquals(100, result.receivedAtNanos());
        assertFalse(result.toString().contains(result.token()));
    }

    @Test
    void ignoresDeclarationsInCommentsAndLiterals() {
        String html = """
                <div id="rich_tta" data-iid="SERP.1"></div>
                <script>
                // window._G={IG:"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"};
                /* var params_AbusePreventionHelper=[1,"stale",100]; */
                const sample = 'var params_AbusePreventionHelper=[1,"stale",100];';
                const example = "window._G={IG:'AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'};";
                const template = `var params_AbusePreventionHelper=[1,"stale",100];`;
                const nested = `sample ${ {rendered:`var params_AbusePreventionHelper=[1,"stale",100];`} }`;
                const sampleRegex = /var params_AbusePreventionHelper=[1,"stale",100];/;
                window._G={ /* IG:"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", */ IG:"%s" /* trailing */ };
                var /* source */ params_AbusePreventionHelper=[2,"fixture",500];
                </script>
                """.formatted(HEX);
        var result = pages.parse(html, 0);
        assertEquals(HEX, result.ig());
        assertEquals(2, result.key());
        assertEquals("fixture", result.token());
    }

    @Test
    void rejectsCommentOnlyAndGenuinelyDuplicateDeclarations() {
        String main = "<div id='rich_tta' data-iid='SERP.1'></div><script>window._G={IG:'" + HEX + "'};";
        String auth = "var params_AbusePreventionHelper=[1,\"fixture\",100];";
        assertThrows(TranslationException.class, () -> pages.parse(main + "/*" + auth + "*/</script>", 0));
        assertThrows(TranslationException.class, () -> pages.parse(main + auth + auth + "</script>", 0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[1,\"token\"]", "[1,\"token\",0]", "[1,\"token\",-1]",
            "[1.0,\"token\",100]", "[9223372036854775808,\"token\",100]", "[1,\"\",100]",
            "[1,\"token\",\"100\"]", "[1,\"token\",100,0]", "[1,\"token\",100,]"})
    void rejectsMalformedPageData(String array) {
        String html = "<div id='rich_tta' data-iid='SERP.1'></div><script>_G={IG:'"
                + HEX + "'}; var params_AbusePreventionHelper=" + array + ";</script>";
        assertEquals(ErrorCode.UPSTREAM_ERROR, assertThrows(TranslationException.class,
                () -> pages.parse(html, 0)).code());
    }

    @Test
    void rejectsMissingOrAmbiguousMainComponent() {
        String data = "<script>_G={IG:'" + HEX + "'}; var params_AbusePreventionHelper=[1,'x',2];</script>"
                .replace("'x'", "\"x\"");
        assertThrows(TranslationException.class, () -> pages.parse(data, 0));
        String component = "<div data-iid='SERP.1' id='rich_tta'></div>";
        assertThrows(TranslationException.class, () -> pages.parse(data + component + component, 0));
    }

    @Test
    void onlyTheFirstPrimaryTranslationIsReturned() {
        String body = """
                [{"translations":[{"text":"  result\\n","to":"ZH-hans"},{"text":"second","to":"zh-Hans"}],
                  "usedLLM":true},{"inputTransliteration":"other"}]
                """;
        assertEquals("  result\n", parse(body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "<html>", "{\"ShowCaptcha\":false}", "[]", "[{}]", "[{\"translations\":[]}]",
            "[{\"translations\":[{\"text\":2,\"to\":\"zh-Hans\"}]}]",
            "[{\"translations\":[{\"text\":\"x\"}]}]",
            "[{\"translations\":[{\"text\":\"x\",\"to\":\"en\"}]}]",
            "[{\"translations\":[{\"text\":\"\",\"to\":\"zh-Hans\"}]}] {}",
            "[{\"translations\":[{}, {\"text\":\"x\",\"to\":\"zh-Hans\"}]}]"})
    void rejectsInvalidPrimaryTranslation(String body) {
        assertEquals(ErrorCode.UPSTREAM_ERROR, assertThrows(TranslationException.class, () -> parse(body)).code());
    }

    private String parse(String body) {
        return responses.parse(body.getBytes(StandardCharsets.UTF_8), "zh-Hans");
    }
}
