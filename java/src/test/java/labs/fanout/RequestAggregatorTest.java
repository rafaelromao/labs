package labs.fanout;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class RequestAggregatorTest {

    @Test @Timeout(5)
    void concurrencyNonPositiveRejected() {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = Map.of("a", () -> { invoked.incrementAndGet(); return 1; });
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, 0, 1, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, -1, 1, () -> false));
        assertEquals(0, invoked.get(), "no call may run when validation fails");
    }

    @Test @Timeout(5)
    void maxTasksNonPositiveRejected() {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = Map.of("a", () -> { invoked.incrementAndGet(); return 1; });
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, 1, 0, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, 1, -5, () -> false));
        assertEquals(0, invoked.get(), "no call may run when validation fails");
    }

    @Test @Timeout(5)
    void tasksBeyondMaxTasksRejected() {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = new LinkedHashMap<>();
        tasks.put("a", () -> { invoked.incrementAndGet(); return 1; });
        tasks.put("b", () -> { invoked.incrementAndGet(); return 2; });
        tasks.put("c", () -> { invoked.incrementAndGet(); return 3; });
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, 2, 2, () -> false),
                "tasks.size() == maxTasks + 1 must be rejected");
        assertEquals(0, invoked.get(), "no call may run when validation fails");
    }

    @Test @Timeout(5)
    void taskCountEqualToMaxTasksIsAllowed() throws Exception {
        Map<String, Callable<Integer>> tasks = Map.of("a", () -> 1, "b", () -> 2);
        var result = RequestAggregator.run(tasks, 1, 2, () -> false);
        assertEquals(2, result.size());
        assertEquals(1, result.get("a").value());
        assertEquals(2, result.get("b").value());
    }

    @Test @Timeout(5)
    void nullNameRejected() {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = new HashMap<>();
        tasks.put(null, () -> { invoked.incrementAndGet(); return 1; });
        assertThrows(NullPointerException.class,
                () -> RequestAggregator.run(tasks, 1, 1, () -> false));
        assertEquals(0, invoked.get(), "no call may run when validation fails");
    }

    @Test @Timeout(5)
    void nullCallableRejected() {
        Map<String, Callable<Integer>> tasks = new HashMap<>();
        tasks.put("a", null);
        assertThrows(NullPointerException.class,
                () -> RequestAggregator.run(tasks, 1, 1, () -> false));
    }

    @Test @Timeout(5)
    void emptyInputReturnsEmptyUnmodifiableMap() throws Exception {
        Map<String, Callable<Integer>> empty = Map.of();
        var result = RequestAggregator.run(empty, 1, 1, () -> false);
        assertTrue(result.isEmpty());
        assertThrows(UnsupportedOperationException.class,
                () -> result.put("a", new RequestAggregator.Outcome<>(1, null)));
    }

    @Test @Timeout(5)
    void resultIsUnmodifiableAndIndependentOfInput() throws Exception {
        Map<String, Callable<Integer>> input = new HashMap<>();
        input.put("a", () -> 1);
        input.put("b", () -> 2);
        var result = RequestAggregator.run(input, 2, 2, () -> false);
        assertEquals(Set.of("a", "b"), result.keySet(), "exactly one entry per input name");
        input.clear();
        input.put("c", () -> 3);
        assertEquals(Set.of("a", "b"), result.keySet(), "result must not track input mutations");
        assertEquals(1, result.get("a").value());
        assertEquals(2, result.get("b").value());
        assertThrows(UnsupportedOperationException.class,
                () -> result.put("d", new RequestAggregator.Outcome<>(4, null)));
    }

    @Test @Timeout(5)
    void successOutcomeCarriesValueAndNullFailure() throws Exception {
        Map<String, Callable<String>> tasks = Map.of("a", () -> "ok");
        var result = RequestAggregator.run(tasks, 1, 1, () -> false);
        assertEquals("ok", result.get("a").value());
        assertNull(result.get("a").failure());
    }

    @Test @Timeout(5)
    void failureIsTheThrownExceptionNotAnExecutionExceptionWrapper() throws Exception {
        RuntimeException boom = new RuntimeException("boom");
        Map<String, Callable<String>> tasks = Map.of(
                "bad", () -> { throw boom; },
                "good", () -> "ok");
        var result = RequestAggregator.run(tasks, 2, 2, () -> false);
        assertSame(boom, result.get("bad").failure(), "failure must be the exact thrown exception");
        assertFalse(ExecutionException.class.isInstance(result.get("bad").failure()),
                "failure must not be wrapped in an ExecutionException");
        assertNull(result.get("bad").value());
        assertEquals("ok", result.get("good").value(), "all-settled: healthy sibling still succeeds");
        assertNull(result.get("good").failure());
    }

    @Test @Timeout(5)
    void partialFailure() throws Exception {
        Map<String, Callable<Integer>> tasks = Map.of("a", () -> 7,
                "b", () -> { throw new IllegalStateException("unavailable"); });
        var result = RequestAggregator.run(tasks, 1, 2, () -> false);
        assertEquals(7, result.get("a").value());
        assertInstanceOf(IllegalStateException.class, result.get("b").failure());
        assertEquals(2, result.size());
    }

    @Test @Timeout(5)
    void neverMoreThanConcurrencyCallsRunAtOnce() throws Exception {
        int concurrency = 3;
        int taskCount = 6;
        CountDownLatch allStarted = new CountDownLatch(taskCount);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = new HashMap<>();
        for (int i = 0; i < taskCount; i++) {
            tasks.put("t" + i, () -> {
                int now = active.incrementAndGet();
                peak.accumulateAndGet(now, Math::max);
                allStarted.countDown();
                release.await(5, TimeUnit.SECONDS);
                active.decrementAndGet();
                return 0;
            });
        }
        var runFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return RequestAggregator.run(tasks, concurrency, taskCount, () -> false);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        // Tasks block while running, so a correct implementation can only
        // ever start `concurrency` of them; an unbounded implementation
        // starts all of them.
        boolean allSixStarted = allStarted.await(2, TimeUnit.SECONDS);
        assertFalse(allSixStarted, "more than concurrency calls started simultaneously");
        assertTrue(peak.get() <= concurrency, "peak concurrency " + peak.get() + " exceeds " + concurrency);
        release.countDown();
        var result = runFuture.get(3, TimeUnit.SECONDS);
        assertEquals(taskCount, result.size());
        for (var entry : result.entrySet()) {
            assertNull(entry.getValue().failure(), "task " + entry.getKey() + " failed");
            assertEquals(0, entry.getValue().value());
        }
    }

    @Test @Timeout(5)
    void runsUpToConcurrencyInParallel() throws Exception {
        CountDownLatch bothStarted = new CountDownLatch(2);
        Map<String, Callable<Integer>> tasks = Map.of(
                "a", () -> { bothStarted.countDown(); assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "a never saw b start"); return 1; },
                "b", () -> { bothStarted.countDown(); assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "b never saw a start"); return 2; });
        var result = RequestAggregator.run(tasks, 2, 2, () -> false);
        assertNull(result.get("a").failure());
        assertNull(result.get("b").failure());
        assertEquals(1, result.get("a").value());
        assertEquals(2, result.get("b").value());
    }

    @Test @Timeout(5)
    void cancellationSkipsUnstartedCallsWithoutInterruptingRunningOnes() throws Exception {
        CountDownLatch aStarted = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        AtomicInteger bInvocations = new AtomicInteger();
        AtomicBoolean cancelled = new AtomicBoolean();
        Map<String, Callable<Integer>> tasks = new LinkedHashMap<>();
        tasks.put("a", () -> {
            aStarted.countDown();
            releaseA.await(5, TimeUnit.SECONDS);
            return 1;
        });
        tasks.put("b", () -> { bInvocations.incrementAndGet(); return 2; });
        var runFuture = CompletableFuture.supplyAsync(() -> {
            try {
                return RequestAggregator.run(tasks, 1, 2, cancelled::get);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(aStarted.await(5, TimeUnit.SECONDS), "task a never started");
        cancelled.set(true);
        releaseA.countDown();
        var result = runFuture.get(5, TimeUnit.SECONDS);
        assertEquals(1, result.get("a").value(), "running call is not interrupted");
        assertNull(result.get("a").failure());
        assertInstanceOf(CancellationException.class, result.get("b").failure());
        assertNull(result.get("b").value());
        assertEquals(0, bInvocations.get(), "cancelled call must not be invoked");
    }

    @Test @Timeout(5)
    void cancellationAndInputBound() throws Exception {
        Map<String, Callable<Integer>> tasks = Map.of("a", () -> { fail("task started"); return 0; });
        var result = RequestAggregator.run(tasks, 1, 1, () -> true);
        assertInstanceOf(CancellationException.class, result.get("a").failure());
        assertNull(result.get("a").value());
        assertThrows(IllegalArgumentException.class, () -> RequestAggregator.run(tasks, 0, 1, () -> false));
    }

    @Test @Timeout(5)
    void allCallsCancelledWhenSignalSetBeforeRun() throws Exception {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Integer>> tasks = new LinkedHashMap<>();
        tasks.put("a", () -> { invoked.incrementAndGet(); return 1; });
        tasks.put("b", () -> { invoked.incrementAndGet(); return 2; });
        var result = RequestAggregator.run(tasks, 2, 2, () -> true);
        assertEquals(2, result.size());
        for (var entry : result.entrySet()) {
            assertInstanceOf(CancellationException.class, entry.getValue().failure(), entry.getKey());
            assertNull(entry.getValue().value());
        }
        assertEquals(0, invoked.get(), "no call may run once cancelled");
    }

    @Test @Timeout(5)
    void returnsOnlyAfterEveryCallSettled() throws Exception {
        Set<String> settled = ConcurrentHashMap.newKeySet();
        Map<String, Callable<String>> tasks = Map.of(
                "slow", () -> { settled.add("slow"); return "s"; },
                "bad", () -> { settled.add("bad"); throw new IOException("down"); },
                "quick", () -> { settled.add("quick"); return "q"; });
        var result = RequestAggregator.run(tasks, 2, 3, () -> false);
        assertEquals(Set.of("slow", "bad", "quick"), settled,
                "every task must have finished before run returned");
        assertEquals(3, result.size());
        assertEquals("s", result.get("slow").value());
        assertEquals("q", result.get("quick").value());
        assertInstanceOf(IOException.class, result.get("bad").failure());
    }

    @Test @Timeout(5)
    void workedExample() throws Exception {
        IOException fareDown = new IOException("fare service down");
        Map<String, Callable<Object>> tasks = Map.of(
                "profile", () -> "Ana",
                "fare", () -> { throw fareDown; },
                "eta", () -> 4);
        var result = RequestAggregator.run(tasks, 2, 3, () -> false);
        assertEquals(3, result.size());
        assertEquals("Ana", result.get("profile").value());
        assertNull(result.get("profile").failure());
        assertEquals(4, result.get("eta").value());
        assertNull(result.get("eta").failure());
        assertNull(result.get("fare").value());
        assertSame(fareDown, result.get("fare").failure());
    }

    @Test @Timeout(5)
    void workedExampleWithMaxTasksTwoIsRejectedWithoutRunningCalls() {
        AtomicInteger invoked = new AtomicInteger();
        Map<String, Callable<Object>> tasks = Map.of(
                "profile", () -> { invoked.incrementAndGet(); return "Ana"; },
                "fare", () -> { invoked.incrementAndGet(); throw new IOException("fare service down"); },
                "eta", () -> { invoked.incrementAndGet(); return 4; });
        assertThrows(IllegalArgumentException.class,
                () -> RequestAggregator.run(tasks, 2, 2, () -> false));
        assertEquals(0, invoked.get(), "no call may run when validation fails");
    }
}