package labs.outbox;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class OutboxStoreTest {

    @TempDir
    Path directory;

    private static OutboxStore.Event event(String id, long amount) {
        return new OutboxStore.Event(id, amount);
    }

    /** Runs {@code task} on {@code threads} threads released together; returns each result. */
    private static List<Boolean> race(int threads, Callable<Boolean> task) throws Exception {
        var pool = Executors.newFixedThreadPool(threads);
        var gate = new CountDownLatch(1);
        var futures = new ArrayList<Future<Boolean>>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    return task.call();
                }));
            }
            gate.countDown();
            var results = new ArrayList<Boolean>();
            for (Future<Boolean> future : futures) {
                results.add(future.get(5, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Timeout(5)
    void workedExample() throws Exception {
        var store = new OutboxStore(directory.resolve("outbox.db"));
        var e1 = event("e1", 7);
        var e2 = event("e2", 9);
        // 1. both events produced, batch in id order
        assertTrue(store.produce(e1));
        assertTrue(store.produce(e2));
        assertEquals(List.of(e1, e2), store.pending(10));
        // 2. e1 delivered; relay crashes before ack
        assertTrue(store.consume(e1));
        // 3. replay: e1 still pending, duplicate consume skipped, e2 consumed
        assertEquals(List.of(e1, e2), store.pending(10));
        assertFalse(store.consume(e1));
        assertTrue(store.consume(e2));
        store.ack(e1.id());
        store.ack(e2.id());
        // 4. nothing pending; exactly two effects
        assertEquals(List.of(), store.pending(10));
        assertEquals(2, store.effectCount());
    }

    @Test
    @Timeout(5)
    void produceDuplicateIsNoOp() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        var e = event("order-1", 7);
        assertTrue(store.produce(e));
        assertFalse(store.produce(e));
        assertFalse(store.produce(e));
        assertEquals(List.of(e), store.pending(10));
    }

    @Test
    @Timeout(5)
    void producePayloadConflictThrowsAndChangesNothing() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        var e = event("order-1", 7);
        assertTrue(store.produce(e));
        assertThrows(IllegalArgumentException.class, () -> store.produce(event("order-1", 8)));
        assertEquals(List.of(e), store.pending(10));
        assertFalse(store.produce(e)); // original identity still intact
        assertEquals(0, store.effectCount());
    }

    @Test
    @Timeout(5)
    void invalidEventsRejectedOnProduce() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        assertThrows(IllegalArgumentException.class, () -> store.produce(event("", 5)));
        assertThrows(IllegalArgumentException.class, () -> store.produce(event("e1", 0)));
        assertThrows(IllegalArgumentException.class, () -> store.produce(event("e1", -3)));
        assertEquals(List.of(), store.pending(10));
        assertTrue(store.produce(event("e1", 1))); // valid boundary amount still accepted
        assertEquals(List.of(event("e1", 1)), store.pending(10));
    }

    @Test
    @Timeout(5)
    void invalidEventsRejectedOnConsume() throws Exception {
        var store = new OutboxStore(directory.resolve("consumer.db"));
        assertThrows(IllegalArgumentException.class, () -> store.consume(event("", 5)));
        assertThrows(IllegalArgumentException.class, () -> store.consume(event("e1", 0)));
        assertThrows(IllegalArgumentException.class, () -> store.consume(event("e1", -3)));
        assertEquals(0, store.effectCount());
        assertTrue(store.consume(event("e1", 1)));
        assertEquals(1, store.effectCount());
    }

    @Test
    @Timeout(5)
    void pendingOrderedByIdAndLimited() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        var c = event("c", 3);
        var a = event("a", 5); // amounts deliberately differ from id order
        var b = event("b", 1);
        assertTrue(store.produce(c));
        assertTrue(store.produce(a));
        assertTrue(store.produce(b));
        assertEquals(List.of(a, b, c), store.pending(10)); // ordered by id, not insertion order
        assertEquals(List.of(a), store.pending(1));
        assertEquals(List.of(a, b), store.pending(2));
        assertEquals(List.of(a, b, c), store.pending(3)); // exactly the count
        assertEquals(List.of(a, b, c), store.pending(4)); // one more than the count
        assertEquals(List.of(a, b, c), store.pending(100));
        // invalid limits
        assertThrows(IllegalArgumentException.class, () -> store.pending(0));
        assertThrows(IllegalArgumentException.class, () -> store.pending(-1));
        assertEquals(List.of(a, b, c), store.pending(10)); // unchanged by the failures
    }

    @Test
    @Timeout(5)
    void pendingStaysUntilAcked() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        var e1 = event("e1", 1);
        var e2 = event("e2", 2);
        assertTrue(store.produce(e1));
        assertTrue(store.produce(e2));
        assertEquals(List.of(e1, e2), store.pending(10)); // un-acked: returned again
        store.ack(e1.id());
        assertEquals(List.of(e2), store.pending(10));
        store.ack(e2.id());
        assertEquals(List.of(), store.pending(10));
        assertFalse(store.produce(e1)); // ack does not erase the produced identity
        assertEquals(List.of(), store.pending(10));
    }

    @Test
    @Timeout(5)
    void consumeDuplicateSkipsEffect() throws Exception {
        var store = new OutboxStore(directory.resolve("consumer.db"));
        var e = event("e1", 7);
        assertTrue(store.consume(e));
        assertFalse(store.consume(e));
        assertFalse(store.consume(e));
        assertEquals(1, store.effectCount());
        assertTrue(store.consume(event("e2", 8)));
        assertEquals(2, store.effectCount());
    }

    @Test
    @Timeout(5)
    void consumePayloadConflictThrowsAndChangesNothing() throws Exception {
        var store = new OutboxStore(directory.resolve("consumer.db"));
        var e = event("e1", 7);
        assertTrue(store.consume(e));
        assertThrows(IllegalArgumentException.class, () -> store.consume(event("e1", 8)));
        assertEquals(1, store.effectCount());
        assertFalse(store.consume(e)); // original identity still intact
    }

    @Test
    @Timeout(5)
    void lostAckReplayAndReopen() throws Exception {
        var producer = new OutboxStore(directory.resolve("producer.db"));
        var file = directory.resolve("consumer.db");
        var consumer = new OutboxStore(file);
        var event = event("event-1", 7);
        assertTrue(producer.produce(event));
        assertFalse(producer.produce(event));
        assertTrue(consumer.consume(producer.pending(10).getFirst()));
        var reopened = new OutboxStore(file);
        assertFalse(reopened.consume(producer.pending(10).getFirst()));
        producer.ack(event.id());
        assertEquals(1, reopened.effectCount());
        assertTrue(producer.pending(10).isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> reopened.consume(event(event.id(), 8)));
    }

    @Test
    @Timeout(5)
    void separateFilesAreIndependent() throws Exception {
        var producer = new OutboxStore(directory.resolve("producer.db"));
        var consumer = new OutboxStore(directory.resolve("consumer.db"));
        var e = event("e1", 7);
        assertTrue(producer.produce(e));
        assertEquals(List.of(), consumer.pending(10)); // consumer DB has its own (empty) outbox
        var e2 = event("e2", 8);
        assertTrue(producer.produce(e2));
        assertEquals(List.of(e, e2), producer.pending(10));
        assertTrue(consumer.consume(e));
        assertEquals(1, consumer.effectCount());
        assertEquals(List.of(e, e2), producer.pending(10)); // un-acked stays pending
        producer.ack(e.id());
        assertEquals(List.of(e2), producer.pending(10));
    }

    @Test
    @Timeout(5)
    void outboxFailureRollsBackBusiness() throws Exception {
        Path file = directory.resolve("producer.db");
        var store = new OutboxStore(file);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("CREATE TRIGGER reject_event BEFORE INSERT ON outgoing "
                    + "BEGIN SELECT RAISE(ABORT,'injected'); END");
        }
        assertThrows(java.sql.SQLException.class, () -> store.produce(event("event", 1)));
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement();
                var rows = s.executeQuery("SELECT count(*) FROM commands")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getLong(1));
        }
        assertEquals(List.of(), store.pending(10));
        // once the failure is removed the same produce commits both rows
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("DROP TRIGGER reject_event");
        }
        assertTrue(store.produce(event("event", 1)));
        assertEquals(List.of(event("event", 1)), store.pending(10));
    }

    @Test
    @Timeout(5)
    void effectsFailureRollsBackInbox() throws Exception {
        Path file = directory.resolve("consumer.db");
        var store = new OutboxStore(file);
        var e = event("e1", 7);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("CREATE TRIGGER reject_effect BEFORE INSERT ON effects "
                    + "BEGIN SELECT RAISE(ABORT,'injected'); END");
        }
        assertThrows(java.sql.SQLException.class, () -> store.consume(e));
        assertEquals(0, store.effectCount());
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("DROP TRIGGER reject_effect");
        }
        assertTrue(store.consume(e)); // inbox row was rolled back, not left behind
        assertEquals(1, store.effectCount());
    }

    @Test
    @Timeout(5)
    void concurrentProduceAppliesOnce() throws Exception {
        var store = new OutboxStore(directory.resolve("producer.db"));
        var e = event("e1", 7);
        var results = race(8, () -> store.produce(e));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(List.of(e), store.pending(10));
        assertEquals(0, store.effectCount());
    }

    @Test
    @Timeout(5)
    void concurrentConsumeAppliesOnce() throws Exception {
        var store = new OutboxStore(directory.resolve("consumer.db"));
        var e = event("e1", 7);
        assertTrue(store.produce(e));
        var results = race(8, () -> store.consume(e));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(1, store.effectCount());
    }
}