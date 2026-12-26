package love.crysh.btrp.translation;

import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.TranslateRequest;
import love.crysh.btrp.api.TranslateResponse;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.function.LongSupplier;

public final class TranslationService implements AutoCloseable {
    public static final int DEFAULT_SESSION_CAPACITY = 16;
    private final TranslationClient upstream;
    private final SessionStore sessions;
    private final LongSupplier clock;
    private final Semaphore operations;
    private final Duration taskTimeout;
    private final Duration upstreamTimeout;

    public TranslationService(TranslationClient upstream, LongSupplier clock, int capacity) {
        this(upstream, clock, capacity, 2, Duration.ofSeconds(40), Duration.ofSeconds(20));
    }

    public TranslationService(TranslationClient upstream, LongSupplier clock, int capacity, int concurrency,
                              Duration taskTimeout, Duration upstreamTimeout) {
        this.upstream = upstream;
        this.clock = clock;
        this.sessions = new SessionStore(capacity, clock);
        this.operations = new Semaphore(concurrency);
        this.taskTimeout = taskTimeout;
        this.upstreamTimeout = upstreamTimeout;
    }

    public SessionInfo createSession() {
        long deadline = clock.getAsLong() + taskTimeout.toNanos();
        acquire();
        try (var reservation = sessions.reserve()) {
            var page = upstream.fetchPage(remaining(deadline));
            remaining(deadline);
            return reservation.publish(page);
        } finally {
            operations.release();
        }
    }

    public TranslateResponse translate(TranslateRequest request) {
        long deadline = clock.getAsLong() + taskTimeout.toNanos();
        var session = sessions.find(request.sessionId());
        acquire();
        try {
            var input = new TranslationClient.Input(request.from(), request.to(), request.text(), request.tone());
            var prepared = upstream.prepareTranslation(session.page, input);
            var submitted = session.submit(clock, deadline, upstreamTimeout, prepared);
            try {
                String text = submitted.await();
                remaining(deadline);
                return new TranslateResponse(text, request.from(), request.to());
            } finally {
                session.finish();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TranslationException(ErrorCode.SERVER_BUSY, "Interrupted while waiting for the session");
        } finally {
            operations.release();
        }
    }

    public void closeSession(String id) {
        sessions.close(id);
    }

    @Override
    public void close() {
        sessions.close();
    }

    private void acquire() {
        if (!operations.tryAcquire()) {
            throw new TranslationException(ErrorCode.SERVER_BUSY, "Upstream operation capacity is unavailable");
        }
    }

    private Duration remaining(long deadline) {
        long nanos = deadline - clock.getAsLong();
        if (nanos <= 0) {
            throw new TranslationException(ErrorCode.UPSTREAM_TIMEOUT, "Upstream operation timed out");
        }
        return Duration.ofNanos(Math.min(nanos, upstreamTimeout.toNanos()));
    }

    public record SessionInfo(String sessionId, long expiresInSeconds) {
        @Override
        public String toString() {
            return "SessionInfo[redacted]";
        }
    }
}
