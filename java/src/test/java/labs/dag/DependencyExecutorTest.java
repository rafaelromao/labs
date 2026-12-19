package labs.dag;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class DependencyExecutorTest {

    private static DependencyExecutor.Task<Integer> task(Callable<Integer> run, String... deps) {
        return new DependencyExecutor.Task<>(List.of(deps), run);
    }

    private static void spin(long millis) {
        long end = System.nanoTime() + millis * 1_000_000L;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
    }

    // ---- worked example from the contract page ----

    @Test
    void workedExampleLintFailsSkipsDownstreamButKeepsIndependentBranches() throws Exception {
        AtomicInteger lintRuns = new AtomicInteger();
        AtomicInteger packageRuns = new AtomicInteger();
        AtomicInteger deployRuns = new AtomicInteger();
        var tasks = Map.of(
                "build", task(() -> 1),
                "test", task(() -> 2, "build"),
                "lint", task(() -> {
                    lintRuns.incrementAndGet();
                    throw new IllegalStateException("boom");
                }, "build"),
                "package", task(() -> {
                    packageRuns.incrementAndGet();
                    return 3;
                }, "test", "lint"),
                "deploy", task(() -> {
                    deployRuns.incrementAndGet();
                    return 4;
                }, "package"),
                "docs", task(() -> 5));
        var result = DependencyExecutor.execute(tasks, 2, 6, () -> false);
        assertEquals(6, result.size());
        assertEquals(1, result.get("build").value());
        assertFalse(result.get("build").skipped());
        assertNull(result.get("build").failure());
        assertEquals(2, result.get("test").value());
        assertEquals(1, lintRuns.get());
        assertEquals(0, packageRuns.get());
        assertEquals(0, deployRuns.get());
        assertTrue(result.get("lint").failure() instanceof IllegalStateException);
        assertEquals("boom", result.get("lint").failure().getMessage());
        assertFalse(result.get("lint").skipped());
        assertNull(result.get("lint").value());
        assertTrue(result.get("package").skipped());
        assertNull(result.get("package").value());
        assertNull(result.get("package").failure());
        assertTrue(result.get("deploy").skipped());
        assertEquals(5, result.get("docs").value());
    }

    @Test
    void skipsFailedPrerequisites() throws Exception {
        var tasks = Map.of("a", task(() -> 1),
                "b", task(() -> { throw new IllegalStateException(); }, "a"),
                "c", task(() -> { fail("blocked task ran"); return 0; }, "b"));
        var result = DependencyExecutor.execute(tasks, 2, 3, () -> false);
        assertEquals(1, result.get("a").value());
        assertNotNull(result.get("b").failure());
        assertTrue(result.get("c").skipped());
    }

    // ---- validation happens before any callback runs ----

    @Test
    void rejectsCycleBeforeEffectsEvenWithIndependentRoot() {
        AtomicInteger rootRuns = new AtomicInteger();
        var tasks = Map.of(
                "a", task(() -> { fail("a ran"); return 0; }, "b"),
                "b", task(() -> { fail("b ran"); return 0; }, "a"),
                "c", task(() -> { rootRuns.incrementAndGet(); return 3; }));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 2, 3, () -> false));
        assertEquals(0, rootRuns.get());
    }

    @Test
    void rejectsSelfCycle() {
        var tasks = Map.of("a", task(() -> 1, "a"));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 1, 1, () -> false));
    }

    @Test
    void rejectsUnknownDependencyBeforeEffects() {
        AtomicInteger runs = new AtomicInteger();
        var tasks = Map.of(
                "a", task(() -> { runs.incrementAndGet(); return 1; }),
                "b", task(() -> { runs.incrementAndGet(); return 2; }, "missing"));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 2, 2, () -> false));
        assertEquals(0, runs.get());
    }

    @Test
    void rejectsDuplicateDependencyEdgeBeforeEffects() {
        AtomicInteger runs = new AtomicInteger();
        var tasks = Map.of(
                "a", task(() -> { runs.incrementAndGet(); return 1; }),
                "b", task(() -> { runs.incrementAndGet(); return 2; }, "a", "a"));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 2, 2, () -> false));
        assertEquals(0, runs.get());
    }

    @Test
    void rejectsNonPositiveConcurrency() {
        var tasks = Map.of("a", task(() -> 1));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 0, 1, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, -1, 1, () -> false));
    }

    @Test
    void rejectsNonPositiveMaxTasks() {
        var tasks = Map.of("a", task(() -> 1));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 1, 0, () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 1, -1, () -> false));
    }

    @Test
    void rejectsMoreTasksThanMaxTasksButAcceptsExactlyMaxTasks() throws Exception {
        var tasks = Map.of(
                "a", task(() -> 1),
                "b", task(() -> 2),
                "c", task(() -> 3));
        assertThrows(IllegalArgumentException.class,
                () -> DependencyExecutor.execute(tasks, 2, 2, () -> false));
        var result = DependencyExecutor.execute(tasks, 2, 3, () -> false);
        assertEquals(3, result.size());
    }

    @Test
    void emptyGraphReturnsEmptyResult() throws Exception {
        var result = DependencyExecutor.execute(Map.of(), 1, 1, () -> false);
        assertTrue(result.isEmpty());
    }

    @Test
    void singleTaskWithConcurrencyOneSucceeds() throws Exception {
        var result = DependencyExecutor.execute(Map.of("a", task(() -> 42)), 1, 1, () -> false);
        assertEquals(42, result.get("a").value());
        assertFalse(result.get("a").skipped());
        assertNull(result.get("a").failure());
    }

    // ---- execution semantics ----

    @Test
    void childWaitsForAllPrerequisitesAndSeesNoResults() throws Exception {
        AtomicInteger completed = new AtomicInteger();
        var tasks = Map.of(
                "p1", task(() -> { completed.incrementAndGet(); return 10; }),
                "p2", task(() -> { completed.incrementAndGet(); return 20; }),
                "c", task(() -> completed.get(), "p1", "p2"));
        var result = DependencyExecutor.execute(tasks, 2, 3, () -> false);
        assertEquals(10, result.get("p1").value());
        assertEquals(20, result.get("p2").value());
        assertEquals(2, result.get("c").value());
        assertEquals(3, result.size());
    }

    @Test
    void waveBarrierHoldsChildUntilEntirePreviousWaveFinishes() throws Exception {
        AtomicBoolean r2Done = new AtomicBoolean();
        AtomicBoolean childSawR2Done = new AtomicBoolean();
        var tasks = Map.of(
                "r1", task(() -> { spin(50); return 1; }),
                "r2", task(() -> { spin(300); r2Done.set(true); return 2; }),
                "child", task(() -> { childSawR2Done.set(r2Done.get()); return 3; }, "r1"));
        var result = DependencyExecutor.execute(tasks, 2, 3, () -> false);
        assertEquals(1, result.get("r1").value());
        assertEquals(2, result.get("r2").value());
        assertEquals(3, result.get("child").value());
        assertTrue(childSawR2Done.get(),
                "wave 2 task started before the whole wave 1 finished");
    }

    @Test
    void waveRunsAtMostConcurrencyTasksAtOnce() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger observedMax = new AtomicInteger();
        Callable<Integer> worker = () -> {
            int now = active.incrementAndGet();
            observedMax.accumulateAndGet(now, Math::max);
            spin(200);
            active.decrementAndGet();
            return 1;
        };
        var tasks = Map.of("t1", task(worker), "t2", task(worker),
                "t3", task(worker), "t4", task(worker));
        var result = DependencyExecutor.execute(tasks, 2, 4, () -> false);
        assertEquals(4, result.size());
        for (var outcome : result.values()) {
            assertEquals(1, outcome.value());
            assertFalse(outcome.skipped());
        }
        assertTrue(observedMax.get() <= 2,
                "concurrency limit exceeded: observed " + observedMax.get());
        assertTrue(observedMax.get() >= 2,
                "concurrency of 2 never actually ran two tasks at once");
    }

    @Test
    void failureIsRecordedWithoutBlockingHealthySiblings() throws Exception {
        AtomicInteger siblingRuns = new AtomicInteger();
        var tasks = Map.of(
                "bad", task(() -> { throw new IllegalArgumentException("bad input"); }),
                "good", task(() -> { siblingRuns.incrementAndGet(); return 7; }));
        var result = DependencyExecutor.execute(tasks, 2, 2, () -> false);
        assertEquals(1, siblingRuns.get());
        assertEquals(7, result.get("good").value());
        assertFalse(result.get("good").skipped());
        assertTrue(result.get("bad").failure() instanceof IllegalArgumentException);
        assertEquals("bad input", result.get("bad").failure().getMessage());
        assertNull(result.get("bad").value());
        assertFalse(result.get("bad").skipped());
    }

    @Test
    void skipsPropagateTransitivelyAndIndependentBranchKeepsRunning() throws Exception {
        AtomicInteger indepRuns = new AtomicInteger();
        var tasks = Map.of(
                "root", task(() -> { throw new RuntimeException("root failed"); }),
                "mid", task(() -> { fail("mid ran"); return 0; }, "root"),
                "leaf", task(() -> { fail("leaf ran"); return 0; }, "mid"),
                "indep", task(() -> { indepRuns.incrementAndGet(); return 9; }));
        var result = DependencyExecutor.execute(tasks, 2, 4, () -> false);
        assertEquals(4, result.size());
        assertTrue(result.get("root").failure() instanceof RuntimeException);
        assertTrue(result.get("mid").skipped());
        assertTrue(result.get("leaf").skipped(),
                "skip must propagate transitively through skipped prerequisites");
        assertEquals(9, result.get("indep").value());
        assertEquals(1, indepRuns.get());
    }

    @Test
    void cancelledBeforeStartLeavesCallbacksUnrunAndTerminates() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        var tasks = Map.of(
                "a", task(() -> { runs.incrementAndGet(); return 1; }),
                "b", task(() -> { runs.incrementAndGet(); return 2; }, "a"));
        var result = DependencyExecutor.execute(tasks, 2, 2, () -> true);
        assertEquals(2, result.size());
        assertEquals(0, runs.get(), "no callback may run once cancelled");
    }

    @Test
    void taskCopiesDependencyListAtConstruction() throws Exception {
        var deps = new java.util.ArrayList<>(List.of("a"));
        var mutable = new DependencyExecutor.Task<Integer>(deps, () -> 1);
        deps.add("ghost");
        var result = DependencyExecutor.execute(
                Map.of("a", task(() -> 5), "b", mutable), 2, 2, () -> false);
        assertEquals(5, result.get("a").value());
        assertEquals(1, result.get("b").value());
        assertEquals(2, result.size());
    }
}