package love.crysh.btrp.translation;

import love.crysh.btrp.api.ErrorCode;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class SessionStore implements AutoCloseable {
    private final int capacity;
    private final LongSupplier clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new HashMap<>();
    private int pending;
    private boolean closed;

    SessionStore(int capacity, LongSupplier clock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Session capacity must be positive");
        }
        this.capacity = capacity;
        this.clock = clock;
    }

    synchronized Reservation reserve() {
        long now = clock.getAsLong();
        sessions.values().removeIf(session -> {
            if (session.remaining(now).isPositive()) {
                return false;
            }
            session.close();
            return true;
        });
        if (closed || sessions.size() + pending >= capacity) {
            throw new TranslationException(ErrorCode.SERVER_BUSY, "Session capacity is unavailable");
        }
        pending++;
        return new Reservation();
    }

    synchronized Session find(String id) {
        Session result = sessions.get(id);
        if (result == null) {
            throw unavailable();
        }
        if (!result.remaining(clock.getAsLong()).isPositive()) {
            close(id);
            throw unavailable();
        }
        return result;
    }

    synchronized void close(String id) {
        Session session = sessions.remove(id);
        if (session != null) {
            session.close();
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        sessions.values().forEach(Session::close);
        sessions.clear();
    }

    static TranslationException unavailable() {
        return new TranslationException(ErrorCode.SESSION_NOT_FOUND, "Session is not available");
    }

    final class Reservation implements AutoCloseable {
        private boolean released;

        TranslationService.SessionInfo publish(TranslationClient.Page page) {
            synchronized (SessionStore.this) {
                if (closed || released) {
                    throw new TranslationException(ErrorCode.SERVER_BUSY, "Session capacity is unavailable");
                }
                Session session = new Session(page);
                String id;
                byte[] bytes = new byte[16];
                do {
                    random.nextBytes(bytes);
                    id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                } while (sessions.containsKey(id));
                Duration remaining = session.remaining(clock.getAsLong());
                if (!remaining.isPositive()) {
                    throw new TranslationException(ErrorCode.UPSTREAM_ERROR, "Upstream page parameters expired before publication");
                }
                sessions.put(id, session);
                close();
                return new TranslationService.SessionInfo(id, remaining.toSeconds());
            }
        }

        @Override
        public void close() {
            synchronized (SessionStore.this) {
                if (!released) {
                    released = true;
                    pending--;
                }
            }
        }
    }

    static final class Session {
        final TranslationClient.Page page;
        private long next = 1;
        private boolean busy;
        private boolean closed;

        Session(TranslationClient.Page page) {
            this.page = page;
        }

        Duration remaining(long now) {
            return page.ttl().minusNanos(now - page.receivedAtNanos());
        }

        synchronized TranslationClient.SubmittedTranslation submit(LongSupplier clock, long deadline,
                                                                    Duration upstreamTimeout,
                                                                    TranslationClient.PreparedTranslation prepared)
                throws InterruptedException {
            for (;;) {
                long now = clock.getAsLong();
                Duration sessionRemaining = remaining(now);
                if (closed || !sessionRemaining.isPositive()) {
                    throw unavailable();
                }
                long remainingNanos = deadline - now;
                if (remainingNanos <= 0) {
                    throw new TranslationException(ErrorCode.SERVER_BUSY, "Timed out waiting for the session");
                }
                Duration remaining = Duration.ofNanos(remainingNanos);
                if (!busy) {
                    busy = true;
                    try {
                        Duration timeout = remaining.compareTo(upstreamTimeout) < 0 ? remaining : upstreamTimeout;
                        // Closure and initiation of the HTTP exchange share this monitor.
                        return prepared.submit(next++, timeout);
                    } catch (RuntimeException | Error e) {
                        finish();
                        throw e;
                    }
                }
                long delay = sessionRemaining.compareTo(remaining) < 0
                        ? sessionRemaining.toNanos() : remainingNanos;
                TimeUnit.NANOSECONDS.timedWait(this, delay);
            }
        }

        synchronized void finish() {
            busy = false;
            notifyAll();
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }
    }
}
