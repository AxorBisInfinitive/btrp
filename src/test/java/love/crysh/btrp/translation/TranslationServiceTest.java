package love.crysh.btrp.translation;

import love.crysh.btrp.api.ErrorCode;
import love.crysh.btrp.api.TranslateRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class TranslationServiceTest {
    private final AtomicLong clock = new AtomicLong();

    @Test
    void usesPageTtlAndDoesNotFetchDuringTranslation() {
        var upstream = new Stub();
        try (var service = new TranslationService(upstream, clock::get, 1)) {
            var session = service.createSession();
            assertEquals(3600, session.expiresInSeconds());
            clock.set(Duration.ofMinutes(59).toNanos());
            assertEquals("result-1", service.translate(input(session.sessionId())).text());
            assertEquals("result-2", service.translate(input(session.sessionId())).text());
            assertEquals(1, upstream.fetches.get());
            clock.set(Duration.ofHours(1).toNanos());
            assertFailure(ErrorCode.SESSION_NOT_FOUND, () -> service.translate(input(session.sessionId())));
            assertEquals(2, upstream.posts.get());
            var replacement = service.createSession();
            assertNotEquals(session.sessionId(), replacement.sessionId());
            assertEquals("result-1", service.translate(input(replacement.sessionId())).text());
        }
    }

    @Test
    void failedCreationAndClosureReleaseCapacity() {
        var upstream = new Stub() {
            @Override
            public Page fetchPage(Duration timeout) {
                if (fetches.get() == 0) {
                    fetches.incrementAndGet();
                    throw new TranslationException(ErrorCode.UPSTREAM_ERROR, "Fixture failure");
                }
                return super.fetchPage(timeout);
            }
        };
        try (var service = new TranslationService(upstream, clock::get, 1)) {
            assertFailure(ErrorCode.UPSTREAM_ERROR, service::createSession);
            String id = service.createSession().sessionId();
            assertFailure(ErrorCode.SERVER_BUSY, service::createSession);
            assertEquals(2, upstream.fetches.get());
            service.closeSession(id);
            service.closeSession(id);
            assertFailure(ErrorCode.SESSION_NOT_FOUND, () -> service.translate(input(id)));
            assertNotEquals(id, service.createSession().sessionId());
        }
    }

    @Test
    void closeDoesNotWaitForAnInFlightPostAndPreventsAnother() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var upstream = new Stub() {
            @Override
            public PreparedTranslation prepareTranslation(Page page, Input input) {
                var delegate = super.prepareTranslation(page, input);
                return (sequence, timeout) -> {
                    var submitted = delegate.submit(sequence, timeout);
                    started.countDown();
                    return () -> {
                        await(release);
                        return submitted.await();
                    };
                };
            }
        };
        try (var service = new TranslationService(upstream, clock::get, 1);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            String id = service.createSession().sessionId();
            var first = executor.submit(() -> service.translate(input(id)));
            try {
                assertTrue(started.await(2, TimeUnit.SECONDS));
                executor.submit(() -> service.closeSession(id)).get(2, TimeUnit.SECONDS);
                assertFalse(first.isDone());
                assertFailure(ErrorCode.SESSION_NOT_FOUND, () -> service.translate(input(id)));
            } finally {
                release.countDown();
            }
            assertEquals("result-1", first.get(2, TimeUnit.SECONDS).text());
            assertEquals(1, upstream.posts.get());
        }
    }

    @Test
    void closingDuringPreparationPreventsTheUpstreamSubmission() throws Exception {
        var preparing = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var upstream = new Stub() {
            @Override
            public PreparedTranslation prepareTranslation(Page page, Input input) {
                preparing.countDown();
                await(release);
                return super.prepareTranslation(page, input);
            }
        };
        try (var service = new TranslationService(upstream, clock::get, 1);
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            String id = service.createSession().sessionId();
            var request = executor.submit(() ->
                    assertFailure(ErrorCode.SESSION_NOT_FOUND, () -> service.translate(input(id))));
            try {
                assertTrue(preparing.await(2, TimeUnit.SECONDS));
                executor.submit(() -> service.closeSession(id)).get(2, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
            request.get(2, TimeUnit.SECONDS);
            assertEquals(0, upstream.posts.get());
        }
    }

    @Test
    void sessionStoreRechecksExpiryAndClosureAfterWaiting() throws Exception {
        var page = new Stub().fetchPage(Duration.ofSeconds(1));
        var entry = new SessionStore.Session(page);
        TranslationClient.PreparedTranslation prepared = (sequence, timeout) -> () -> "result-" + sequence;
        long deadline = Duration.ofHours(2).toNanos();
        assertEquals("result-1", entry.submit(clock::get, deadline, Duration.ofSeconds(20), prepared).await());
        var waiting = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var second = executor.submit(() -> {
                assertFailure(ErrorCode.SESSION_NOT_FOUND, () -> {
                    try {
                        entry.submit(() -> {
                            waiting.countDown();
                            return clock.get();
                        }, deadline, Duration.ofSeconds(20), prepared);
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
            });
            try {
                assertTrue(waiting.await(2, TimeUnit.SECONDS));
                clock.set(Duration.ofHours(1).toNanos());
            } finally {
                entry.finish();
                entry.close();
            }
            second.get(2, TimeUnit.SECONDS);
        }
    }

    private static TranslateRequest input(String id) {
        return new TranslateRequest(id, "en", "zh-Hans", "hello", "Casual");
    }

    private static void assertFailure(ErrorCode code, Runnable task) {
        assertEquals(code, assertThrows(TranslationException.class, task::run).code());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private class Stub implements TranslationClient {
        final AtomicInteger fetches = new AtomicInteger();
        final AtomicInteger posts = new AtomicInteger();

        @Override
        public Page fetchPage(Duration timeout) {
            fetches.incrementAndGet();
            long received = clock.get();
            return new Page() {
                public long receivedAtNanos() { return received; }
                public Duration ttl() { return Duration.ofHours(1); }
            };
        }

        @Override
        public PreparedTranslation prepareTranslation(Page page, Input input) {
            return (sequence, timeout) -> {
                posts.incrementAndGet();
                return () -> "result-" + sequence;
            };
        }
    }
}
