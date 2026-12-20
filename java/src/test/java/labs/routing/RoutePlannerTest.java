package labs.routing;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Contract: site/lab/l21-routing.html (Lab L21). */
@Timeout(5)
class RoutePlannerTest {

    private static RoutePlanner.Edge edge(String to, double cost) {
        return new RoutePlanner.Edge(to, cost);
    }

    /** Signal check: every reconstructed step is a real edge; costs sum to the reported cost. */
    private static void assertValidRoute(Map<String, List<RoutePlanner.Edge>> graph,
            String start, String goal, RoutePlanner.Route route) {
        assertTrue(route.found());
        assertEquals(start, route.nodes().get(0));
        assertEquals(goal, route.nodes().get(route.nodes().size() - 1));
        double sum = 0;
        for (int i = 0; i + 1 < route.nodes().size(); i++) {
            String from = route.nodes().get(i);
            String to = route.nodes().get(i + 1);
            double c = graph.get(from).stream()
                    .filter(e -> e.to().equals(to))
                    .mapToDouble(RoutePlanner.Edge::cost)
                    .min()
                    .orElseThrow(() -> new AssertionError("missing edge " + from + " -> " + to));
            sum += c;
        }
        assertEquals(route.cost(), sum, 1e-9);
    }

    // Worked example: A->B 1, A->C 4, B->C 1, C->D 1, B->D 5.
    private static Map<String, List<RoutePlanner.Edge>> workedExample() {
        Map<String, List<RoutePlanner.Edge>> g = new HashMap<>();
        g.put("A", List.of(edge("B", 1), edge("C", 4)));
        g.put("B", List.of(edge("C", 1), edge("D", 5)));
        g.put("C", List.of(edge("D", 1)));
        g.put("D", List.<RoutePlanner.Edge>of());
        return g;
    }

    @Test
    void workedExampleDijkstra() {
        var graph = workedExample();
        var expected = new RoutePlanner.Route(List.of("A", "B", "C", "D"), 3, true);
        assertEquals(expected, RoutePlanner.find(graph, "A", "D", null));
        assertValidRoute(graph, "A", "D", expected);
    }

    @Test
    void admissibleHeuristicKeepsOptimalCost() {
        var graph = workedExample();
        // Admissible: h(A)=3 <= 3, h(B)=1 <= 2, h(C)=0, h(D)=0.
        ToDoubleFunction<String> h = n -> switch (n) {
            case "A" -> 3.0;
            case "B" -> 1.0;
            default -> 0.0;
        };
        var route = RoutePlanner.find(graph, "A", "D", h);
        assertTrue(route.found());
        assertEquals(3, route.cost(), 1e-9);
        assertValidRoute(graph, "A", "D", route);
    }

    @Test
    void zeroHeuristicEqualsDijkstra() {
        var graph = workedExample();
        assertEquals(RoutePlanner.find(graph, "A", "D", null),
                RoutePlanner.find(graph, "A", "D", n -> 0.0));
    }

    // ---- Shortest paths with improvement (page step 5: A->B 4, A->C 1, C->B 2) ----

    @Test
    void improvementReplacesEarlierPredecessor() {
        var graph = Map.of(
                "a", List.of(edge("b", 4), edge("c", 1)),
                "c", List.of(edge("b", 2)),
                "b", List.<RoutePlanner.Edge>of());
        var expected = new RoutePlanner.Route(List.of("a", "c", "b"), 3, true);
        assertEquals(expected, RoutePlanner.find(graph, "a", "b", null));
    }

    @Test
    void lazyDeletionReopensImprovedNode() {
        // a->b 10 direct; a->c 1, c->b 2, b->z 1 => [a,c,b,z] cost 4.
        var graph = Map.of(
                "a", List.of(edge("b", 10), edge("c", 1)),
                "c", List.of(edge("b", 2)),
                "b", List.of(edge("z", 1)),
                "z", List.<RoutePlanner.Edge>of());
        var expected = new RoutePlanner.Route(List.of("a", "c", "b", "z"), 4, true);
        assertEquals(expected, RoutePlanner.find(graph, "a", "z", null));
        assertValidRoute(graph, "a", "z", expected);
    }

    @Test
    void equalCostAlternativesAreDeterministic() {
        var graph = Map.of(
                "s", List.of(edge("x", 1), edge("y", 1)),
                "x", List.of(edge("g", 1)),
                "y", List.of(edge("g", 1)),
                "g", List.<RoutePlanner.Edge>of());
        var first = RoutePlanner.find(graph, "s", "g", null);
        var second = RoutePlanner.find(graph, "s", "g", null);
        assertEquals(first, second);
        assertEquals(2, first.cost(), 1e-9);
        assertTrue(first.found());
        assertEquals(List.of("s", first.nodes().get(1), "g"), first.nodes());
        assertValidRoute(graph, "s", "g", first);
    }

    @Test
    void graphIsNotMutated() {
        var graph = workedExample();
        var snapshot = new HashMap<>(Map.copyOf(graph));
        RoutePlanner.find(graph, "A", "D", null);
        assertEquals(snapshot, graph);
    }
    // ---- Outcomes: unreachable vs zero-cost vs start==goal ----

    @Test
    void unreachableGoalIsEmptyRoute() {
        var graph = Map.of(
                "a", List.of(edge("b", 1)),
                "b", List.<RoutePlanner.Edge>of(),
                "isolated", List.<RoutePlanner.Edge>of());
        assertEquals(new RoutePlanner.Route(List.of(), 0, false),
                RoutePlanner.find(graph, "a", "isolated", null));
        // Distinct from a reachable zero-cost route.
        var zero = Map.of("a", List.of(edge("b", 0)), "b", List.<RoutePlanner.Edge>of());
        assertEquals(new RoutePlanner.Route(List.of("a", "b"), 0, true),
                RoutePlanner.find(zero, "a", "b", null));
    }

    @Test
    void startEqualsGoal() {
        var graph = Map.of(
                "a", List.of(edge("b", 1)),
                "b", List.<RoutePlanner.Edge>of());
        assertEquals(new RoutePlanner.Route(List.of("a"), 0, true),
                RoutePlanner.find(graph, "a", "a", null));
        assertEquals(new RoutePlanner.Route(List.of("a"), 0, true),
                RoutePlanner.find(graph, "a", "a", n -> 0.0));
    }

    @Test
    void zeroCostEdgeBoundaryIsAccepted() {
        var graph = Map.of("a", List.of(edge("b", 0), edge("c", 0)),
                "b", List.<RoutePlanner.Edge>of(), "c", List.<RoutePlanner.Edge>of());
        var route = RoutePlanner.find(graph, "a", "c", null);
        assertEquals(new RoutePlanner.Route(List.of("a", "c"), 0, true), route);
    }

    // ---- Validation: IllegalArgumentException ----

    @Test
    void invalidEdgeCosts() {
        for (double cost : new double[] {-1, -1e-9, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            var graph = Map.of("a", List.of(edge("b", cost)), "b", List.<RoutePlanner.Edge>of());
            assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "a", "b", null));
        }
    }

    @Test
    void unknownEndpointRejected() {
        var graph = Map.of("a", List.of(edge("b", 1)), "b", List.<RoutePlanner.Edge>of());
        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "x", "b", null));
        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "a", "x", null));
        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "x", "y", null));
    }

    @Test
    void edgeToUndeclaredNodeRejected() {
        var graph = Map.of("a", List.of(edge("ghost", 1)), "b", List.<RoutePlanner.Edge>of());
        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "a", "b", null));
    }

    @Test
    void invalidHeuristicRejected() {
        var graph = Map.of("a", List.of(edge("b", 1)), "b", List.<RoutePlanner.Edge>of());
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> -1));
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> Double.NEGATIVE_INFINITY));
    }

    @Test
    void goalHeuristicMustBeZero() {
        var graph = Map.of("a", List.of(edge("b", 1)), "b", List.<RoutePlanner.Edge>of());
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> n.equals("b") ? 1 : 0));
        // Positive h(goal) only: everything else valid, still rejected.
        assertThrows(IllegalArgumentException.class,
                () -> RoutePlanner.find(graph, "a", "b", n -> n.equals("b") ? 0.5 : 0));
    }

    @Test
    void numericOverflowRejected() {
        // A->B and B->C at Double.MAX_VALUE overflow on relaxation.
        var graph = Map.of(
                "a", List.of(edge("b", Double.MAX_VALUE)),
                "b", List.of(edge("c", Double.MAX_VALUE)),
                "c", List.<RoutePlanner.Edge>of());
        assertThrows(IllegalArgumentException.class, () -> RoutePlanner.find(graph, "a", "c", null));
    }

    @Test
    void inconsistentButAdmissibleHeuristicStaysCorrect() {
        // h(b)=2 <= true remaining 11 (admissible) but h(b) > w(b,v)+h(v)=1 (inconsistent).
        var graph = Map.of(
                "b", List.of(edge("v", 1), edge("g", 20)),
                "v", List.of(edge("g", 10)),
                "g", List.<RoutePlanner.Edge>of());
        var route = RoutePlanner.find(graph, "b", "g", n -> n.equals("b") ? 2 : 0);
        assertTrue(route.found());
        assertEquals(11, route.cost(), 1e-9);
        assertValidRoute(graph, "b", "g", route);
    }
}