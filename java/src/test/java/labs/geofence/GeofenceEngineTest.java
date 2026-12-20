package labs.geofence;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import labs.nearby.NearbyIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class GeofenceEngineTest {

    // ---------- helpers ----------

    /** Point on the meridian through the origin at exactly {@code meters} from (0,0). */
    private static NearbyIndex.Point meridian(double meters) {
        return new NearbyIndex.Point(Math.toDegrees(meters / NearbyIndex.EARTH_RADIUS_METERS), 0);
    }

    private static final double EPS = 1e-6; // one micrometre: far above float noise

    private static GeofenceEngine engine(double radius, double margin, int limit) {
        return new GeofenceEngine(new NearbyIndex.Point(0, 0), radius, margin, limit);
    }

    // ---------- kept original test (criteria still hold) ----------

    @Test
    void transitionsHysteresisAndStale() {
        var e = new GeofenceEngine(new NearbyIndex.Point(0, 0), 1000, 500, 1);
        assertTrue(e.observe("a", 1, new NearbyIndex.Point(0, 0)).changed());
        var middle = e.observe("a", 2, new NearbyIndex.Point(0, 0.01));
        assertTrue(middle.inside());
        assertFalse(middle.changed());
        var stale = e.observe("a", 1, new NearbyIndex.Point(0, 1));
        assertTrue(stale.stale());
        assertTrue(stale.inside());
        var exit = e.observe("a", 3, new NearbyIndex.Point(0, 0.02));
        assertTrue(exit.changed());
        assertFalse(exit.inside());
        assertThrows(IllegalStateException.class, () -> e.observe("b", 1, new NearbyIndex.Point(0, 0)));
        e.forget("a");
        assertTrue(e.observe("b", 1, new NearbyIndex.Point(0, 0)).inside());
    }

    // ---------- worked example from the page ----------

    @Test
    void workedExample() {
        var e = engine(100, 20, 10);
        assertEquals(new GeofenceEngine.Result(true, true, false, 1), e.observe("a", 1, meridian(90)));
        assertEquals(new GeofenceEngine.Result(true, false, false, 2), e.observe("a", 2, meridian(110)));
        assertEquals(new GeofenceEngine.Result(false, true, false, 3), e.observe("a", 3, meridian(125)));
        assertEquals(new GeofenceEngine.Result(false, false, false, 4), e.observe("a", 4, meridian(110)));
        // seq 2 again -> stale, state stays outside with sequence 4
        assertEquals(new GeofenceEngine.Result(false, false, true, 4), e.observe("a", 2, meridian(90)));
    }

    // ---------- first observation ----------

    @Test
    void firstObservationInsideEmitsEnter() {
        var e = engine(100, 20, 10);
        assertEquals(new GeofenceEngine.Result(true, true, false, 7), e.observe("a", 7, meridian(0)));
    }

    @Test
    void firstObservationOutsideEmitsNoChange() {
        var e = engine(100, 20, 10);
        assertEquals(new GeofenceEngine.Result(false, false, false, 7), e.observe("a", 7, meridian(200)));
    }

    // ---------- entry boundary ----------

    @Test
    void enterIsInclusiveAtRadius() {
        var e = engine(100, 20, 10);
        // exactly radius -> enter (<=)
        assertEquals(new GeofenceEngine.Result(true, true, false, 1), e.observe("a", 1, meridian(100)));
    }

    @Test
    void enterJustInsideAndJustOutsideRadius() {
        var e = engine(100, 20, 10);
        assertEquals(new GeofenceEngine.Result(true, true, false, 1), e.observe("a", 1, meridian(100 - EPS)));
        // just outside radius but inside the band -> stays inside, no event
        assertEquals(new GeofenceEngine.Result(true, false, false, 2), e.observe("a", 2, meridian(100 + EPS)));
    }

    // ---------- exit boundary (hysteresis) ----------

    @Test
    void stayInsideUpToAndIncludingRadiusPlusMargin() {
        var e = engine(100, 20, 10);
        e.observe("a", 1, meridian(0)); // enter
        // exactly radius+margin -> still inside (<=)
        assertEquals(new GeofenceEngine.Result(true, false, false, 2), e.observe("a", 2, meridian(120)));
    }

    @Test
    void exitJustBeyondRadiusPlusMargin() {
        var e = engine(100, 20, 10);
        e.observe("a", 1, meridian(0));
        assertEquals(new GeofenceEngine.Result(false, true, false, 2), e.observe("a", 2, meridian(120 + EPS)));
        // back into the band -> still outside
        assertEquals(new GeofenceEngine.Result(false, false, false, 3), e.observe("a", 3, meridian(120 - EPS)));
    }

    @Test
    void outsideInHysteresisBandStaysOutside() {
        var e = engine(100, 20, 10);
        // outside the fence, in the band: no state, no event
        assertEquals(new GeofenceEngine.Result(false, false, false, 1), e.observe("a", 1, meridian(110)));
        assertEquals(new GeofenceEngine.Result(false, false, false, 2), e.observe("a", 2, meridian(120)));
        // re-entry needs <= radius
        assertEquals(new GeofenceEngine.Result(true, true, false, 3), e.observe("a", 3, meridian(100)));
    }

    @Test
    void zeroMarginIsInclusiveRadiusTest() {
        var e = engine(100, 0, 10);
        assertEquals(new GeofenceEngine.Result(true, true, false, 1), e.observe("a", 1, meridian(100)));
        assertEquals(new GeofenceEngine.Result(false, true, false, 2), e.observe("a", 2, meridian(100 + EPS)));
        assertEquals(new GeofenceEngine.Result(true, true, false, 3), e.observe("a", 3, meridian(100)));
    }

    // ---------- staleness ----------

    @Test
    void duplicateSequenceIsStale() {
        var e = engine(100, 20, 10);
        e.observe("a", 5, meridian(10)); // accepted
        // duplicate seq -> stale, previous state returned unchanged
        assertEquals(new GeofenceEngine.Result(true, false, true, 5), e.observe("a", 5, meridian(90)));
    }

    @Test
    void olderSequenceIsStaleAndKeepsState() {
        var e = engine(1000, 500, 10);
        assertEquals(new GeofenceEngine.Result(true, true, false, 1),
                e.observe("a", 1, new NearbyIndex.Point(0, 0)));
        assertEquals(new GeofenceEngine.Result(true, false, false, 2),
                e.observe("a", 2, new NearbyIndex.Point(0, 0.01)));
        // older seq at a far point: stale, no transition, previous state kept
        assertEquals(new GeofenceEngine.Result(true, false, true, 2),
                e.observe("a", 1, new NearbyIndex.Point(0, 1)));
    }

    @Test
    void stalenessCheckedBeforeCapacity() {
        var e = engine(100, 20, 1);
        e.observe("a", 1, meridian(0));
        // "a" is already tracked: stale even though the fence is full
        assertEquals(new GeofenceEngine.Result(true, false, true, 1), e.observe("a", 1, meridian(5000)));
    }

    @Test
    void sequencesArePerObject() {
        var e = engine(100, 20, 10);
        e.observe("a", 5, meridian(10));
        // b's low sequence is independent of a's high one
        assertEquals(new GeofenceEngine.Result(false, false, false, 1), e.observe("b", 1, meridian(500)));
        // but a's own older sequence is still stale
        assertTrue(e.observe("a", 4, meridian(0)).stale());
    }

    // ---------- capacity and forgetting ----------

    @Test
    void newObjectRejectedWhenCapacityFull() {
        var e = engine(100, 20, 2);
        e.observe("a", 1, meridian(0));
        e.observe("b", 1, meridian(0));
        assertThrows(IllegalStateException.class, () -> e.observe("c", 1, meridian(0)));
    }

    @Test
    void existingObjectAllowedWhenCapacityFull() {
        var e = engine(100, 20, 1);
        e.observe("a", 1, meridian(0));
        // updating a tracked object is not a "new object"
        assertEquals(new GeofenceEngine.Result(false, true, false, 2), e.observe("a", 2, meridian(5000)));
    }

    @Test
    void forgetFreesASlot() {
        var e = engine(100, 20, 1);
        e.observe("a", 1, meridian(0));
        assertThrows(IllegalStateException.class, () -> e.observe("b", 1, meridian(0)));
        e.forget("a");
        assertEquals(new GeofenceEngine.Result(true, true, false, 1), e.observe("b", 1, meridian(0)));
    }

    @Test
    void forgetClearsSequenceHistory() {
        var e = engine(100, 20, 10);
        e.observe("a", 5, meridian(5000)); // outside, seq 5
        e.forget("a");
        // after forget the object is new again: old seq 1 is accepted, not stale
        assertEquals(new GeofenceEngine.Result(false, false, false, 1), e.observe("a", 1, meridian(5000)));
    }

    @Test
    void forgetUnknownIsNoOp() {
        var e = engine(100, 20, 10);
        assertDoesNotThrow(() -> e.forget("ghost"));
    }

    // ---------- errors ----------

    @Test
    void negativeSequenceThrows() {
        var e = engine(100, 20, 10);
        assertThrows(IllegalArgumentException.class, () -> e.observe("a", -1, meridian(0)));
        e.observe("a", 1, meridian(0));
        // negative is rejected even for a known id (before any staleness check)
        assertThrows(IllegalArgumentException.class, () -> e.observe("a", -1, meridian(0)));
    }

    @Test
    void nullIdThrows() {
        var e = engine(100, 20, 10);
        assertThrows(NullPointerException.class, () -> e.observe(null, 1, meridian(0)));
    }

    @Test
    void invalidCenterRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new GeofenceEngine(new NearbyIndex.Point(91, 0), 100, 20, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new GeofenceEngine(new NearbyIndex.Point(0, 181), 100, 20, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new GeofenceEngine(new NearbyIndex.Point(Double.NaN, 0), 100, 20, 1));
        assertThrows(NullPointerException.class,
                () -> new GeofenceEngine(null, 100, 20, 1));
    }

    @Test
    void invalidRadiusOrMarginRejected() {
        assertThrows(IllegalArgumentException.class, () -> engine(-1, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> engine(100, -0.1, 1));
        assertThrows(IllegalArgumentException.class, () -> engine(Double.NaN, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> engine(100, Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> engine(Double.POSITIVE_INFINITY, 20, 1));
        assertThrows(IllegalArgumentException.class, () -> engine(100, Double.POSITIVE_INFINITY, 1));
    }

    @Test
    void nonPositiveLimitRejected() {
        assertThrows(IllegalArgumentException.class, () -> engine(100, 20, 0));
        assertThrows(IllegalArgumentException.class, () -> engine(100, 20, -1));
    }

    // ---------- concurrency: stale data cannot reverse a newer state ----------

    @Test
    void concurrentOldObservationCannotReverseNewState() throws Exception {
        var e = engine(100, 20, 10);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var newer = pool.submit(() -> {
                start.await();
                return e.observe("a", 2, meridian(10)); // inside, seq 2
            });
            var older = pool.submit(() -> {
                start.await();
                return e.observe("a", 1, meridian(5000)); // far outside, seq 1
            });
            start.countDown();
            assertTrue(newer.get(5, TimeUnit.SECONDS).inside());
            assertFalse(older.get(5, TimeUnit.SECONDS).changed()); // older never transitions
            // final state must be the seq-2 one: a fresh in-band observation reports no change
            var probe = e.observe("a", 3, meridian(110));
            assertEquals(new GeofenceEngine.Result(true, false, false, 3), probe);
        } finally {
            pool.shutdownNow();
        }
    }
}