package labs.temporalstore;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class TemporalStoreTest {

    @Test
    void predecessorAndReplacement() {
        var store = new TemporalStore<String, String>();
        store.put("a", 20, "twenty");
        store.put("a", 10, "ten");
        store.put("a", 20, "updated");
        assertTrue(store.get("a", 9).isEmpty());
        assertEquals("ten", store.get("a", 10).orElseThrow());
        assertEquals("ten", store.get("a", 19).orElseThrow());
        assertEquals("updated", store.get("a", 20).orElseThrow());
        assertEquals("updated", store.get("a", 21).orElseThrow());
        assertTrue(store.get("missing", 100).isEmpty());
    }

    @Test
    void workedExampleFromPage() {
        var store = new TemporalStore<String, Double>();
        store.put("z", 10, 1.0);
        store.put("z", 30, 1.8);
        store.put("z", 20, 1.4); // out of order
        assertTrue(store.get("z", 5).isEmpty());
        assertEquals(1.0, store.get("z", 10).orElseThrow());
        assertEquals(1.4, store.get("z", 25).orElseThrow());
        assertEquals(1.8, store.get("z", 99).orElseThrow());
        store.put("z", 20, 1.5); // replace at existing timestamp
        assertEquals(1.5, store.get("z", 25).orElseThrow());
        assertEquals(1.5, store.get("z", 20).orElseThrow()); // exact time sees replacement
        assertEquals(1.8, store.get("z", 30).orElseThrow()); // later version unchanged
    }

    @Test
    void boundaryTimesSelectCorrectPredecessor() {
        var store = new TemporalStore<String, String>();
        store.put("a", 10, "ten");
        store.put("a", 20, "twenty");
        assertTrue(store.get("a", 0).isEmpty()); // before first
        assertTrue(store.get("a", 9).isEmpty()); // just before first
        assertEquals("ten", store.get("a", 10).orElseThrow()); // exactly at first
        assertEquals("ten", store.get("a", 15).orElseThrow()); // between versions
        assertEquals("twenty", store.get("a", 20).orElseThrow()); // exactly at second
        assertEquals("twenty", store.get("a", 21).orElseThrow()); // just after second
        assertEquals("twenty", store.get("a", 99).orElseThrow()); // after last
    }

    @Test
    void replacementAfterLaterInsertKeepsOrdering() {
        var store = new TemporalStore<String, String>();
        store.put("a", 30, "thirty");
        store.put("a", 10, "ten");
        store.put("a", 20, "twenty");
        assertEquals("thirty", store.get("a", 31).orElseThrow());
        store.put("a", 10, "TEN"); // replace older timestamp after newer inserts
        assertEquals("TEN", store.get("a", 10).orElseThrow());
        assertEquals("TEN", store.get("a", 15).orElseThrow());
        assertEquals("twenty", store.get("a", 20).orElseThrow());
        assertEquals("thirty", store.get("a", 30).orElseThrow());
    }

    @Test
    void unknownKeyAlwaysMisses() {
        var store = new TemporalStore<String, String>();
        store.put("a", 10, "ten");
        assertTrue(store.get("missing", 0).isEmpty());
        assertTrue(store.get("missing", 10).isEmpty());
        assertTrue(store.get("missing", Long.MIN_VALUE).isEmpty());
        assertTrue(store.get("missing", Long.MAX_VALUE).isEmpty());
    }

    @Test
    void negativeTimestampsAreValid() {
        var store = new TemporalStore<String, String>();
        store.put("n", -100, "neg");
        store.put("n", 0, "zero");
        store.put("n", -50, "half");
        assertTrue(store.get("n", -101).isEmpty());
        assertEquals("neg", store.get("n", -100).orElseThrow());
        assertEquals("neg", store.get("n", -75).orElseThrow());
        assertEquals("half", store.get("n", -50).orElseThrow());
        assertEquals("zero", store.get("n", 0).orElseThrow());
        assertEquals("zero", store.get("n", 5_000).orElseThrow());
    }

    @Test
    void longExtremeTimestamps() {
        var store = new TemporalStore<String, String>();
        store.put("x", Long.MIN_VALUE, "min");
        store.put("x", Long.MAX_VALUE, "max");
        assertEquals("min", store.get("x", Long.MIN_VALUE).orElseThrow());
        assertEquals("min", store.get("x", 0).orElseThrow());
        assertEquals("max", store.get("x", Long.MAX_VALUE).orElseThrow());
        store.put("y", Long.MAX_VALUE, "y-max");
        assertEquals("y-max", store.get("y", Long.MAX_VALUE).orElseThrow());
    }

    @Test
    void keysAreIndependent() {
        var store = new TemporalStore<String, String>();
        store.put("a", 10, "a-ten");
        store.put("b", 20, "b-twenty");
        assertEquals("a-ten", store.get("a", 20).orElseThrow());
        assertEquals("b-twenty", store.get("b", 20).orElseThrow());
        assertTrue(store.get("b", 5).isEmpty());
        assertTrue(store.get("a", 5).isEmpty());
        store.put("a", 10, "a-replaced");
        assertEquals("a-replaced", store.get("a", 10).orElseThrow());
        assertTrue(store.get("b", 10).isEmpty()); // b's first version is at 20
    }

    @Test
    void zeroValuedResultsDistinguishableFromMisses() {
        var store = new TemporalStore<String, Integer>();
        assertTrue(store.get("a", 1).isEmpty());
        store.put("a", 1, 0);
        assertEquals(Optional.of(0), store.get("a", 1));
        assertEquals(Optional.of(0), store.get("a", 999));
        assertTrue(store.get("a", 0).isEmpty());
    }

    @Test
    void valuesAreReturnedWithoutCopying() {
        var value = new Object();
        var store = new TemporalStore<String, Object>();
        store.put("a", 1, value);
        assertSame(value, store.get("a", 1).orElseThrow());
    }

    @Test
    void nullKeyOrValueRejected() {
        var store = new TemporalStore<String, String>();
        assertThrows(NullPointerException.class, () -> store.put(null, 1, "v"));
        assertThrows(NullPointerException.class, () -> store.put("a", 1, null));
        assertThrows(NullPointerException.class, () -> store.get(null, 1));
        // failed puts must not corrupt state
        assertTrue(store.get("a", 1).isEmpty());
    }

    @Test
    void concurrentWrites() throws Exception {
        var store = new TemporalStore<String, Integer>();
        int n = 200;
        try (var executor = Executors.newFixedThreadPool(4)) {
            var futures = new ArrayList<Future<?>>();
            for (int i = 0; i < n; i++) {
                int timestamp = i;
                futures.add(executor.submit(() -> store.put("a", timestamp, timestamp)));
            }
            for (var future : futures) future.get(5, TimeUnit.SECONDS);
        }
        assertEquals(n - 1, store.get("a", n - 1).orElseThrow());
        assertEquals(0, store.get("a", 0).orElseThrow());
        assertEquals(150, store.get("a", 150).orElseThrow());
        assertTrue(store.get("b", n).isEmpty()); // unknown key
    }

    @Test
    void concurrentWritesAndReadsStayConsistent() throws Exception {
        var store = new TemporalStore<String, Integer>();
        int n = 400;
        int writers = 4;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(writers);
        try (var executor = Executors.newFixedThreadPool(writers + 1)) {
            var futures = new ArrayList<Future<?>>();
            for (int t = 0; t < writers; t++) {
                futures.add(executor.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < n; i++) store.put("a", i, i);
                        done.countDown();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }));
            }
            var reads = executor.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 2_000; i++) {
                        Optional<Integer> v = store.get("a", i % n);
                        if (v.isPresent()) {
                            int got = v.orElseThrow();
                            assertTrue(got >= 0 && got < n, "corrupt read: " + got);
                        }
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS), "writers did not finish");
            futures.forEach(f -> assertDoesNotThrow(() -> f.get(5, TimeUnit.SECONDS)));
            assertDoesNotThrow(() -> reads.get(5, TimeUnit.SECONDS));
        }
        for (int i = 0; i < n; i++) assertEquals(i, store.get("a", i).orElseThrow());
    }
}