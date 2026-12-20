package labs.workerpool;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class WorkerPoolTest {
  @Test
  @Timeout(5)
  void constructorRejectsNonPositiveSizes() {
    assertThrows(IllegalArgumentException.class, () -> new WorkerPool(0, 1));
    assertThrows(IllegalArgumentException.class, () -> new WorkerPool(-1, 1));
    assertThrows(IllegalArgumentException.class, () -> new WorkerPool(1, 0));
    assertThrows(IllegalArgumentException.class, () -> new WorkerPool(1, -5));
  }

  @Test
  @Timeout(5)
  void submitRejectsNullTask() {
    var pool = new WorkerPool(1, 1);
    try {
      assertThrows(NullPointerException.class, () -> pool.submit(null));
    } finally {
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void workedExampleFromPage() throws Exception {
    var pool = new WorkerPool(1, 1);
    var aStarted = new CountDownLatch(1);
    var releaseA = new CountDownLatch(1);
    try {
      var a =
          pool.submit(
              () -> {
                aStarted.countDown();
                releaseA.await();
                return "A";
              });
      assertTrue(aStarted.await(2, TimeUnit.SECONDS), "A must start running");
      var b = pool.submit(() -> "B");
      assertFalse(b.isDone(), "B is accepted and waits in the queue");
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> "C"));
      releaseA.countDown();
      pool.close();
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> "D"));
      assertEquals("A", a.get(2, TimeUnit.SECONDS));
      assertEquals("B", b.get(2, TimeUnit.SECONDS));
      assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
    } finally {
      releaseA.countDown();
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void rejectedTaskNeverRuns() throws Exception {
    var pool = new WorkerPool(1, 1);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var ran = new AtomicInteger();
    try {
      var first =
          pool.submit(
              () -> {
                started.countDown();
                release.await();
                ran.incrementAndGet();
                return 1;
              });
      assertTrue(started.await(2, TimeUnit.SECONDS));
      var queued =
          pool.submit(
              () -> {
                ran.incrementAndGet();
                return 2;
              });
      assertThrows(
          RejectedExecutionException.class,
          () -> pool.submit(() -> ran.incrementAndGet()));
      release.countDown();
      assertEquals(1, first.get(2, TimeUnit.SECONDS));
      assertEquals(2, queued.get(2, TimeUnit.SECONDS));
      assertEquals(2, ran.get(), "only the two accepted tasks ran; the rejected one never did");
    } finally {
      release.countDown();
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void atMostWorkersRunConcurrently() throws Exception {
    var pool = new WorkerPool(3, 3);
    var threeStarted = new CountDownLatch(3);
    var release = new CountDownLatch(1);
    var running = new AtomicInteger();
    var maxRunning = new AtomicInteger();
    var futures = new ArrayList<Future<String>>();
    try {
      for (int i = 0; i < 6; i++) {
        if (i == 3) {
          assertTrue(threeStarted.await(2, TimeUnit.SECONDS), "three tasks must be running at once");
        }
        futures.add(
            pool.submit(
                () -> {
                  maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                  threeStarted.countDown();
                  release.await();
                  running.decrementAndGet();
                  return "done";
                }));
      }
      release.countDown();
      for (var f : futures) assertEquals("done", f.get(2, TimeUnit.SECONDS));
      assertEquals(3, maxRunning.get(), "at most workers tasks run at the same time");
    } finally {
      release.countDown();
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void closeStopsAdmissionWithoutWaitingAndDrainsAcceptedWork() throws Exception {
    var pool = new WorkerPool(1, 1);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      var running =
          pool.submit(
              () -> {
                started.countDown();
                release.await();
                return "r";
              });
      assertTrue(started.await(2, TimeUnit.SECONDS));
      var queued = pool.submit(() -> "q");
      long before = System.nanoTime();
      pool.close();
      long elapsed = System.nanoTime() - before;
      assertTrue(elapsed < TimeUnit.SECONDS.toNanos(2), "close() must return immediately");
      assertFalse(running.isDone(), "close() does not wait for accepted tasks");
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> "x"));
      pool.close();
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> "y"));
      release.countDown();
      assertEquals("r", running.get(2, TimeUnit.SECONDS));
      assertEquals("q", queued.get(2, TimeUnit.SECONDS), "queued work still finishes after close");
      assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void awaitTerminationFalseOnTimeoutTrueAfterCompletion() throws Exception {
    var pool = new WorkerPool(1, 1);
    var release = new CountDownLatch(1);
    try {
      var task =
          pool.submit(
              () -> {
                release.await();
                return 1;
              });
      assertFalse(pool.awaitTermination(200, TimeUnit.MILLISECONDS), "unfinished work must time out");
      pool.close();
      release.countDown();
      assertEquals(1, task.get(2, TimeUnit.SECONDS));
      assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void abortCancelsQueuedInterruptsRunningAndStopsAdmission() throws Exception {
    var pool = new WorkerPool(1, 2);
    var started = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var queuedRan = new AtomicInteger();
    try {
      var first =
          pool.submit(
              () -> {
                started.countDown();
                try {
                  new CountDownLatch(1).await();
                } catch (InterruptedException e) {
                  interrupted.countDown();
                }
                return "first";
              });
      assertTrue(started.await(2, TimeUnit.SECONDS));
      var second =
          pool.submit(
              () -> {
                queuedRan.incrementAndGet();
                return 2;
              });
      var third =
          pool.submit(
              () -> {
                queuedRan.incrementAndGet();
                return 3;
              });
      assertEquals(2, pool.abort(), "abort returns the number of queued tasks removed");
      assertTrue(second.isCancelled());
      assertTrue(third.isCancelled());
      assertThrows(CancellationException.class, second::get);
      assertEquals(0, queuedRan.get(), "cancelled queued tasks never run");
      assertTrue(interrupted.await(2, TimeUnit.SECONDS), "running tasks are interrupted");
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> 4));
      assertEquals("first", first.get(2, TimeUnit.SECONDS), "interrupted cooperative task finished");
      assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
    } finally {
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void abortWithNothingQueuedReturnsZero() throws Exception {
    var pool = new WorkerPool(2, 1);
    var firstStarted = new CountDownLatch(1);
    var bothStarted = new CountDownLatch(2);
    var release = new CountDownLatch(1);
    try {
      pool.submit(
          () -> {
            firstStarted.countDown();
            bothStarted.countDown();
            release.await();
            return 1;
          });
      assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
      pool.submit(
          () -> {
            bothStarted.countDown();
            release.await();
            return 2;
          });
      assertTrue(bothStarted.await(2, TimeUnit.SECONDS));
      assertEquals(0, pool.abort(), "no queued tasks means nothing to cancel");
      assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS), "interrupted running tasks finish");
    } finally {
      release.countDown();
    }
  }

  @Test
  @Timeout(5)
  void abortAccountsForPending() throws Exception {
    var pool = new WorkerPool(1, 1);
    var started = new CountDownLatch(1);
    try {
      var first =
          pool.submit(
              () -> {
                started.countDown();
                new CountDownLatch(1).await();
                return 1;
              });
      assertTrue(started.await(1, TimeUnit.SECONDS));
      var second = pool.submit(() -> 2);
      assertEquals(1, pool.abort());
      assertTrue(second.isCancelled());
      assertThrows(ExecutionException.class, () -> first.get(1, TimeUnit.SECONDS));
      assertTrue(pool.awaitTermination(1, TimeUnit.SECONDS));
    } finally {
      pool.abort();
    }
  }

  @Test
  @Timeout(5)
  void saturationAndDrain() throws Exception {
    var pool = new WorkerPool(1, 1);
    var started = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try {
      var first =
          pool.submit(
              () -> {
                started.countDown();
                release.await();
                return 1;
              });
      assertTrue(started.await(1, TimeUnit.SECONDS));
      var second = pool.submit(() -> 2);
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> 3));
      pool.close();
      pool.close();
      assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> 4));
      release.countDown();
      assertEquals(1, first.get(1, TimeUnit.SECONDS));
      assertEquals(2, second.get(1, TimeUnit.SECONDS));
      assertTrue(pool.awaitTermination(1, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      pool.close();
    }
  }

  @Test
  @Timeout(5)
  void failuresAreObserved() throws Exception {
    var pool = new WorkerPool(1, 1);
    try {
      var result =
          pool.submit(
              () -> {
                throw new IllegalStateException("boom");
              });
      assertInstanceOf(
          IllegalStateException.class,
          assertThrows(ExecutionException.class, () -> result.get(1, TimeUnit.SECONDS)).getCause());
      var next = pool.submit(() -> 7);
      assertEquals(7, next.get(1, TimeUnit.SECONDS));
    } finally {
      pool.close();
    }
    assertTrue(pool.awaitTermination(1, TimeUnit.SECONDS));
  }

  @Test
  @Timeout(5)
  void eachAcceptedTaskGetsItsOwnFuture() throws Exception {
    var pool = new WorkerPool(2, 2);
    try {
      Callable<Integer> task = () -> 1;
      var first = pool.submit(task);
      var second = pool.submit(task);
      assertNotSame(first, second, "every accepted submission gets its own future");
      assertEquals(1, first.get(2, TimeUnit.SECONDS));
      assertEquals(1, second.get(2, TimeUnit.SECONDS));
    } finally {
      pool.close();
    }
    assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
  }
}
