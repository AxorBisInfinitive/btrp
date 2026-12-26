package love.crysh.btrp.bing;

import love.crysh.btrp.translation.TranslationClient;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

final class BingRequestFactory {
    private final URI origin;

    BingRequestFactory(URI origin) {
        this.origin = origin;
    }

    HttpRequest page(Duration timeout) {
        return builder(origin.resolve("/translator"), timeout)
                .header("Accept", "text/html")
                .GET().build();
    }

    HttpRequest.BodyPublisher translationBody(BingPageParameters page, TranslationClient.Input input) {
        String toneField = "Standard".equals(input.tone()) ? "" : "&tone=" + encode(input.tone());
        String form = "fromLang=" + encode(input.from()) + "&to=" + encode(input.to())
                + toneField + "&text=" + encode(input.text())
                + "&token=" + encode(page.token()) + "&key=" + page.key();
        return HttpRequest.BodyPublishers.ofString(form, StandardCharsets.UTF_8);
    }

    HttpRequest translation(BingPageParameters page, HttpRequest.BodyPublisher body, long sequence, Duration timeout) {
        String query = "isVertical=1&&IG=" + encode(page.ig()) + "&IID=" + encode(page.iid()) + "&SFX=" + sequence;
        return builder(origin.resolve("/ttranslatev3?" + query), timeout)
                .header("Accept", "application/json")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(body).build();
    }

    private static HttpRequest.Builder builder(URI uri, Duration timeout) {
        return HttpRequest.newBuilder(uri).timeout(timeout).header("User-Agent", "BTRP/0.1.0-SNAPSHOT");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
