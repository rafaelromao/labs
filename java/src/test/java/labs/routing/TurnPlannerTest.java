package labs.routing;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Contract: site/lab/l21-routing.html (Lab L21 extension); result nodes are road ids. */
@Timeout(5)
class TurnPlannerTest {

    private static TurnPlanner.Road road(String id, String from, String to, double cost) {
        return new TurnPlanner.Road(id, from, to, cost);
    }

    private static TurnPlanner.Turn turn(String in, String out) {
        return new TurnPlanner.Turn(in, out);
    }

    /** Signal check: nodes are road ids, consecutive roads connect, none blocked, costs agree. */
    private static void assertValidRoadRoute(List<TurnPlanner.Road> roads, Set<TurnPlanner.Turn> blocked,
            String start, String goal, RoutePlanner.Route route) {
        assertTrue(route.found());
        assertFalse(route.nodes().isEmpty());
        double sum = 0;
        TurnPlanner.Road prev = null;
        for (String id : route.nodes()) {
            TurnPlanner.Road r = roads.stream().filter(x -> x.id().equals(id)).findFirst()
                    .orElseThrow(() -> new AssertionError("node must be a road id: " + id));
            if (prev == null) {
                assertEquals(start, r.from(), "first road must start at the start junction");
            } else {
                assertEquals(prev.to(), r.from(), "roads must connect at their junctions");
                assertFalse(blocked.contains(turn(prev.id(), r.id())), "blocked turn must not be used");
                sum += prev.cost();
            }
            prev = r;
        }
        assertEquals(goal, prev.to(), "last road must end at the goal junction");
        sum += prev.cost();
        assertEquals(route.cost(), sum, 1e-9);
    }

    // Page example: roads AB, AC, BC, CD, BD; turn AB -> BC blocked.
    private static List<TurnPlanner.Road> pageRoads() {
        return List.of(
                road("AB", "A", "B", 1),
                road("AC", "A", "C", 4),
                road("BC", "B", "C", 1),
                road("CD", "C", "D", 1),
                road("BD", "B", "D", 5));
    }

    @Test
    void pageExampleBlockedTurn() {
        var roads = pageRoads();
        var blocked = Set.of(turn("AB", "BC"));
        var expected = new RoutePlanner.Route(List.of("AC", "CD"), 5, true);
        assertEquals(expected, TurnPlanner.find(roads, blocked, "A", "D"));
        assertValidRoadRoute(roads, blocked, "A", "D", expected);
    }

    @Test
    void pageExampleUnblockedTakesCheapest() {
        var roads = pageRoads();
        var expected = new RoutePlanner.Route(List.of("AB", "BC", "CD"), 3, true);
        assertEquals(expected, TurnPlanner.find(roads, Set.of(), "A", "D"));
        assertValidRoadRoute(roads, Set.of(), "A", "D", expected);
    }

    @Test
    void alternateArrival() {
        var roads = List.of(
                road("ab", "a", "b", 1),
                road("ac", "a", "c", 2),
                road("cb", "c", "b", 1),
                road("bd", "b", "d", 1));
        var blocked = Set.of(turn("ab", "bd"));
        var expected = new RoutePlanner.Route(List.of("ac", "cb", "bd"), 4, true);
        assertEquals(expected, TurnPlanner.find(roads, blocked, "a", "d"));
        assertValidRoadRoute(roads, blocked, "a", "d", expected);
    }

    @Test
    void blockedTurnIsHonoredNotJustCheapestArrival() {
        // Cheapest arrival at b is via ab (cost 1), but ab->bd is blocked;
        // the planner must reach b another way (or fail) rather than mark b visited.
        var roads = List.of(
                road("ab", "a", "b", 1),
                road("xb", "x", "b", 5),
                road("ax", "a", "x", 2),
                road("bd", "b", "d", 1));
        var blocked = Set.of(turn("ab", "bd"));
        var expected = new RoutePlanner.Route(List.of("ax", "xb", "bd"), 8, true);
        assertEquals(expected, TurnPlanner.find(roads, blocked, "a", "d"));
        assertValidRoadRoute(roads, blocked, "a", "d", expected);
    }

    @Test
    void unreachableGoal() {
        // Goal is a declared junction but no road chain reaches it from start.
        var roads = List.of(road("ab", "a", "b", 1), road("cd", "c", "d", 1));
        assertEquals(new RoutePlanner.Route(List.of(), 0, false),
                TurnPlanner.find(roads, Set.of(), "a", "d"));
    }

    @Test
    void startEqualsGoalNeedsNoRoads() {
        var roads = List.of(road("ab", "a", "b", 1));
        assertEquals(new RoutePlanner.Route(List.of(), 0, true),
                TurnPlanner.find(roads, Set.of(), "a", "a"));
    }

    @Test
    void zeroCostRoadIsAccepted() {
        var roads = List.of(road("ab", "a", "b", 0), road("bc", "b", "c", 0));
        var expected = new RoutePlanner.Route(List.of("ab", "bc"), 0, true);
        assertEquals(expected, TurnPlanner.find(roads, Set.of(), "a", "c"));
        assertValidRoadRoute(roads, Set.of(), "a", "c", expected);
    }

    @Test
    void duplicateRoadIdsRejected() {
        var roads = List.of(road("ab", "a", "b", 1), road("ab", "b", "c", 1));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(), "a", "c"));
    }

    @Test
    void invalidRoadCostsRejected() {
        for (double cost : new double[] {-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            var roads = List.of(road("ab", "a", "b", cost));
            assertThrows(IllegalArgumentException.class,
                    () -> TurnPlanner.find(roads, Set.of(), "a", "b"));
        }
    }

    @Test
    void blockedTurnNamingUnknownRoadRejected() {
        var roads = List.of(road("ab", "a", "b", 1), road("cd", "c", "d", 1));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(turn("ab", "ghost")), "a", "d"));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(turn("ghost", "cd")), "a", "d"));
    }

    @Test
    void blockedTurnUnconnectedRoadsRejected() {
        // Both roads exist, but ab.to (b) != cd.from (c).
        var roads = List.of(road("ab", "a", "b", 1), road("cd", "c", "d", 1));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(turn("ab", "cd")), "a", "d"));
    }

    @Test
    void unknownEndpointJunctionRejected() {
        var roads = List.of(road("ab", "a", "b", 1));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(), "ghost", "b"));
        assertThrows(IllegalArgumentException.class,
                () -> TurnPlanner.find(roads, Set.of(), "a", "ghost"));
    }
}