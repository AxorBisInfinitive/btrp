package love.crysh.btrp.translation;

import java.time.Duration;

public interface TranslationClient {
    interface Page {
        long receivedAtNanos();
        Duration ttl();
    }

    record Input(String from, String to, String text, String tone) {
        @Override
        public String toString() {
            return "TranslationInput[redacted]";
        }
    }

    @FunctionalInterface
    interface PreparedTranslation {
        // Start the upstream exchange without waiting for its response.
        SubmittedTranslation submit(long sequence, Duration timeout);
    }

    @FunctionalInterface
    interface SubmittedTranslation {
        String await();
    }

    Page fetchPage(Duration timeout);
    PreparedTranslation prepareTranslation(Page page, Input input);
}
