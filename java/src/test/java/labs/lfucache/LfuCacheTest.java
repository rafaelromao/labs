package labs.lfucache;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class LfuCacheTest {

    @Test @Timeout(5)
    void nonPositiveCapacityRejected() {
        assertThrows(IllegalArgumentException.class, () -> new LfuCache<String, Integer>(0));
        assertThrows(IllegalArgumentException.class, () -> new LfuCache<String, Integer>(-1));
        assertThrows(IllegalArgumentException.class, () -> new LfuCache<String, Integer>(Integer.MIN_VALUE));
        assertDoesNotThrow(() -> new LfuCache<String, Integer>(1));
        assertDoesNotThrow(() -> new LfuCache<String, Integer>(Integer.MAX_VALUE));
    }

    @Test @Timeout(5)
    void nullKeyAndValueRejected() {
        var cache = new LfuCache<String, Integer>(2);
        assertThrows(NullPointerException.class, () -> cache.get(null));
        assertThrows(NullPointerException.class, () -> cache.put(null, 1));
        assertThrows(NullPointerException.class, () -> cache.put("a", null));
        assertThrows(NullPointerException.class, () -> cache.put(null, null));
        cache.put("a", 1);
        assertThrows(NullPointerException.class, () -> cache.put("a", null));
        assertEquals(1, cache.get("a").orElseThrow(), "rejected update must leave state untouched");
    }

    @Test @Timeout(5)
    void missChangesNothing() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        for (int i = 0; i < 10; i++) assertTrue(cache.get("zzz").isEmpty());
        cache.put("c", 3);
        assertTrue(cache.get("a").isEmpty(), "misses must not protect a: both freq 1, a older");
        assertEquals(2, cache.get("b").orElseThrow());
        assertEquals(3, cache.get("c").orElseThrow());
    }

    @Test @Timeout(5)
    void missOnEmptyCacheDoesNotOccupySlot() {
        var cache = new LfuCache<String, Integer>(1);
        assertTrue(cache.get("ghost").isEmpty());
        cache.put("a", 1);
        assertEquals(1, cache.get("a").orElseThrow());
        cache.put("b", 2);
        assertTrue(cache.get("a").isEmpty());
        assertEquals(2, cache.get("b").orElseThrow());
    }

    @Test @Timeout(5)
    void workedExampleFromPage() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        assertEquals(1, cache.get("a").orElseThrow());
        cache.put("c", 3);
        assertTrue(cache.get("b").isEmpty(), "b has the lowest frequency");
        assertEquals(3, cache.get("c").orElseThrow(), "c holds its value, starting at frequency 1");
        assertEquals(3, cache.get("c").orElseThrow(), "get hit does not change the value");
        cache.put("d", 4);
        assertTrue(cache.get("a").isEmpty(), "a and c tie at 2; a was used longer ago");
        assertEquals(3, cache.get("c").orElseThrow());
        assertEquals(4, cache.get("d").orElseThrow());
    }

    @Test @Timeout(5)
    void frequencyBeatsRecencyWhenOldKeyIsRead() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a");
        cache.put("c", 3);
        assertTrue(cache.get("b").isEmpty(), "b has lower frequency than read a");
        assertEquals(1, cache.get("a").orElseThrow());
        assertEquals(3, cache.get("c").orElseThrow());
    }

    @Test @Timeout(5)
    void capacityOneBoundary() {
        var cache = new LfuCache<String, Integer>(1);
        cache.put("a", 1);
        assertEquals(1, cache.get("a").orElseThrow());
        cache.put("b", 2);
        assertTrue(cache.get("a").isEmpty(), "full cache: new key evicts first");
        assertEquals(2, cache.get("b").orElseThrow());
        cache.put("b", 3);
        assertEquals(3, cache.get("b").orElseThrow(), "update at capacity must not evict");
    }

    @Test @Timeout(5)
    void updateReplacesValueAndCountsAsAccess() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("a", 9);
        cache.put("c", 3);
        assertTrue(cache.get("b").isEmpty());
        assertEquals(9, cache.get("a").orElseThrow());
        assertEquals(3, cache.get("c").orElseThrow());
    }

    @Test @Timeout(5)
    void multipleTiesEvictOldestFirst() {
        var cache = new LfuCache<String, Integer>(3);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("c", 3);
        cache.get("a");
        cache.get("b");
        cache.get("c");
        cache.put("d", 4);
        assertTrue(cache.get("a").isEmpty(), "oldest of the frequency-2 tie is evicted");
        assertEquals(2, cache.get("b").orElseThrow());
        assertEquals(3, cache.get("c").orElseThrow());
        assertEquals(4, cache.get("d").orElseThrow());
    }

    @Test @Timeout(5)
    void updateAtCapacityDoesNotEvict() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.put("a", 10);
        cache.put("b", 20);
        assertEquals(10, cache.get("a").orElseThrow());
        assertEquals(20, cache.get("b").orElseThrow());
    }

    @Test @Timeout(5)
    void highFrequencyIsProtectedAndNotTruncated() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("hot", 1);
        cache.put("cold", 2);
        for (int i = 0; i < 5000; i++) cache.get("hot");
        cache.put("fresh", 3);
        assertTrue(cache.get("cold").isEmpty());
        assertEquals(1, cache.get("hot").orElseThrow());
        assertEquals(3, cache.get("fresh").orElseThrow());
        for (int i = 0; i < 5000; i++) cache.get("hot");
        cache.put("newer", 4);
        assertTrue(cache.get("fresh").isEmpty(), "hot must still outrank a frequency-1 key");
        assertEquals(1, cache.get("hot").orElseThrow());
    }

    @Test @Timeout(5)
    void hotKeySurvivesManyInsertions() {
        var cache = new LfuCache<String, Integer>(3);
        cache.put("hot", 42);
        cache.put("x", 1);
        cache.put("y", 2);
        for (int i = 0; i < 50; i++) {
            cache.get("hot");
            cache.put("filler" + i, i);
        }
        assertEquals(42, cache.get("hot").orElseThrow());
    }

    @Test @Timeout(5)
    void recencyBreaksFrequencyTies() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a");
        cache.get("b");
        cache.put("c", 3);
        assertTrue(cache.get("a").isEmpty());
        assertEquals(2, cache.get("b").orElseThrow());
    }

    @Test @Timeout(5)
    void frequencyAndRecency() {
        var cache = new LfuCache<String, Integer>(2);
        cache.put("a", 1);
        cache.put("b", 2);
        cache.get("a");
        cache.put("c", 3);
        assertTrue(cache.get("b").isEmpty());
        cache.put("d", 4);
        assertTrue(cache.get("c").isEmpty());
        assertEquals(1, cache.get("a").orElseThrow());
    }

    @Test @Timeout(5)
    void concurrentPutsOfDistinctKeysAllSurvive() throws Exception {
        var cache = new LfuCache<Integer, Integer>(500);
        int threads = 4;
        int perThread = 100;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(threads);
        var failure = new AtomicReference<Throwable>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                int id = t;
                pool.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < perThread; i++) cache.put(id * 1000 + i, id * 1000 + i);
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(4, TimeUnit.SECONDS), "threads did not finish in time");
            assertNull(failure.get());
            for (int t = 0; t < threads; t++) {
                for (int i = 0; i < perThread; i++) {
                    int key = t * 1000 + i;
                    assertEquals(key, cache.get(key).orElseThrow(), "lost or corrupted entry " + key);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test @Timeout(5)
    void concurrentMixedOperationsStayConsistent() throws Exception {
        var cache = new LfuCache<Integer, Integer>(50);
        int threads = 4;
        int ops = 2000;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(threads);
        var failure = new AtomicReference<Throwable>();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int t = 0; t < threads; t++) {
                int id = t;
                pool.submit(() -> {
                    try {
                        start.await();
                        Random rnd = new Random(id);
                        for (int i = 0; i < ops; i++) {
                            int key = rnd.nextInt(120);
                            if (rnd.nextInt(2) == 0) cache.put(key, id);
                            else cache.get(key);
                        }
                    } catch (Throwable e) {
                        failure.compareAndSet(null, e);
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertTrue(done.await(4, TimeUnit.SECONDS), "threads did not finish in time");
            assertNull(failure.get());
            for (int k = 0; k < 50; k++) cache.put(1000 + k, k);
            assertEquals(49, cache.get(1049).orElseThrow(), "cache remains functional");
            cache.put(2000, 7);
            assertEquals(7, cache.get(2000).orElseThrow());
        } finally {
            pool.shutdownNow();
        }
    }
}