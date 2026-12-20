package labs.idempotency;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;


class DurableCounterTest {

    @TempDir
    Path directory;

    private Path file(String name) {
        return directory.resolve(name);
    }

    private static long counterValue(Path file) throws SQLException {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement();
                var rs = s.executeQuery("SELECT value FROM business WHERE id=1")) {
            assertTrue(rs.next(), "business row must exist");
            return rs.getLong(1);
        }
    }

    private static int requestCount(Path file) throws SQLException {
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement();
                var rs = s.executeQuery("SELECT COUNT(*) FROM requests")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    @Test
    @Timeout(5)
    void workedExample() throws Exception {
        Path file = file("worked.db");
        var counter = new DurableCounter(file);
        assertEquals(50, counter.add("u1", "k1", 50));
        assertEquals(50, counter.add("u1", "k1", 50)); // retry: stored response, no second credit
        assertEquals(50, counterValue(file));
        assertEquals(60, counter.add("u1", "k2", 10));
        assertEquals(65, counter.add("u2", "k1", 5)); // same key, different scope is a new request
        assertThrows(IllegalArgumentException.class, () -> counter.add("u1", "k1", 70));
        assertEquals(50, counter.add("u1", "k1", 50)); // replayed exactly, counter has moved on
        assertEquals(65, counterValue(file));
    }

    @Test
    @Timeout(5)
    void firstCallStartsFromZero() throws Exception {
        Path file = file("start.db");
        var counter = new DurableCounter(file);
        assertEquals(7, counter.add("s", "k", 7));
        assertEquals(7, counterValue(file));
    }

    @Test
    @Timeout(5)
    void rejectsEmptyScopeKeyAndNonPositiveAmount() throws Exception {
        Path file = file("invalid.db");
        var counter = new DurableCounter(file);
        assertThrows(IllegalArgumentException.class, () -> counter.add("", "k", 5));
        assertThrows(IllegalArgumentException.class, () -> counter.add("s", "", 5));
        assertThrows(IllegalArgumentException.class, () -> counter.add("s", "k", 0));
        assertThrows(IllegalArgumentException.class, () -> counter.add("s", "k", -1));
        assertThrows(IllegalArgumentException.class, () -> counter.add("s", "k", Long.MIN_VALUE));
        assertEquals(0, counterValue(file), "rejected calls must not change the counter");
        assertEquals(0, requestCount(file), "rejected calls must not retain a response");
        // positive boundary still accepted
        assertEquals(Long.MAX_VALUE, counter.add("s", "k", Long.MAX_VALUE));
        assertEquals(1, requestCount(file));
    }

    @Test
    @Timeout(5)
    void overflowRollsBackBothTables() throws Exception {
        Path file = file("overflow.db");
        new DurableCounter(file);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("UPDATE business SET value = " + Long.MAX_VALUE);
        }
        var counter = new DurableCounter(file);
        assertThrows(ArithmeticException.class, () -> counter.add("s", "k", 1));
        assertEquals(Long.MAX_VALUE, counterValue(file), "counter must be unchanged after overflow");
        assertEquals(0, requestCount(file), "no response may be retained after overflow");
    }

    @Test
    @Timeout(5)
    void conflictRollsBackAndKeepsOriginalResponse() throws Exception {
        Path file = file("conflict.db");
        var counter = new DurableCounter(file);
        assertEquals(7, counter.add("s", "k", 7));
        assertThrows(IllegalArgumentException.class, () -> counter.add("s", "k", 8));
        assertEquals(7, counterValue(file), "conflict must not change the counter");
        assertEquals(1, requestCount(file), "conflict must not add or overwrite a request row");
        assertEquals(7, counter.add("s", "k", 7), "the stored response must still replay");
    }

    @Test
    @Timeout(5)
    void sameKeyDifferentScopeIsDifferentRequest() throws Exception {
        Path file = file("scopes.db");
        var counter = new DurableCounter(file);
        assertEquals(5, counter.add("a", "k", 5));
        assertEquals(14, counter.add("b", "k", 9));
        assertEquals(5, counter.add("a", "k", 5), "scope a replays its own stored response");
        assertEquals(14, counter.add("b", "k", 9), "scope b replays its own stored response");
        assertThrows(IllegalArgumentException.class, () -> counter.add("a", "k", 6));
        assertThrows(IllegalArgumentException.class, () -> counter.add("b", "k", 10));
        assertEquals(14, counterValue(file));
        assertEquals(2, requestCount(file));
    }

    @Test
    @Timeout(5)
    void duplicatesConflictAndReopen() throws Exception {
        Path file = file("concurrent.db");
        var counter = new DurableCounter(file);
        var other = new DurableCounter(file);
        try (var executor = Executors.newFixedThreadPool(4)) {
            List<Future<Long>> futures = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                var c = i % 2 == 0 ? counter : other;
                futures.add(executor.submit(() -> c.add("tenant", "key", 7)));
            }
            for (var result : futures) {
                assertEquals(7, result.get(5, TimeUnit.SECONDS), "every duplicate must replay 7");
            }
        }
        assertEquals(7, counterValue(file), "the key must have been applied exactly once");
        assertEquals(1, requestCount(file));
        assertThrows(IllegalArgumentException.class, () -> counter.add("tenant", "key", 8));
        var reopened = new DurableCounter(file);
        assertEquals(7, reopened.add("tenant", "key", 7));
        assertEquals(8, reopened.add("tenant", "next", 1));
    }

    @Test
    @Timeout(5)
    void concurrentDistinctKeysEachApplyOnce() throws Exception {
        Path file = file("distinct.db");
        var counter = new DurableCounter(file);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<Long>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                var key = "k" + i;
                futures.add(executor.submit(() -> counter.add("t", key, 2)));
            }
            for (var f : futures) {
                assertTrue(f.get(5, TimeUnit.SECONDS) > 0);
            }
        }
        assertEquals(16, counterValue(file), "each of the 8 keys must apply exactly once");
        assertEquals(8, requestCount(file));
    }

    @Test
    @Timeout(5)
    void failureRollsBackMutation() throws Exception {
        Path file = file("rollback.db");
        var counter = new DurableCounter(file);
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("CREATE TRIGGER fail_insert BEFORE INSERT ON requests WHEN NEW.key='fail' BEGIN SELECT RAISE(ABORT,'injected'); END");
        }
        assertThrows(SQLException.class, () -> counter.add("tenant", "fail", 7));
        assertEquals(0, requestCount(file), "the failed response must not be retained");
        assertEquals(1, counter.add("tenant", "ok", 1));
        assertEquals(1, counterValue(file), "the failed amount must not have been applied");
        try (var c = DriverManager.getConnection("jdbc:sqlite:" + file);
                var s = c.createStatement()) {
            s.execute("DROP TRIGGER fail_insert");
        }
        assertEquals(8, counter.add("tenant", "fail", 7), "the failed key was rolled back, so it may be retried");
        assertEquals(8, counterValue(file));
    }
}