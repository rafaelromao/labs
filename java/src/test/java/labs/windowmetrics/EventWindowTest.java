package labs.windowmetrics;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Contract tests for L17: exact rolling-window aggregator over caller-driven time. */
@Timeout(5)
class EventWindowTest {

    private static EventWindow.Event E(long time, long value) {
        return new EventWindow.Event(time, value);
    }

    // ---- configuration validation: both sides of each boundary ----

    @Test
    void constructorAcceptsPositiveWidthAndCapacity() {
        // A valid configuration must be constructible AND functional.
        var w = new EventWindow(1, 1);
        w.add(E(1, 1));
        assertEquals(1, w.query(1, 1).count());
        var w2 = new EventWindow(10, 2);
        w2.add(E(1, 5));
        w2.add(E(2, 6));
        assertEquals(List.of(6L, 5L), w2.query(2, 2).top());
        var big = new EventWindow(Long.MAX_VALUE, Integer.MAX_VALUE);
        big.add(E(0, 1));
        assertEquals(1, big.query(Long.MAX_VALUE - 1, 1).count());
    }

    @Test
    void constructorRejectsNonPositiveArguments() {
        assertThrows(IllegalArgumentException.class, () -> new EventWindow(0, 1), "width=0");
        assertThrows(IllegalArgumentException.class, () -> new EventWindow(-1, 1), "width<0");
        assertThrows(IllegalArgumentException.class, () -> new EventWindow(10, 0), "capacity=0");
        assertThrows(IllegalArgumentException.class, () -> new EventWindow(10, -2), "capacity<0");
        assertThrows(IllegalArgumentException.class, () -> new EventWindow(0, 0));
    }

    // ---- worked example from the page ----

    @Test
    void workedExample() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(4, 9));
        w.add(E(4, 2));

        EventWindow.Snapshot s1 = w.query(4, 2);
        assertEquals(3, s1.count());
        assertEquals(OptionalLong.of(9), s1.maximum());
        assertEquals(List.of(9L, 5L), s1.top());

        // Event at 1 is exactly 10 old at watermark 11: left-open window (1, 11].
        EventWindow.Snapshot s2 = w.query(11, 5);
        assertEquals(2, s2.count());
        assertEquals(OptionalLong.of(9), s2.maximum());
        assertEquals(List.of(9L, 2L), s2.top());

        // Watermark is 11, so an event stamped 8 is late even though 8 is inside (1, 11].
        assertThrows(IllegalArgumentException.class, () -> w.add(E(8, 7)));
    }

    // ---- watermark rules: monotonic, nonnegative, equal is fine ----

    @Test
    void negativeTimeIsRejectedOnAddAndQuery() {
        var w = new EventWindow(10, 5);
        assertThrows(IllegalArgumentException.class, () -> w.add(E(-1, 1)));
        assertThrows(IllegalArgumentException.class, () -> w.query(-1, 1));
        // A fresh window may still start at 0.
        assertDoesNotThrow(() -> w.add(E(0, 1)));
    }

    @Test
    void lateAddIsRejectedEvenInsideWindow() {
        var w = new EventWindow(10, 5);
        w.add(E(5, 1));
        w.add(E(8, 2));
        // Time only moves forward: 7 < 8 is late even though it lies in the window.
        assertThrows(IllegalArgumentException.class, () -> w.add(E(7, 3)));
        assertEquals(2, w.query(8, 5).count());
    }

    @Test
    void equalTimeIsAccepted() {
        var w = new EventWindow(10, 5);
        w.add(E(5, 1));
        assertDoesNotThrow(() -> w.add(E(5, 2)));
        assertEquals(2, w.query(5, 5).count());
        assertEquals(2, w.query(5, 5).count(), "re-querying same time is fine");
    }

    @Test
    void equalTimestampsAreSeparateObservationsNoDedup() {
        var w = new EventWindow(10, 5);
        w.add(E(4, 7));
        w.add(E(4, 7));
        EventWindow.Snapshot s = w.query(4, 5);
        assertEquals(2, s.count());
        assertEquals(List.of(7L, 7L), s.top());
    }

    // ---- expiry boundary: window is (t - width, t] ----

    @Test
    void eventExactlyWidthOldExpires() {
        var w = new EventWindow(10, 5);
        w.add(E(0, 1));
        w.add(E(5, 2));
        // At 9 both retained: (-1, 9].
        assertEquals(2, w.query(9, 5).count());
        // At 10 the event at 0 is exactly width old: (0, 10].
        assertEquals(1, w.query(10, 5).count());
        assertEquals(OptionalLong.of(2), w.query(10, 5).maximum());
    }

    @Test
    void pageTimelineSteps() {
        var w = new EventWindow(10, 3);
        w.add(E(0, 100));
        w.add(E(5, 200));
        assertEquals(List.of(200L, 100L), w.query(9, 2).top());
        assertEquals(List.of(200L), w.query(10, 2).top());
        // After query(10) the watermark is 10, so 9 is late.
        assertThrows(IllegalArgumentException.class, () -> w.add(E(9, 300)));
        assertDoesNotThrow(() -> w.add(E(10, 300)));
        // Advance to 20: both events are now >= width old.
        EventWindow.Snapshot s = w.query(20, 5);
        assertEquals(0, s.count());
        assertTrue(s.maximum().isEmpty());
        assertEquals(List.of(), s.top());
    }

    @Test
    void queryAdvancesWatermarkSoLaterOldEventIsLate() {
        var w = new EventWindow(10, 5);
        w.add(E(5, 1));
        w.query(11, 1);
        assertThrows(IllegalArgumentException.class, () -> w.add(E(10, 2)));
        assertDoesNotThrow(() -> w.add(E(11, 2)));
    }

    // ---- capacity: bounded retention with explicit rejection ----

    @Test
    void capacityRejectsWhenFullAndStillAdvancesWatermark() {
        var w = new EventWindow(10, 1);
        w.add(E(0, 1));
        // Full: event at 0 still live at watermark 5.
        assertThrows(IllegalStateException.class, () -> w.add(E(5, 2)));
        // Watermark advanced to 5 even though the add failed.
        assertThrows(IllegalArgumentException.class, () -> w.add(E(4, 3)), "4 < 5 is late");
        // Still full at 5: nothing expired yet.
        assertThrows(IllegalStateException.class, () -> w.add(E(5, 3)));
        // At 10 the event at 0 expires, so admission succeeds.
        assertDoesNotThrow(() -> w.add(E(10, 4)));
        assertEquals(1, w.query(10, 5).count());
        assertEquals(OptionalLong.of(4), w.query(10, 5).maximum());
    }

    @Test
    void capacityCountsLiveEventsAfterExpiry() {
        var w = new EventWindow(10, 2);
        w.add(E(0, 1));
        w.add(E(5, 2));
        // Full with two live events.
        assertThrows(IllegalStateException.class, () -> w.add(E(9, 3)));
        // The event at 0 expires at watermark 10, freeing a slot.
        assertDoesNotThrow(() -> w.add(E(10, 3)));
        // Window (0, 10] now holds the events at 5 and 10.
        assertEquals(2, w.query(10, 2).count());
        assertEquals(List.of(3L, 2L), w.query(10, 2).top());
        // At 11 the event at 0 is gone and 5, 10 remain in (1, 11].
        assertEquals(2, w.query(11, 2).count());
        assertEquals(List.of(3L, 2L), w.query(11, 2).top());
        // At 15 the event at 5 expires too: only the event at 10 remains.
        assertEquals(1, w.query(15, 2).count());
        assertEquals(List.of(3L), w.query(15, 2).top());
    }

    // ---- query semantics: count, maximum, top-k ----

    @Test
    void emptyWindowHasNoMaximum() {
        var w = new EventWindow(10, 5);
        EventWindow.Snapshot s = w.query(0, 3);
        assertEquals(0, s.count());
        assertTrue(s.maximum().isEmpty(), "empty window must have absent maximum, not zero");
        assertEquals(List.of(), s.top());
    }

    @Test
    void zeroAndNegativeMaximaAreValid() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 0));
        assertEquals(OptionalLong.of(0), w.query(1, 1).maximum());
        var v = new EventWindow(10, 5);
        v.add(E(1, -3));
        v.add(E(2, -7));
        assertEquals(OptionalLong.of(-3), v.query(2, 2).maximum());
    }

    @Test
    void topIsDescendingWithDuplicatesCappedAtK() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(2, 9));
        w.add(E(3, 9));
        w.add(E(4, 2));
        assertEquals(List.of(9L, 9L, 5L), w.query(4, 3).top());
        assertEquals(List.of(9L, 9L, 5L, 2L), w.query(4, 4).top());
    }

    @Test
    void kLargerThanWindowReturnsAll() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(2, 9));
        assertEquals(List.of(9L, 5L), w.query(2, 100).top());
    }

    @Test
    void kZeroReturnsEmptyTopButRealAggregates() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(2, 9));
        EventWindow.Snapshot s = w.query(2, 0);
        assertEquals(0, s.top().size());
        assertEquals(2, s.count());
        assertEquals(OptionalLong.of(9), s.maximum());
    }

    @Test
    void negativeKIsRejected() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        assertThrows(IllegalArgumentException.class, () -> w.query(1, -1));
    }

    @Test
    void countReflectsLiveEventsOnly() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(2, 9));
        w.add(E(3, 2));
        assertEquals(3, w.query(3, 5).count());
        assertEquals(2, w.query(11, 5).count(), "event at 1 expired");
    }

    // ---- returned state must not alias stored state ----

    @Test
    void mutatingReturnedTopCannotCorruptState() {
        var w = new EventWindow(10, 5);
        w.add(E(1, 5));
        w.add(E(2, 9));
        List<Long> top = w.query(2, 5).top();
        try {
            top.clear();
            top.add(0L);
        } catch (UnsupportedOperationException expected) {
            // unmodifiable list is a valid way to satisfy this contract
        }
        assertEquals(List.of(9L, 5L), w.query(2, 5).top());
        assertEquals(2, w.query(2, 5).count());
    }
}