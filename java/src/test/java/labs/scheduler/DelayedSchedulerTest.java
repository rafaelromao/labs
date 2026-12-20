package labs.scheduler;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DelayedSchedulerTest {

  @Test
  @Timeout(5)
  void invalidCapacityRejected() {
    assertThrows(IllegalArgumentException.class, () -> new DelayedScheduler(0));
    assertThrows(IllegalArgumentException.class, () -> new DelayedScheduler(-1));
  }

  @Test
  @Timeout(5)
  void workedExample() {
    var s = new DelayedScheduler(2);
    var ran = new ArrayList<String>();
    s.schedule("a", 10, () -> ran.add("a"));
    s.schedule("b", 5, () -> ran.add("b"));
    s.schedule("a", 3, () -> ran.add("a2"));
    // a is replaced, not duplicated: earliest pending due is 3.
    assertEquals(3, s.next().orElseThrow());
    assertEquals(1, s.runDue(4));
    assertEquals(List.of("a2"), ran);
    assertTrue(s.cancel("b"));
    assertEquals(0, s.runDue(100));
    assertFalse(s.cancel("b"));
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void capacityRejectsNewIdButAllowsReplace() {
    var s = new DelayedScheduler(2);
    s.schedule("a", 1, () -> {});
    s.schedule("b", 2, () -> {});
    assertThrows(IllegalStateException.class, () -> s.schedule("c", 3, () -> {}));
    // Replacing an existing id is allowed at capacity.
    s.schedule("a", 9, () -> {});
    assertEquals(2, s.next().orElseThrow()); // b is still the earliest pending
    assertFalse(s.cancel("c"));
    assertEquals(2, s.runDue(9)); // b@2 and a@9 both run
    assertFalse(s.next().isPresent());
    // Freeing slots lets a new id in.
    s.schedule("c", 4, () -> {});
    assertEquals(4, s.next().orElseThrow());
    assertTrue(s.cancel("c"));
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void runDueBoundaryAtNow() {
    var s = new DelayedScheduler(4);
    var ran = new ArrayList<String>();
    s.schedule("eq", 10, () -> ran.add("eq"));
    s.schedule("after", 11, () -> ran.add("after"));
    assertEquals(0, s.runDue(9));
    assertTrue(ran.isEmpty());
    assertEquals(1, s.runDue(10));
    assertEquals(List.of("eq"), ran);
    assertEquals(11, s.next().orElseThrow());
    assertEquals(0, s.runDue(10));
    assertEquals(1, s.runDue(11));
    assertEquals(List.of("eq", "after"), ran);
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void earliestFirstAndExactCount() {
    var s = new DelayedScheduler(5);
    var order = new ArrayList<String>();
    s.schedule("c", 30, () -> order.add("c"));
    s.schedule("a", 10, () -> order.add("a"));
    s.schedule("b", 20, () -> order.add("b"));
    assertEquals(10, s.next().orElseThrow());
    assertEquals(3, s.runDue(30));
    assertEquals(List.of("a", "b", "c"), order);
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void equalDeadlinesRunInIdentityOrder() {
    var s = new DelayedScheduler(5);
    var order = new ArrayList<String>();
    s.schedule("b", 10, () -> order.add("b"));
    s.schedule("a", 10, () -> order.add("a"));
    s.schedule("c", 10, () -> order.add("c"));
    assertEquals(3, s.runDue(10));
    assertEquals(List.of("a", "b", "c"), order);
  }

  @Test
  @Timeout(5)
  void negativeDueTimesAreAllowed() {
    var s = new DelayedScheduler(2);
    var ran = new ArrayList<String>();
    s.schedule("past", -5, () -> ran.add("past"));
    s.schedule("zero", 0, () -> ran.add("zero"));
    assertEquals(-5, s.next().orElseThrow());
    assertEquals(2, s.runDue(0));
    assertEquals(List.of("past", "zero"), ran);
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void cancelPendingClaimedAndUnknown() {
    var s = new DelayedScheduler(3);
    var ran = new ArrayList<String>();
    s.schedule("p", 5, () -> ran.add("p"));
    assertTrue(s.cancel("p"));
    assertFalse(s.cancel("p"));
    assertFalse(s.cancel("nope"));
    assertFalse(s.next().isPresent());

    // Once claimed by runDue, cancel cannot stop the task.
    s.schedule("q", 5, () -> ran.add("q"));
    assertEquals(1, s.runDue(5));
    assertFalse(s.cancel("q"));
    assertEquals(List.of("q"), ran);

    // Rescheduling a claimed id creates new pending work, not an edit.
    s.schedule("q", 7, () -> ran.add("q2"));
    assertTrue(s.cancel("q"));
    assertFalse(s.next().isPresent());
    assertEquals(List.of("q"), ran);
  }

  @Test
  @Timeout(5)
  void callbackReschedulesAndCancelsOutsideSnapshot() {
    var s = new DelayedScheduler(3);
    var order = new ArrayList<String>();
    s.schedule(
        "a",
        10,
        () -> {
          order.add("a");
          // Self-reschedule with an already-due time: not part of this snapshot.
          s.schedule("a", 10, () -> order.add("a2"));
          // Reentrant cancel while callbacks run outside the lock: no deadlock.
          s.cancel("c");
        });
    s.schedule("c", 99, () -> order.add("c"));
    assertEquals(1, s.runDue(10));
    assertEquals(List.of("a"), order);
    // c was cancelled reentrantly by the callback.
    assertFalse(s.cancel("c"));
    // The self-rescheduled a@10 is pending and runs only on a later drive.
    assertEquals(10, s.next().orElseThrow());
    assertEquals(1, s.runDue(10));
    assertEquals(List.of("a", "a2"), order);
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void callbackFailurePropagatesAndSkipsRestOfSnapshot() {
    var s = new DelayedScheduler(3);
    var order = new ArrayList<String>();
    s.schedule(
        "boom",
        10,
        () -> {
          order.add("boom");
          throw new IllegalStateException("boom");
        });
    s.schedule("later", 10, () -> order.add("later"));
    var ex = assertThrows(IllegalStateException.class, () -> s.runDue(10));
    assertEquals("boom", ex.getMessage());
    assertEquals(List.of("boom"), order);
    // The whole snapshot was claimed first: "later" was claimed and discarded.
    assertEquals(0, s.runDue(20));
    assertFalse(s.next().isPresent());
  }

  @Test
  @Timeout(5)
  void dueRescheduleAndReentrant() {
    var s = new DelayedScheduler(2);
    var order = new ArrayList<Integer>();
    s.schedule("a", 10, () -> order.add(1));
    s.schedule("b", 20, () -> order.add(2));
    s.schedule("a", 30, () -> order.add(3));
    assertEquals(20, s.next().orElseThrow());
    assertEquals(0, s.runDue(19));
    assertTrue(s.cancel("b"));
    assertFalse(s.cancel("b"));
    s.schedule(
        "b",
        30,
        () -> {
          order.add(4);
          s.schedule("c", 30, () -> order.add(5));
        });
    assertEquals(2, s.runDue(30));
    assertEquals(List.of(3, 4), order);
    assertEquals(1, s.runDue(30));
    assertEquals(List.of(3, 4, 5), order);
  }

  @Test
  @Timeout(5)
  void earlierDeadlineWakesAndOwnerJoins() throws Exception {
    var s = new DelayedScheduler(2);
    long origin = System.nanoTime();
    var ran = new CountDownLatch(1);
    s.schedule("later", TimeUnit.HOURS.toNanos(1), () -> fail("late task ran"));
    var failure = new AtomicReference<Throwable>();
    var owner =
        new Thread(
            () -> {
              try {
                s.run(() -> System.nanoTime() - origin);
              } catch (InterruptedException expected) {
              } catch (Throwable e) {
                failure.set(e);
              }
            });
    owner.start();
    try {
      s.schedule("earlier", 0, ran::countDown);
      assertTrue(ran.await(5, TimeUnit.SECONDS));
    } finally {
      owner.interrupt();
      owner.join(5000);
    }
    assertFalse(owner.isAlive());
    assertNull(failure.get());
  }

  @Test
  @Timeout(5)
  void ownerThreadExitsOnInterrupt() throws Exception {
    var s = new DelayedScheduler(1);
    long origin = System.nanoTime();
    s.schedule("far", TimeUnit.HOURS.toNanos(1), () -> fail("far task ran"));
    var failure = new AtomicReference<Throwable>();
    var owner =
        new Thread(
            () -> {
              try {
                s.run(() -> System.nanoTime() - origin);
              } catch (InterruptedException expected) {
              } catch (Throwable t) {
                failure.set(t);
              }
            });
    owner.start();
    owner.interrupt();
    owner.join(5000);
    assertFalse(owner.isAlive());
    assertNull(failure.get());
  }
}
