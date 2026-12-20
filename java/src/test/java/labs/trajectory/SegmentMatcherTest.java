package labs.trajectory;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class SegmentMatcherTest {

  static SegmentMatcher.XY xy(double x, double y) {
    return new SegmentMatcher.XY(x, y);
  }

  static SegmentMatcher.Road road(String id, double ax, double ay, double bx, double by) {
    return new SegmentMatcher.Road(id, xy(ax, ay), xy(bx, by));
  }

  // --- project: interior perpendicular projection (worked example) ---

  @Test
  void projectInteriorPoint() {
    assertEquals(xy(30, 0), SegmentMatcher.project(xy(30, 5), xy(0, 0), xy(100, 0)));
  }

  @Test
  void projectOntoPointOnSegment() {
    // p lies exactly on ab: projection is p itself.
    assertEquals(xy(1, 1), SegmentMatcher.project(xy(1, 1), xy(0, 0), xy(2, 2)));
  }

  // --- project: clamping to endpoints ---

  @Test
  void projectClampsBeforeStart() {
    assertEquals(xy(0, 0), SegmentMatcher.project(xy(-10, 5), xy(0, 0), xy(100, 0)));
  }

  @Test
  void projectClampsPastEnd() {
    assertEquals(xy(100, 0), SegmentMatcher.project(xy(150, 5), xy(0, 0), xy(100, 0)));
  }

  @Test
  void projectClampsDiagonalBeforeStart() {
    // t would be negative; clamp to a.
    assertEquals(xy(2, 2), SegmentMatcher.project(xy(-1, -1), xy(2, 2), xy(4, 4)));
  }

  @Test
  void projectClampsDiagonalPastEnd() {
    // t would exceed 1; clamp to b.
    assertEquals(xy(4, 4), SegmentMatcher.project(xy(5, 5), xy(2, 2), xy(4, 4)));
  }

  @Test
  void projectZeroLengthRoadProjectsToA() {
    assertEquals(xy(7, 9), SegmentMatcher.project(xy(100, 100), xy(7, 9), xy(7, 9)));
  }

  // --- project: coordinate validation ---

  @Test
  void projectRejectsNonFiniteCoordinates() {
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(Double.NaN, 0), xy(0, 0), xy(10, 0)));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(0, Double.POSITIVE_INFINITY), xy(0, 0), xy(10, 0)));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(1, 1), xy(Double.NaN, 0), xy(10, 0)));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(1, 1), xy(0, 0), xy(10, Double.NEGATIVE_INFINITY)));
  }

  @Test
  void projectRejectsCoordinatesBeyondOneMillion() {
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(1_000_000.5, 0), xy(0, 0), xy(10, 0)));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(0, -1_000_000.5), xy(0, 0), xy(10, 0)));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.project(xy(1, 1), xy(1_000_000.5, 0), xy(10, 0)));
  }

  @Test
  void projectAcceptsCoordinateExactlyOneMillion() {
    // Boundary: |coordinate| == 1e6 is valid (only strictly greater is rejected).
    assertEquals(xy(500_000, 0),
        SegmentMatcher.project(xy(500_000, 0), xy(0, 0), xy(1_000_000, 0)));
    assertEquals(xy(1_000_000, 0),
        SegmentMatcher.project(xy(1_000_000, 0), xy(0, 0), xy(1_000_000, 0)));
  }

  // --- nearest: selection and match fields ---

  @Test
  void nearestWorkedExample() {
    // Road r1 from (0,0) to (100,0); p = (30,5) -> projection (30,0), distance 5.
    var m = SegmentMatcher.nearest(xy(30, 5), List.of(road("r1", 0, 0, 100, 0)), 1);
    assertEquals("r1", m.id());
    assertEquals(xy(30, 0), m.position());
    assertEquals(5.0, m.distance(), 1e-9);
    assertFalse(m.ambiguous());
  }

  @Test
  void nearestPicksSmallestDistance() {
    var roads = List.of(
        road("far", 0, 10, 100, 10), // distance 9 from (5,1)
        road("near", 0, 0, 100, 0)); // distance 1 from (5,1)
    var m = SegmentMatcher.nearest(xy(5, 1), roads, 0.5);
    assertEquals("near", m.id());
    assertEquals(1.0, m.distance(), 1e-9);
    assertEquals(xy(5, 0), m.position());
  }

  // --- nearest: ambiguity, both sides of the tolerance boundary ---

  @Test
  void nearestAmbiguousWhenRunnerUpWithinTolerance() {
    var roads = List.of(
        road("a", 0, 0, 10, 0),     // distance 1.0
        road("b", 0, 2.5, 10, 2.5)); // distance 1.5 -> gap 0.5
    assertTrue(SegmentMatcher.nearest(xy(5, 1), roads, 0.5).ambiguous());
    assertTrue(SegmentMatcher.nearest(xy(5, 1), roads, 0.9).ambiguous());
    assertFalse(SegmentMatcher.nearest(xy(5, 1), roads, 0.4).ambiguous());
  }

  @Test
  void nearestAmbiguityBoundaryInclusive() {
    // Gap exactly equal to tolerance counts as ambiguous (within).
    var roads = List.of(road("a", 0, 0, 10, 0), road("b", 0, 2.5, 10, 2.5));
    assertTrue(SegmentMatcher.nearest(xy(5, 1), roads, 0.5).ambiguous());
    // Just above the boundary is not ambiguous.
    assertFalse(SegmentMatcher.nearest(xy(5, 1), roads, 0.5 - 1e-9).ambiguous());
  }

  @Test
  void nearestTieBrokenByIdAndFlaggedAmbiguous() {
    // Checklist variation: two parallel roads equidistant from one point.
    var m = SegmentMatcher.nearest(xy(5, 1),
        List.of(road("b", 0, 2, 10, 2), road("a", 0, 0, 10, 0)), 0.01);
    assertEquals("a", m.id()); // deterministic id tie-break regardless of list order
    assertTrue(m.ambiguous());
    var reversed = SegmentMatcher.nearest(xy(5, 1),
        List.of(road("a", 0, 0, 10, 0), road("b", 0, 2, 10, 2)), 0.01);
    assertEquals("a", reversed.id());
    assertEquals(m, reversed);
  }

  @Test
  void nearestZeroToleranceOnlyExactTiesAreAmbiguous() {
    var roads = List.of(road("a", 0, 0, 10, 0), road("b", 0, 2.5, 10, 2.5));
    assertFalse(SegmentMatcher.nearest(xy(5, 1), roads, 0).ambiguous());
    var tie = List.of(road("z", 0, 2, 10, 2), road("y", 0, 0, 10, 0));
    assertTrue(SegmentMatcher.nearest(xy(5, 1), tie, 0).ambiguous());
  }

  @Test
  void nearestSingleRoadIsNeverAmbiguous() {
    var m = SegmentMatcher.nearest(xy(5, 1), List.of(road("only", 0, 0, 10, 0)), Double.MAX_VALUE);
    assertEquals("only", m.id());
    assertFalse(m.ambiguous());
  }

  // --- nearest: error cases ---

  @Test
  void nearestRejectsEmptyRoadList() {
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), List.of(), 1));
  }

  @Test
  void nearestRejectsDuplicateRoadIds() {
    assertThrows(IllegalArgumentException.class, () -> SegmentMatcher.nearest(
        xy(5, 1), List.of(road("a", 0, 0, 10, 0), road("a", 0, 5, 10, 5)), 1));
  }

  @Test
  void nearestRejectsInvalidTolerance() {
    var roads = List.of(road("a", 0, 0, 10, 0));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), roads, -0.01));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), roads, Double.NaN));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), roads, Double.POSITIVE_INFINITY));
  }

  @Test
  void nearestRejectsInvalidRoadCoordinates() {
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), List.of(road("a", Double.NaN, 0, 10, 0)), 1));
    assertThrows(IllegalArgumentException.class,
        () -> SegmentMatcher.nearest(xy(0, 0), List.of(road("a", 0, 0, 1e7, 0)), 1));
  }
}