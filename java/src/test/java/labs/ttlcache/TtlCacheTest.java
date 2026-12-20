package labs.ttlcache;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class TtlCacheTest {
    private static TtlCache<String, Integer> cache(AtomicLong clock, int capacity, Duration ttl) {
        return new TtlCache<>(capacity, ttl, clock::get);
    }

    @Timeout(5)
    @Test
    void expiresAtInclusiveDeadline() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("k", 7);
        now.set(9);
        assertEquals(7, c.get("k").orElseThrow(), "just before the deadline is a hit");
        now.set(10);
        assertTrue(c.get("k").isEmpty(), "exactly at the deadline is expired");
        now.set(11);
        assertTrue(c.get("k").isEmpty(), "past the deadline is expired");
    }

    @Timeout(5)
    @Test
    void getOfExpiredEntryRemovesIt() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("a", 1);
        now.set(5);
        c.put("b", 2);
        now.set(10);
        assertTrue(c.get("a").isEmpty());
        assertEquals(1, c.size(), "the expired entry was swept on observation");
        assertFalse(c.delete("a"), "get already removed the expired entry");
        assertEquals(2, c.get("b").orElseThrow(), "the live entry is unaffected");
    }

    @Timeout(5)
    @Test
    void getPromotesButDoesNotExtendLifetime() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("a", 1);
        c.put("b", 2);
        now.set(5);
        assertEquals(1, c.get("a").orElseThrow(), "hit before expiry");
        now.set(10);
        assertTrue(c.get("a").isEmpty(), "a read at t=5 did not extend the deadline");
    }

    @Timeout(5)
    @Test
    void getPromotesRecencySoOtherKeyIsEvicted() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofHours(1));
        c.put("a", 1);
        c.put("b", 2);
        now.set(1);
        assertEquals(1, c.get("a").orElseThrow());
        c.put("c", 3);
        assertTrue(c.get("b").isEmpty(), "b is the least-recently-used victim");
        assertEquals(1, c.get("a").orElseThrow(), "promoted a survives");
        assertEquals(3, c.get("c").orElseThrow());
        assertEquals(2, c.size());
    }
    @Timeout(5)
    @Test
    void workedExampleFromTheLabPage() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("a", 1);
        c.put("b", 2);
        assertEquals(2, c.size(), "both live at t=0");
        now.set(1);
        assertEquals(1, c.get("a").orElseThrow(), "t=1 get(a) hits and promotes a");
        now.set(2);
        c.put("c", 3);
        assertTrue(c.get("b").isEmpty(), "t=2 put(c) evicts the least recent b");
        now.set(10);
        assertTrue(c.get("a").isEmpty(), "t=10 get(a) is exactly at the deadline");
        assertEquals(3, c.get("c").orElseThrow(), "t=10 get(c) is a hit (deadline 12)");
        assertEquals(1, c.size());
    }

    @Timeout(5)
    @Test
    void updateReplacesValueDeadlineAndPromotes() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("a", 1);
        now.set(5);
        c.put("a", 9);
        now.set(10);
        assertEquals(9, c.get("a").orElseThrow(), "the update reset the deadline to 15");
        now.set(14);
        assertEquals(9, c.get("a").orElseThrow());
        now.set(15);
        assertTrue(c.get("a").isEmpty(), "expired exactly at the new deadline");
    }

    @Timeout(5)
    @Test
    void putOnExistingKeyPromotesForEviction() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofHours(1));
        c.put("a", 1);
        c.put("b", 2);
        c.put("a", 10);
        c.put("c", 3);
        assertTrue(c.get("b").isEmpty(), "updated a is most recent, so b is the victim");
        assertEquals(10, c.get("a").orElseThrow());
        assertEquals(3, c.get("c").orElseThrow());
        assertEquals(2, c.size());
    }

    @Timeout(5)
    @Test
    void putSweepsExpiredEntriesBeforeEviction() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("a", 1);
        c.put("b", 2);
        now.set(10);
        c.put("c", 3);
        c.put("d", 4);
        assertEquals(2, c.size());
        assertEquals(3, c.get("c").orElseThrow());
        assertEquals(4, c.get("d").orElseThrow());
    }

    @Timeout(5)
    @Test
    void sweepBeforeEvictionSparesLiveNonLruEntries() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        c.put("e", 1);
        now.set(5);
        c.put("l", 2);
        now.set(9);
        assertEquals(1, c.get("e").orElseThrow(), "live at t=9, promotes e");
        now.set(10);
        c.put("n", 3);
        assertEquals(2, c.get("l").orElseThrow(), "the expired e was swept before choosing a victim");
        assertEquals(3, c.get("n").orElseThrow());
        assertEquals(2, c.size());
    }
    @Timeout(5)
    @Test
    void sizeCountsOnlyUnexpiredAndSweeps() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 4, Duration.ofNanos(10));
        assertEquals(0, c.size(), "empty cache");
        c.put("a", 1);
        c.put("b", 2);
        now.set(9);
        assertEquals(2, c.size());
        now.set(10);
        assertEquals(0, c.size(), "size() sweeps both expired entries");
        assertTrue(c.get("a").isEmpty());
        assertTrue(c.get("b").isEmpty());
    }

    @Timeout(5)
    @Test
    void deleteReportsPresenceEvenForUnsweptExpiry() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        assertFalse(c.delete("a"), "missing key");
        c.put("a", 1);
        now.set(10);
        assertTrue(c.delete("a"), "expired but not yet swept still counts as present");
        assertFalse(c.delete("a"), "second delete misses");
        c.put("b", 2);
        assertTrue(c.delete("b"));
        assertEquals(0, c.size());
    }

    @Timeout(5)
    @Test
    void capacityOneBoundary() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 1, Duration.ofHours(1));
        c.put("a", 1);
        assertEquals(1, c.size());
        c.put("b", 2);
        assertEquals(1, c.size(), "capacity is never exceeded");
        assertTrue(c.get("a").isEmpty());
        assertEquals(2, c.get("b").orElseThrow());
    }

    @Timeout(5)
    @Test
    void rejectsInvalidConfiguration() {
        AtomicLong now = new AtomicLong(0);
        assertThrows(IllegalArgumentException.class,
                () -> new TtlCache<String, Integer>(0, Duration.ofSeconds(1), now::get));
        assertThrows(IllegalArgumentException.class,
                () -> new TtlCache<String, Integer>(-3, Duration.ofSeconds(1), now::get));
        assertThrows(IllegalArgumentException.class,
                () -> new TtlCache<String, Integer>(1, Duration.ZERO, now::get));
        assertThrows(IllegalArgumentException.class,
                () -> new TtlCache<String, Integer>(1, Duration.ofNanos(-5), now::get));
    }

    @Timeout(5)
    @Test
    void rejectsNulls() {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> c = cache(now, 2, Duration.ofNanos(10));
        assertThrows(NullPointerException.class, () -> c.put(null, 1));
        assertThrows(NullPointerException.class, () -> c.put("a", null));
        assertThrows(NullPointerException.class, () -> c.get(null));
        assertThrows(NullPointerException.class, () -> c.delete(null));
        assertThrows(NullPointerException.class,
                () -> new TtlCache<String, Integer>(1, null, now::get));
        c.put("a", 1);
        assertEquals(1, c.size(), "rejected nulls left the cache untouched");
    }
    @Timeout(5)
    @Test
    void concurrentOperationsStayWithinCapacity() throws Exception {
        TtlCache<Integer, Integer> cache = new TtlCache<>(64, Duration.ofHours(1));
        int workers = 8;
        int iterations = 500;
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(workers)) {
            var futures = new ArrayList<Future<?>>();
            for (int worker = 0; worker < workers; worker++) {
                int id = worker;
                futures.add(executor.submit(() -> {
                    start.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < iterations; i++) {
                        int key = (id + i) % 100;
                        cache.put(key, i);
                        cache.get(key);
                        if (i % 7 == 0) {
                            cache.delete(key);
                        }
                        assertTrue(cache.size() <= 64, "capacity invariant under contention");
                    }
                    return null;
                }));
            }
            start.countDown();
            executor.shutdown();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
        }
        assertTrue(cache.size() <= 64);
    }

    @Timeout(5)
    @Test
    void concurrentReadersAndWritersShareOneConsistentView() throws Exception {
        AtomicLong now = new AtomicLong(0);
        TtlCache<String, Integer> cache = cache(now, 64, Duration.ofHours(1));
        for (int i = 0; i < 32; i++) {
            cache.put("seed" + i, i);
        }
        int readers = 4;
        int writers = 4;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(readers + writers);
        try (var executor = Executors.newFixedThreadPool(readers + writers)) {
            for (int r = 0; r < readers; r++) {
                executor.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        for (int i = 0; i < 500; i++) {
                            cache.get("seed" + (i % 32));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                    return null;
                });
            }
            var writerFutures = new ArrayList<Future<?>>();
            for (int w = 0; w < writers; w++) {
                int id = w;
                writerFutures.add(executor.submit(() -> {
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        for (int i = 0; i < 500; i++) {
                            String key = "w" + id + "-" + i;
                            cache.put(key, i);
                            cache.delete(key);
                            assertTrue(cache.size() <= 64);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                    return null;
                }));
            }
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS), "all threads finished");
            for (Future<?> future : writerFutures) {
                future.get(5, TimeUnit.SECONDS);
            }
            executor.shutdown();
        }
        assertEquals(32, cache.size(), "all seeded entries survive a fixed clock");
        for (int i = 0; i < 32; i++) {
            assertEquals(i, cache.get("seed" + i).orElseThrow());
        }
    }
}