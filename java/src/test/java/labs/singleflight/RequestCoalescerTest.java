package labs.singleflight;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class RequestCoalescerTest {

  private static void await(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new RuntimeException(e);
    }
  }

  @Test
  @Timeout(5)
  void closeJoinsAndRejects() throws Exception {
    var g = new RequestCoalescer<Integer>(1, Runnable::run, key -> 7);
    assertEquals(7, g.request("a").join());
    g.closeAndWait();
    assertThrows(RejectedExecutionException.class, () -> g.request("b"));
  }

  @Test
  @Timeout(5)
  void sharesAndIsolatesCancellation() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new AtomicInteger();
    try (var executor = Executors.newFixedThreadPool(2)) {
      try {
        var group =
            new RequestCoalescer<Integer>(
                1,
                executor,
                key -> {
                  calls.incrementAndGet();
                  started.countDown();
                  await(release);
                  return 7;
                });
        var first = group.request("a");
        assertTrue(started.await(1, TimeUnit.SECONDS));
        var second = group.request("a");
        assertNotSame(first, second);
        assertThrows(RejectedExecutionException.class, () -> group.request("b"));
        first.cancel(false);
        release.countDown();
        assertEquals(7, second.get(1, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
        assertTrue(first.isCancelled());
      } finally {
        release.countDown();
      }
    }
  }

  @Test
  @Timeout(5)
  void failureAndExecutorRejectionReleaseCapacity() {
    var calls = new AtomicInteger();
    var group =
        new RequestCoalescer<Integer>(
            1,
            Runnable::run,
            key -> {
              if (calls.incrementAndGet() == 1) throw new IllegalStateException("failed");
              return 9;
            });
    assertTrue(group.request("a").isCompletedExceptionally());
    assertEquals(9, group.request("a").join());
    var rejecting =
        new RequestCoalescer<Integer>(
            1,
            task -> {
              throw new RejectedExecutionException();
            },
            key -> 1);
    assertTrue(rejecting.request("a").isCompletedExceptionally());
    assertTrue(rejecting.request("b").isCompletedExceptionally());
  }

  @Test
  @Timeout(5)
  void workedExampleFromPage() throws Exception {
    var aStarted = new CountDownLatch(1);
    var aRelease = new CountDownLatch(1);
    var bStarted = new CountDownLatch(1);
    var bRelease = new CountDownLatch(1);
    var aCalls = new AtomicInteger();
    try (var pool = Executors.newFixedThreadPool(4)) {
      var coalescer =
          new RequestCoalescer<Integer>(
              2,
              pool,
              key -> {
                switch (key) {
                  case "a":
                    aCalls.incrementAndGet();
                    aStarted.countDown();
                    await(aRelease);
                    return 42;
                  case "b":
                    bStarted.countDown();
                    await(bRelease);
                    return 1;
                  default:
                    return 99;
                }
              });
      var first = coalescer.request("a");
      assertTrue(aStarted.await(1, TimeUnit.SECONDS));
      var second = coalescer.request("a");
      var third = coalescer.request("a");
      assertEquals(1, aCalls.get());
      var bFuture = coalescer.request("b");
      assertTrue(bStarted.await(1, TimeUnit.SECONDS));
      assertThrows(RejectedExecutionException.class, () -> coalescer.request("c"));
      aRelease.countDown();
      assertEquals(42, first.get(1, TimeUnit.SECONDS));
      assertEquals(42, second.get(1, TimeUnit.SECONDS));
      assertEquals(42, third.get(1, TimeUnit.SECONDS));
      assertEquals(99, coalescer.request("c").get(1, TimeUnit.SECONDS));
      var aAgain = coalescer.request("a");
      assertEquals(42, aAgain.get(1, TimeUnit.SECONDS));
      assertEquals(2, aCalls.get());
      bRelease.countDown();
      assertEquals(1, bFuture.get(1, TimeUnit.SECONDS));
      coalescer.closeAndWait();
    }
  }

  @Test
  @Timeout(5)
  void executorRejectionFailsFlightAndCleansUpKey() {
    var attempts = new AtomicInteger();
    Executor rejectingOnce =
        task -> {
          if (attempts.incrementAndGet() == 1) throw new RejectedExecutionException("full");
          task.run();
        };
    var calls = new AtomicInteger();
    var coalescer = new RequestCoalescer<Integer>(1, rejectingOnce, key -> { calls.incrementAndGet(); return 5; });
    var failed = coalescer.request("a");
    assertTrue(failed.isCompletedExceptionally());
    var failure = assertThrows(ExecutionException.class, failed::get);
    assertInstanceOf(RejectedExecutionException.class, failure.getCause());
    assertEquals(0, calls.get());
    assertEquals(5, coalescer.request("a").join());
    assertEquals(1, calls.get());
  }

  @Test
  @Timeout(5)
  void concurrentWaitersShareFailureAndKeyIsRetriable() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new AtomicInteger();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var coalescer =
          new RequestCoalescer<Integer>(
              1,
              pool,
              key -> {
                if (calls.incrementAndGet() == 1) {
                  started.countDown();
                  await(release);
                  throw new IllegalStateException("boom");
                }
                return 8;
              });
      var first = coalescer.request("a");
      assertTrue(started.await(1, TimeUnit.SECONDS));
      var second = coalescer.request("a");
      release.countDown();
      var e1 = assertThrows(ExecutionException.class, () -> first.get(2, TimeUnit.SECONDS));
      var e2 = assertThrows(ExecutionException.class, () -> second.get(2, TimeUnit.SECONDS));
      assertInstanceOf(IllegalStateException.class, e1.getCause());
      assertInstanceOf(IllegalStateException.class, e2.getCause());
      assertEquals("boom", e1.getCause().getMessage());
      assertEquals("boom", e2.getCause().getMessage());
      assertEquals(8, coalescer.request("a").join());
      assertEquals(2, calls.get());
    }
  }

  @Test
  @Timeout(5)
  void closeAndWaitJoinsRunningLoad() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var pool = Executors.newFixedThreadPool(2)) {
      var coalescer =
          new RequestCoalescer<Integer>(1, pool, key -> {
            started.countDown();
            await(release);
            return 3;
          });
      var f = coalescer.request("a");
      assertTrue(started.await(1, TimeUnit.SECONDS));
      var closing =
          pool.submit(
              () -> {
                coalescer.closeAndWait();
                return null;
              });
      assertThrows(TimeoutException.class, () -> closing.get(200, TimeUnit.MILLISECONDS));
      release.countDown();
      assertEquals(3, f.get(2, TimeUnit.SECONDS));
      assertDoesNotThrow(() -> closing.get(2, TimeUnit.SECONDS));
      assertThrows(RejectedExecutionException.class, () -> coalescer.request("b"));
    }
  }

  @Test
  @Timeout(5)
  void capacityOneJoinsSameKeyRejectsOtherAndRecovers() throws Exception {
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var calls = new AtomicInteger();
    try (var pool = Executors.newFixedThreadPool(2)) {
      var coalescer =
          new RequestCoalescer<Integer>(
              1,
              pool,
              key -> {
                calls.incrementAndGet();
                started.countDown();
                await(release);
                return 1;
              });
      var first = coalescer.request("a");
      assertTrue(started.await(1, TimeUnit.SECONDS));
      var second = coalescer.request("a");
      assertNotSame(first, second);
      assertThrows(RejectedExecutionException.class, () -> coalescer.request("b"));
      release.countDown();
      assertEquals(1, first.get(2, TimeUnit.SECONDS));
      assertEquals(1, second.get(2, TimeUnit.SECONDS));
      assertEquals(1, calls.get());
      assertEquals(1, coalescer.request("b").join());
      assertEquals(2, calls.get());
      coalescer.closeAndWait();
    }
  }

  @Test
  @Timeout(5)
  void constructorValidatesConfiguration() {
    assertThrows(
        IllegalArgumentException.class, () -> new RequestCoalescer<Integer>(0, Runnable::run, k -> 1));
    assertThrows(
        IllegalArgumentException.class,
        () -> new RequestCoalescer<Integer>(-1, Runnable::run, k -> 1));
    assertThrows(
        NullPointerException.class, () -> new RequestCoalescer<Integer>(1, null, k -> 1));
    assertThrows(
        NullPointerException.class, () -> new RequestCoalescer<Integer>(1, Runnable::run, null));
    var coalescer = new RequestCoalescer<Integer>(1, Runnable::run, k -> 1);
    assertThrows(NullPointerException.class, () -> coalescer.request(null));
  }
}