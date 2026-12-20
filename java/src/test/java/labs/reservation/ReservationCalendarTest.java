package labs.reservation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class ReservationCalendarTest {
  private static ReservationCalendar.Interval iv(long start, long end) {
    return new ReservationCalendar.Interval(start, end);
  }

  @Test
  void constructorRejectsNonPositiveCapacity() {
    assertThrows(IllegalArgumentException.class, () -> new ReservationCalendar(0));
    assertThrows(IllegalArgumentException.class, () -> new ReservationCalendar(-1));
    assertDoesNotThrow(() -> new ReservationCalendar(1));
  }

  @Test
  void invalidInputsRejected() {
    var c = new ReservationCalendar(3);
    // Empty id.
    assertThrows(IllegalArgumentException.class, () -> c.book("", iv(0, 10)));
    assertThrows(IllegalArgumentException.class, () -> c.bookUnits("", iv(0, 10), 1));
    assertThrows(IllegalArgumentException.class, () -> c.reschedule("", iv(0, 10), 1));
    // start >= end.
    assertThrows(IllegalArgumentException.class, () -> c.book("a", iv(5, 5)));
    assertThrows(IllegalArgumentException.class, () -> c.book("a", iv(6, 5)));
    assertThrows(IllegalArgumentException.class, () -> c.bookUnits("a", iv(5, 5), 1));
    // units <= 0.
    assertThrows(IllegalArgumentException.class, () -> c.bookUnits("a", iv(0, 10), 0));
    assertThrows(IllegalArgumentException.class, () -> c.bookUnits("a", iv(0, 10), -1));
    // units > capacity.
    assertThrows(IllegalArgumentException.class, () -> c.bookUnits("a", iv(0, 10), 4));
    assertThrows(IllegalArgumentException.class, () -> c.reschedule("a", iv(0, 10), 4));
    // Nothing installed by the rejected calls.
    assertTrue(c.book("a", iv(0, 10)));
  }

  @Test
  void workedExample() {
    var c = new ReservationCalendar(3);
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
    assertTrue(c.book("b", iv(10, 20)));
    assertFalse(c.reschedule("a", iv(10, 20), 3)); // 3 + b's 1 = 4 > 3; old kept.
    assertFalse(c.bookUnits("c", iv(0, 10), 2)); // 2 + 2 = 4 > 3.
    assertTrue(c.reschedule("a", iv(20, 30), 3)); // fits: nothing else in [20,30).
    assertEquals(1, c.expire(20)); // removes b ([10,20) ends at 20).
    assertEquals(0, c.expire(20)); // a ends at 30 > 20, stays.
    assertFalse(c.bookUnits("d", iv(20, 30), 1)); // a still holds [20,30) x 3.
  }

  @Test
  void boundariesAndLifecycle() {
    var c = new ReservationCalendar(1);
    assertTrue(c.book("a", iv(0, 10)));
    assertTrue(c.book("b", iv(10, 20))); // [0,10) and [10,20) touch but do not overlap.
    assertFalse(c.book("c", iv(5, 15)));
    assertTrue(c.book("a", iv(0, 10))); // identical repeat is idempotent.
    assertThrows(
        IllegalArgumentException.class, () -> c.book("a", iv(0, 11))); // ID conflict.
    assertTrue(c.cancel("a"));
    assertFalse(c.cancel("a")); // second cancel reports nothing removed.
    assertEquals(1, c.expire(20)); // b's end == now is removed.
  }

  @Test
  void idempotentRepeatConsumesNoExtraUnit() {
    var c = new ReservationCalendar(3);
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
    assertTrue(c.bookUnits("a", iv(0, 10), 2)); // idempotent: still only 2 units held.
    assertTrue(c.book("b", iv(0, 10))); // 2 + 1 = 3 fits.
    assertFalse(c.book("d", iv(0, 10))); // 3 + 1 > 3.
    assertThrows(
        IllegalArgumentException.class, () -> c.bookUnits("a", iv(0, 10), 1)); // conflict: units differ.
    assertThrows(
        IllegalArgumentException.class, () -> c.bookUnits("a", iv(0, 11), 2)); // conflict: interval differs.
  }

  @Test
  void rescheduleRequiresExistingId() {
    var c = new ReservationCalendar(3);
    assertThrows(IllegalArgumentException.class, () -> c.reschedule("nope", iv(0, 10), 1));
    assertTrue(c.book("a", iv(0, 10)));
    assertDoesNotThrow(() -> c.reschedule("a", iv(1, 11), 1));
  }

  @Test
  void failedRescheduleKeepsOldBooking() {
    var c = new ReservationCalendar(3);
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
    assertTrue(c.book("b", iv(5, 15))); // overlaps a's tail.
    assertFalse(c.reschedule("a", iv(10, 20), 3)); // 3 + b's 1 = 4 > 3.
    // a still holds [0,10) x 2: two more units there would overflow.
    assertFalse(c.bookUnits("x", iv(0, 5), 2));
    // a was not installed at [10,20): only b's 1 unit is there.
    assertTrue(c.bookUnits("y", iv(10, 20), 2));
  }

  @Test
  void successfulRescheduleReleasesOldInterval() {
    var c = new ReservationCalendar(2);
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
    assertFalse(c.book("b", iv(5, 15))); // a blocks [5,10).
    assertTrue(c.reschedule("a", iv(20, 30), 2));
    assertTrue(c.book("b", iv(5, 15))); // old a gone, fits.
    assertEquals(2, c.expire(100)); // both entries end before 100.
  }

  @Test
  void expireBoundaryAndForgetsDedupHistory() {
    var c = new ReservationCalendar(2);
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
    assertTrue(c.book("b", iv(10, 20)));
    assertEquals(0, c.expire(9)); // a ends at 10 > 9, b ends at 20 > 9.
    assertEquals(1, c.expire(10)); // a: end == now is removed.
    assertEquals(0, c.expire(10)); // nothing left with end <= 10.
    assertEquals(1, c.expire(20)); // b: end == now is removed.
    assertEquals(0, c.expire(20));
    // Expired id is forgotten: same id and interval may be re-booked.
    assertTrue(c.bookUnits("a", iv(0, 10), 2));
  }

  @Test
  void cancelFreesIdForReuse() {
    var c = new ReservationCalendar(1);
    assertTrue(c.book("a", iv(0, 10)));
    assertFalse(c.book("b", iv(0, 10)));
    assertTrue(c.cancel("a"));
    assertFalse(c.cancel("ghost"));
    assertTrue(c.bookUnits("a", iv(20, 30), 1)); // same id, new interval: no conflict.
  }

  @Test
  void concurrentCapacity() throws Exception {
    var c = new ReservationCalendar(3);
    int accepted = 0;
    try (var executor = Executors.newFixedThreadPool(8)) {
      var futures = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 100; i++) {
        String id = Integer.toString(i);
        futures.add(executor.submit(() -> c.book(id, iv(0, 10))));
      }
      for (var future : futures)
        if (future.get(5, TimeUnit.SECONDS)) accepted++;
    }
    assertEquals(3, accepted);
  }

  @Test
  void concurrentWeightedCapacity() throws Exception {
    var c = new ReservationCalendar(3);
    assertTrue(c.bookUnits("anchor", iv(0, 10), 2)); // exactly one unit left.
    try (var executor = Executors.newFixedThreadPool(4)) {
      var futures = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 50; i++) {
        String id = "w" + i;
        futures.add(executor.submit(() -> c.bookUnits(id, iv(0, 10), 1)));
      }
      int accepted = 0;
      for (var future : futures)
        if (future.get(5, TimeUnit.SECONDS)) accepted++;
      assertEquals(1, accepted);
    }
    assertFalse(c.book("after", iv(0, 10))); // all units consumed.
  }

  @Test
  void concurrentRescheduleAtMostOneReplacementWins() throws Exception {
    // Capacity 3: a and b each hold [0,10) x 1. All threads propose a 2-unit
    // replacement in [10,20). Each reschedule excludes only its own id, so the
    // first install blocks the other id forever; exactly that id's 8 proposals
    // succeed and a second install would put 4 units over capacity.
    var c = new ReservationCalendar(3);
    assertTrue(c.book("a", iv(0, 10)));
    assertTrue(c.book("b", iv(0, 10)));
    try (var executor = Executors.newFixedThreadPool(4)) {
      var futures = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 16; i++) {
        String id = (i % 2 == 0) ? "a" : "b";
        futures.add(executor.submit(() -> c.reschedule(id, iv(10, 20), 2)));
      }
      int accepted = 0;
      for (var future : futures)
        if (future.get(5, TimeUnit.SECONDS)) accepted++;
      assertEquals(8, accepted);
    }
    // The winner holds [10,20) x 2: no room for another 2-unit booking there.
    assertFalse(c.bookUnits("probe", iv(10, 20), 2));
    // The loser kept its old [0,10) x 1 unit: adding 3 units there overflows.
    assertFalse(c.bookUnits("loser", iv(0, 10), 3));
    assertTrue(c.bookUnits("loser", iv(20, 30), 1)); // free slot elsewhere.
  }
}