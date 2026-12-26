package love.crysh.btrp.bing;

import love.crysh.btrp.translation.TranslationClient;

import java.time.Duration;

record BingPageParameters(String ig, String iid, long key, String token, Duration ttl, long receivedAtNanos)
        implements TranslationClient.Page {
    @Override
    public String toString() {
        return "BingPageParameters[redacted]";
    }
}
