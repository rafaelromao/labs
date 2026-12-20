package labs.nearby;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Contract tests for L19 nearby-object search: haversine distance (given helper), insert/move via
 * put, delete, conservative latitude-band radius queries (inclusive of the radius, sorted by
 * distance then id), nearest-K with the same ordering, argument validation, antimeridian safety
 * and thread safety.
 */
@Timeout(5)
class NearbyIndexTest {

  private static NearbyIndex.Point P(double lat, double lon) {
    return new NearbyIndex.Point(lat, lon);
  }

  private static final Comparator<NearbyIndex.Hit> ORDER =
      Comparator.comparingDouble(NearbyIndex.Hit::distanceMeters)
          .thenComparing(NearbyIndex.Hit::id);

  // ------------------------------------------------------------------
  // Given helper: haversine. Pure given constants; passes against the stub.
  // ------------------------------------------------------------------

  @Test
  void haversineHelperIsTheGivenSphericalModel() {
    // Same point: exactly zero.
    assertEquals(0.0, NearbyIndex.distance(P(12.3, -45.6), P(12.3, -45.6)), 0.0);
    // Antipodal points: half a great circle, pi * R.
    assertEquals(
        Math.PI * NearbyIndex.EARTH_RADIUS_METERS,
        NearbyIndex.distance(P(0, 0), P(0, 180)),
        0.01);
    // Worked example: (0,0) to (0,0.01) is about 1112 m along the equator.
    double d = NearbyIndex.distance(P(0, 0), P(0, 0.01));
    assertTrue(d > 1111.0 && d < 1113.0, "expected ~1112 m, got " + d);
    // One degree of latitude along a meridian: pi/180 * R, within 1%.
    assertEquals(
        Math.toRadians(1.0) * NearbyIndex.EARTH_RADIUS_METERS,
        NearbyIndex.distance(P(10, 0), P(11, 0)),
        Math.toRadians(1.0) * NearbyIndex.EARTH_RADIUS_METERS * 0.01);
    // Invalid coordinates are rejected by the given validator.
    assertThrows(IllegalArgumentException.class, () -> NearbyIndex.distance(P(91, 0), P(0, 0)));
    assertThrows(IllegalArgumentException.class, () -> NearbyIndex.distance(P(0, 0), P(0, 181)));
    assertThrows(IllegalArgumentException.class, () -> NearbyIndex.distance(P(0, 0), P(91, 0)));
    assertThrows(
        IllegalArgumentException.class, () -> NearbyIndex.distance(P(0, 0), P(Double.NaN, 0)));
  }

  // ------------------------------------------------------------------
  // Worked example: insert, radius, nearest, move.
  // ------------------------------------------------------------------

  @Test
  void workedExampleFromThePage() {
    var index = new NearbyIndex();
    index.put("d1", P(0, 0));
    index.put("d2", P(0, 0.01));
    index.put("d3", P(1, 0));

    // radius((0,0), 2000) -> [d1 at 0 m, d2 at ~1112 m], sorted by distance.
    var hits = index.radius(P(0, 0), 2000);
    assertEquals(2, hits.size());
    assertEquals("d1", hits.get(0).id());
    assertEquals(0.0, hits.get(0).distanceMeters(), 1e-9);
    assertEquals("d2", hits.get(1).id());
    assertTrue(hits.get(1).distanceMeters() > 1111.0 && hits.get(1).distanceMeters() < 1113.0,
        "expected ~1112 m, got " + hits.get(1).distanceMeters());

    // nearest((0,0), 1) -> [d1].
    var nearest = index.nearest(P(0, 0), 1);
    assertEquals(1, nearest.size());
    assertEquals("d1", nearest.get(0).id());
    assertEquals(0.0, nearest.get(0).distanceMeters(), 1e-9);

    // d3 is ~111 km away: excluded from the 2 km radius, included at 120 km.
    index.put("d4", P(0, 2.0)); // ~222 km
    assertEquals(2, index.radius(P(0, 0), 2000).size());
    assertEquals(3, index.radius(P(0, 0), 120000).size());

    // put(d2, (5,5)) moves it out of range; radius -> [d1] only.
    index.put("d2", P(5, 5));
    var after = index.radius(P(0, 0), 2000);
    assertEquals(1, after.size());
    assertEquals("d1", after.get(0).id());
  }

  @Test
  void putOnExistingIdMovesItAndAppearsOnce() {
    var index = new NearbyIndex();
    index.put("m", P(0, 0));
    index.put("m", P(10, 10)); // move
    var hits = index.radius(P(0, 0), 2e7); // whole planet
    assertEquals(1, hits.size(), "moved point must appear exactly once");
    assertEquals("m", hits.get(0).id());
    double expected = NearbyIndex.distance(P(0, 0), P(10, 10));
    assertEquals(expected, hits.get(0).distanceMeters(), 0.0);
    // The old position no longer holds the point.
    assertTrue(index.radius(P(0, 0), 1000).isEmpty());
  }

  // ------------------------------------------------------------------
  // delete
  // ------------------------------------------------------------------

  @Test
  void deleteRemovesAndReportsPresence() {
    var index = new NearbyIndex();
    assertFalse(index.delete("ghost"), "delete of absent id returns false");
    index.put("a", P(1, 2));
    assertTrue(index.delete("a"), "delete of present id returns true");
    assertFalse(index.delete("a"), "repeated delete returns false");
    assertTrue(index.radius(P(0, 0), 2e7).isEmpty());

    // Delete a moved point: the move must not resurrect it.
    index.put("b", P(5, 5));
    index.put("b", P(-5, -5));
    assertTrue(index.delete("b"));
    assertFalse(index.delete("b"));
    assertTrue(index.radius(P(0, 0), 2e7).isEmpty());
  }

  // ------------------------------------------------------------------
  // radius: inclusive boundary, ordering, zero radius, ties.
  // ------------------------------------------------------------------

  @Test
  void radiusBoundaryIsInclusiveExactlyAtMeters() {
    var index = new NearbyIndex();
    var center = P(0, 0);
    var p = P(0.001, 0); // ~111 m away
    double d = NearbyIndex.distance(center, p);
    assertTrue(d > 100 && d < 120);

    index.put("in", p);
    assertEquals(List.of(new NearbyIndex.Hit("in", d)), index.radius(center, d),
        "exactly-at-radius must be included (distance <= meters)");
    assertTrue(index.radius(center, Math.nextDown(d)).isEmpty(),
        "one ulp below the distance must exclude");
    assertEquals(1, index.radius(center, Math.nextUp(d)).size(),
        "one ulp above the distance must include");
  }

  @Test
  void radiusZeroRadiusAndTiesSortByDistanceThenId() {
    var index = new NearbyIndex();
    var center = P(45, -73);
    index.put("twin", center); // distance 0
    index.put("same", center); // distance 0
    var hits = index.radius(center, 0);
    assertEquals(2, hits.size(), "zero radius still includes coincident points");
    assertEquals("same", hits.get(0).id()); // tie broken by id
    assertEquals("twin", hits.get(1).id());
    assertEquals(0.0, hits.get(0).distanceMeters(), 0.0);

    // Ordering: nearer first, equal distances by id.
    index.put("far", P(45.01, -73));
    index.put("mid", P(45.005, -73));
    var all = index.radius(center, 2000);
    assertEquals(List.of("same", "twin", "mid", "far"),
        all.stream().map(NearbyIndex.Hit::id).toList());
  }

  // ------------------------------------------------------------------
  // nearest-K
  // ------------------------------------------------------------------

  @Test
  void nearestKSelectsClosestWithSameOrdering() {
    var index = new NearbyIndex();
    var center = P(0, 0);
    index.put("near", P(0.001, 0)); // ~111 m
    index.put("mid", P(0.01, 0)); // ~1112 m
    index.put("far", P(1, 0)); // ~111 km
    index.put("coincident", center); // 0 m

    assertEquals(List.of("coincident"), index.nearest(center, 1).stream()
        .map(NearbyIndex.Hit::id).toList());
    assertEquals(
        List.of("coincident", "near", "mid"),
        index.nearest(center, 3).stream().map(NearbyIndex.Hit::id).toList());
    // k = 0: empty, not an error.
    assertTrue(index.nearest(center, 0).isEmpty());
    // k larger than the collection: all, in order.
    var all = index.nearest(center, 100);
    assertEquals(4, all.size());
    assertEquals(List.of("coincident", "near", "mid", "far"),
        all.stream().map(NearbyIndex.Hit::id).toList());
    // Distances reported are the haversine distances.
    assertEquals(
        NearbyIndex.distance(center, P(0.001, 0)),
        index.nearest(center, 2).get(1).distanceMeters(),
        0.0);
  }

  @Test
  void nearestTiesBreakById() {
    var index = new NearbyIndex();
    var center = P(10, 10);
    index.put("b", P(10, 10.1)); // same |lon diff| as "a" -> identical distance
    index.put("a", P(10, 9.9));
    var hits = index.nearest(center, 2);
    assertEquals(2, hits.size());
    assertEquals("a", hits.get(0).id());
    assertEquals("b", hits.get(1).id());
    assertEquals(hits.get(0).distanceMeters(), hits.get(1).distanceMeters(), 0.0);
  }

  // ------------------------------------------------------------------
  // Argument validation
  // ------------------------------------------------------------------

  @Test
  void invalidCoordinatesAreRejected() {
    var index = new NearbyIndex();
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(91, 0)));
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(-91, 0)));
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(0, 181)));
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(0, -181)));
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(Double.NaN, 0)));
    assertThrows(IllegalArgumentException.class, () -> index.put("a", P(0, Double.POSITIVE_INFINITY)));
    // Boundaries themselves are valid.
    index.put("edge", P(90, 180));
    index.put("edge2", P(-90, -180));
    assertEquals(2, index.radius(P(0, 0), 2e7).size());
    assertTrue(index.delete("edge"));
    assertTrue(index.delete("edge2"));
  }

  @Test
  void invalidRadiusAndKAreRejected() {
    var index = new NearbyIndex();
    var center = P(0, 0);
    assertThrows(IllegalArgumentException.class, () -> index.radius(center, -1));
    assertThrows(IllegalArgumentException.class, () -> index.radius(center, Double.NaN));
    assertThrows(IllegalArgumentException.class, () -> index.radius(center, Double.NEGATIVE_INFINITY));
    assertThrows(IllegalArgumentException.class, () -> index.radius(center, Double.POSITIVE_INFINITY));
    assertThrows(IllegalArgumentException.class, () -> index.radius(P(91, 0), 100));
    assertThrows(IllegalArgumentException.class, () -> index.nearest(center, -1));
    assertThrows(IllegalArgumentException.class, () -> index.nearest(P(0, 181), 1));
    // Zero radius is valid.
    assertTrue(index.radius(center, 0).isEmpty());
  }

  // ------------------------------------------------------------------
  // Antimeridian and band filtering
  // ------------------------------------------------------------------

  @Test
  void antimeridianMovementAndTies() {
    var index = new NearbyIndex();
    index.put("east", new NearbyIndex.Point(0, 179.9));
    index.put("west", new NearbyIndex.Point(0, -179.9));
    index.put("far", new NearbyIndex.Point(0, 0));
    var center = new NearbyIndex.Point(0, 180);
    assertEquals(2, index.radius(center, 12000).size());
    index.put("far", center);
    assertEquals("far", index.nearest(center, 1).getFirst().id());
    assertTrue(index.delete("far"));
    assertFalse(index.delete("far"));
    index.put("a", center);
    index.put("b", center);
    assertEquals("a", index.radius(center, 0).getFirst().id());
  }

  @Test
  void antimeridianQueryFromSeamFindsBothSidesInIdOrder() {
    var index = new NearbyIndex();
    var center = P(0, 180);
    index.put("e", P(0, 179.9)); // 0.1 deg east of the seam
    index.put("w", P(0, -179.9)); // 0.1 deg west of the seam
    double d = NearbyIndex.distance(center, P(0, 179.9));
    assertEquals(d, NearbyIndex.distance(center, P(0, -179.9)), 1e-6);
    var hits = index.radius(center, d + 1);
    assertEquals(2, hits.size());
    assertEquals("e", hits.get(0).id()); // equal distances -> id order
    assertEquals("w", hits.get(1).id());
    // A point 350 degrees of longitude away (i.e. 10 degrees the other way) is excluded.
    index.put("other", P(0, 170));
    assertEquals(2, index.radius(center, d + 1).size());
  }

  @Test
  void latitudeBandFilteringKeepsNearbyBandsAndDropsFarOnes() {
    var index = new NearbyIndex();
    var center = P(0, 0);
    index.put("band0", P(0.5, 0)); // ~55.6 km, band 0
    index.put("band1", P(1.0, 0)); // ~111.2 km, band 1
    index.put("band2", P(1.5, 0)); // ~166.8 km, band 1
    index.put("farBand", P(3.0, 0)); // ~333.6 km, band 3

    var within100km = index.radius(center, 100000);
    assertEquals(1, within100km.size(), "only the ~55.6 km point is within 100 km");
    assertEquals("band0", within100km.get(0).id());

    var within200km = index.radius(center, 200000);
    assertEquals(3, within200km.size(), "band 0 and both band 1 points are within 200 km");
    assertEquals(List.of("band0", "band1", "band2"),
        within200km.stream().map(NearbyIndex.Hit::id).toList());

    var all = index.radius(center, 400000);
    assertEquals(4, all.size());
    assertEquals(List.of("band0", "band1", "band2", "farBand"),
        all.stream().map(NearbyIndex.Hit::id).toList());
  }

  // ------------------------------------------------------------------
  // Randomized completeness vs an independent exhaustive model.
  // ------------------------------------------------------------------

  @Test
  void indexedMovesMatchExhaustiveModel() {
    var r = new Random(37);
    var index = new NearbyIndex();
    var model = new java.util.HashMap<String, NearbyIndex.Point>();
    for (int n = 0; n < 1000; n++) {
      String id = "" + r.nextInt(100);
      var p = new NearbyIndex.Point(r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
      if (n % 7 == 0) {
        index.delete(id);
        model.remove(id);
      } else {
        index.put(id, p);
        model.put(id, p);
      }
      var center = new NearbyIndex.Point(r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
      double radius = r.nextDouble() * 2e7;
      var expected = new ArrayList<NearbyIndex.Hit>();
      model.forEach(
          (key, point) -> {
            double d = NearbyIndex.distance(center, point);
            if (d <= radius) expected.add(new NearbyIndex.Hit(key, d));
          });
      expected.sort(ORDER);
      assertEquals(expected, index.radius(center, radius));
    }
  }

  @Test
  void randomizedNearestMatchesExhaustiveModel() {
    var r = new Random(19);
    var index = new NearbyIndex();
    var model = new java.util.HashMap<String, NearbyIndex.Point>();
    for (int n = 0; n < 200; n++) {
      String id = "p" + r.nextInt(30);
      if (n % 5 == 0) {
        index.delete(id);
        model.remove(id);
      } else {
        var p = new NearbyIndex.Point(r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
        index.put(id, p);
        model.put(id, p);
      }
      var center = new NearbyIndex.Point(r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
      var expected = new ArrayList<NearbyIndex.Hit>();
      model.forEach(
          (key, point) ->
              expected.add(new NearbyIndex.Hit(key, NearbyIndex.distance(center, point))));
      expected.sort(ORDER);
      int k = r.nextInt(20);
      var actual = index.nearest(center, k);
      assertEquals(Math.min(k, expected.size()), actual.size());
      assertEquals(expected.subList(0, Math.min(k, expected.size())), actual);
    }
  }

  // ------------------------------------------------------------------
  // Thread safety: concurrent writers and a reader observe one state.
  // ------------------------------------------------------------------

  @Test
  void concurrentWritersAndReadersStayConsistent() throws Exception {
    var index = new NearbyIndex();
    var writers = Executors.newFixedThreadPool(4);
    var readerPool = Executors.newSingleThreadExecutor();
    var lastSeen = new ConcurrentHashMap<String, NearbyIndex.Point>();
    try {
      var jobs = new ArrayList<java.util.concurrent.Future<?>>();
      for (int t = 0; t < 4; t++) {
        int seed = t;
        jobs.add(
            writers.submit(
                () -> {
                  var r = new Random(seed);
                  for (int i = 0; i < 500; i++) {
                    String id = "t" + seed + "x" + i;
                    var p =
                        new NearbyIndex.Point(
                            r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
                    index.put(id, p);
                    lastSeen.put(id, p);
                    if (i % 11 == 0) {
                      index.delete(id);
                      lastSeen.remove(id);
                    }
                  }
                }));
      }
      // A concurrent reader validates invariants while writers run.
      var reader =
          readerPool.submit(
              () -> {
                var r = new Random(99);
                for (int i = 0; i < 400; i++) {
                  var center =
                      new NearbyIndex.Point(
                          r.nextDouble() * 180 - 90, r.nextDouble() * 360 - 180);
                  var hits = index.radius(center, 5e6);
                  NearbyIndex.Hit prev = null;
                  for (var hit : hits) {
                    assertTrue(hit.distanceMeters() <= 5e6, "radius leaked a far point");
                    if (prev != null) {
                      assertTrue(
                          ORDER.compare(prev, hit) <= 0, "results not sorted by distance then id");
                    }
                    prev = hit;
                  }
                }
              });
      for (var job : jobs) job.get(4, TimeUnit.SECONDS);
      reader.get(2, TimeUnit.SECONDS);
    } finally {
      writers.shutdownNow();
      readerPool.shutdownNow();
      assertTrue(writers.awaitTermination(1, TimeUnit.SECONDS));
      assertTrue(readerPool.awaitTermination(1, TimeUnit.SECONDS));
    }
    // Final state matches the recorded model exactly.
    var expected = new ArrayList<NearbyIndex.Hit>();
    var center = P(0, 0);
    lastSeen.forEach(
        (id, p) -> expected.add(new NearbyIndex.Hit(id, NearbyIndex.distance(center, p))));
    expected.sort(ORDER);
    assertEquals(expected, index.radius(center, 2e7));
  }
}