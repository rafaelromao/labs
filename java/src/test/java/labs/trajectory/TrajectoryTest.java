package labs.trajectory;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import labs.nearby.NearbyIndex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class TrajectoryTest {

  static Trajectory.Observation obs(long millis, double lat, double lon) {
    return new Trajectory.Observation(millis, new NearbyIndex.Point(lat, lon));
  }

  // --- worked example from the contract page ---

  @Test
  void workedExampleOrderedInsertReplacementEvictionAndJump() {
    var t = new Trajectory(3);
    t.put(obs(0, 0, 0));
    t.put(obs(10000, 0, 0.001));
    t.put(obs(5000, 0, 0.0005)); // late arrival, sorted into place

    var segments = t.segments(50);
    assertEquals(2, segments.size());
    assertEquals(0, segments.get(0).fromMillis());
    assertEquals(5000, segments.get(0).toMillis());
    assertEquals(55.59754011676646, segments.get(0).meters(), 1e-6);
    assertEquals(11.119508023353292, segments.get(0).speedMetersPerSecond(), 1e-6);
    assertFalse(segments.get(0).implausible());
    assertEquals(5000, segments.get(1).fromMillis());
    assertEquals(10000, segments.get(1).toMillis());
    assertEquals(55.59754011676646, segments.get(1).meters(), 1e-6);
    assertEquals(11.119508023353292, segments.get(1).speedMetersPerSecond(), 1e-6);
    assertFalse(segments.get(1).implausible());

    t.put(obs(12000, 0.03, 0.001)); // exceeds capacity: the 0 ms point is dropped

    segments = t.segments(50);
    assertEquals(2, segments.size()); // 5000->10000 retained, 0 dropped
    assertEquals(5000, segments.get(0).fromMillis());
    assertEquals(10000, segments.get(0).toMillis());
    assertEquals(55.59754011676646, segments.get(0).meters(), 1e-6);
    assertFalse(segments.get(0).implausible());
    assertEquals(10000, segments.get(1).fromMillis());
    assertEquals(12000, segments.get(1).toMillis());
    assertEquals(3335.852407005987, segments.get(1).meters(), 1e-4);
    assertEquals(1667.9262035029935, segments.get(1).speedMetersPerSecond(), 1e-4);
    assertTrue(segments.get(1).implausible());
  }

  // --- constructor ---

  @Test
  void constructorRejectsNonPositiveCapacity() {
    assertThrows(IllegalArgumentException.class, () -> new Trajectory(0));
    assertThrows(IllegalArgumentException.class, () -> new Trajectory(-1));
    assertThrows(IllegalArgumentException.class, () -> new Trajectory(Integer.MIN_VALUE));
    assertDoesNotThrow(() -> new Trajectory(1));
  }

  // --- put validation ---

  @Test
  void putRejectsNegativeMillis() {
    var t = new Trajectory(3);
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(-1, 0, 0)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(Long.MIN_VALUE, 0, 0)));
    // Rejected puts leave the trajectory usable and empty.
    assertEquals(List.of(), t.segments(1000));
  }

  @Test
  void putRejectsInvalidCoordinates() {
    var t = new Trajectory(3);
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, 91, 0)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, -91, 0)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, 0, 181)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, 0, -181)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, Double.NaN, 0)));
    assertThrows(IllegalArgumentException.class, () -> t.put(obs(0, 0, Double.POSITIVE_INFINITY)));
  }

  @Test
  void putRejectsNullObservation() {
    var t = new Trajectory(3);
    assertThrows(NullPointerException.class, () -> t.put(null));
  }

  // --- ordering and replacement ---

  @Test
  void outOfOrderInsertsAreSortedByTime() {
    var t = new Trajectory(10);
    t.put(obs(2000, 0, 0.002));
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0.001));
    var segments = t.segments(1000);
    assertEquals(2, segments.size());
    assertEquals(0, segments.get(0).fromMillis());
    assertEquals(1000, segments.get(0).toMillis());
    assertEquals(1000, segments.get(1).fromMillis());
    assertEquals(2000, segments.get(1).toMillis());
  }

  @Test
  void duplicateTimestampReplacesAndRecomputesNeighbors() {
    var t = new Trajectory(10);
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0));
    t.put(obs(2000, 0, 0.001));
    var before = t.segments(1000);
    assertEquals(0.0, before.get(0).speedMetersPerSecond(), 1e-9); // stationary
    assertFalse(before.get(0).implausible());
    assertEquals(NearbyIndex.distance(
            new NearbyIndex.Point(0, 0), new NearbyIndex.Point(0, 0.001)) / 1.0,
        before.get(1).speedMetersPerSecond(), 1e-6);

    t.put(obs(1000, 0, 0.0005)); // replacement, not a second observation
    var after = t.segments(1000);
    assertEquals(2, after.size());
    assertEquals(0, after.get(0).fromMillis());
    assertEquals(1000, after.get(0).toMillis());
    assertEquals(NearbyIndex.distance(
            new NearbyIndex.Point(0, 0), new NearbyIndex.Point(0, 0.0005)) / 1.0,
        after.get(0).speedMetersPerSecond(), 1e-6);
    assertEquals(NearbyIndex.distance(
            new NearbyIndex.Point(0, 0.0005), new NearbyIndex.Point(0, 0.001)) / 1.0,
        after.get(1).speedMetersPerSecond(), 1e-6);
  }

  // --- retention ---

  @Test
  void oldestDistinctTimestampIsDroppedBeyondCapacity() {
    var t = new Trajectory(3);
    t.put(obs(1000, 0, 0));
    t.put(obs(2000, 0, 0));
    t.put(obs(3000, 0, 0));
    t.put(obs(4000, 0, 0)); // evicts 1000
    var segments = t.segments(1000);
    assertEquals(2, segments.size());
    assertEquals(2000, segments.get(0).fromMillis());
    assertEquals(4000, segments.get(1).toMillis());
  }

  @Test
  void lateOldPointDoesNotDisplaceRetainedSuffix() {
    var t = new Trajectory(3);
    t.put(obs(1000, 0, 0));
    t.put(obs(2000, 0, 0.001));
    t.put(obs(3000, 0, 0.002));
    t.put(obs(0, 0, 1)); // very late old point: dropped immediately, suffix unchanged
    var segments = t.segments(1000);
    assertEquals(2, segments.size());
    assertEquals(1000, segments.get(0).fromMillis());
    assertEquals(3000, segments.get(1).toMillis());
    // A duplicate of a retained timestamp still replaces.
    t.put(obs(2000, 0, 0.001));
    assertEquals(2, t.segments(1000).size());
  }

  @Test
  void capacityOneKeepsOnlyNewest() {
    var t = new Trajectory(1);
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0.001));
    assertEquals(List.of(), t.segments(1000));
    t.put(obs(2000, 0, 0.002));
    assertEquals(List.of(), t.segments(1000)); // still a single retained point
  }

  // --- segments: boundaries and errors ---

  @Test
  void emptyAndSinglePointTrajectoriesHaveNoSegments() {
    assertEquals(List.of(), new Trajectory(3).segments(1));
    var t = new Trajectory(3);
    t.put(obs(500, 0, 0));
    assertEquals(List.of(), t.segments(1));
  }

  @Test
  void segmentsRejectsInvalidThreshold() {
    var t = new Trajectory(3);
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0.001));
    assertThrows(IllegalArgumentException.class, () -> t.segments(0));
    assertThrows(IllegalArgumentException.class, () -> t.segments(-1));
    assertThrows(IllegalArgumentException.class, () -> t.segments(Double.NaN));
    assertThrows(IllegalArgumentException.class, () -> t.segments(Double.POSITIVE_INFINITY));
    assertThrows(IllegalArgumentException.class, () -> t.segments(Double.NEGATIVE_INFINITY));
    assertDoesNotThrow(() -> t.segments(100));
  }

  @Test
  void implausibleFlagIsStrictlyGreaterThanThreshold() {
    var t = new Trajectory(3);
    double meters =
        NearbyIndex.distance(new NearbyIndex.Point(0, 0), new NearbyIndex.Point(0, 0.001));
    double speed = meters / 1.0; // 1000 ms apart
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0.001));

    assertFalse(t.segments(speed).getFirst().implausible()); // equal: not implausible
    assertFalse(t.segments(speed + 1e-9).getFirst().implausible());
    assertTrue(t.segments(speed - 1e-9).getFirst().implausible());
    assertTrue(t.segments(0.0001).getFirst().implausible());
  }

  @Test
  void stationarySegmentHasZeroSpeedAndStaysPlausible() {
    var t = new Trajectory(3);
    t.put(obs(0, 0, 0));
    t.put(obs(5000, 0, 0));
    var s = t.segments(1).getFirst();
    assertEquals(0, s.fromMillis());
    assertEquals(5000, s.toMillis());
    assertEquals(0.0, s.meters(), 1e-12);
    assertEquals(0.0, s.speedMetersPerSecond(), 1e-12);
    assertFalse(s.implausible());
  }

  @Test
  void segmentsIsRepeatableAndDoesNotConsumeHistory() {
    var t = new Trajectory(3);
    t.put(obs(0, 0, 0));
    t.put(obs(1000, 0, 0.001));
    var first = t.segments(1000);
    var second = t.segments(1000);
    assertEquals(first, second);
    assertEquals(1, first.size());
    // History is still complete afterwards.
    assertEquals(0, t.segments(1000).getFirst().fromMillis());
  }
}