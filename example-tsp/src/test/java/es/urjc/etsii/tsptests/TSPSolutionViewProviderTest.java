package es.urjc.etsii.tsptests;

import es.urjc.etsii.grafo.tsp.model.TSPInstanceImporter;
import es.urjc.etsii.grafo.tsp.model.TSPSolution;
import es.urjc.etsii.grafo.tsp.visualization.TSPSolutionViewProvider;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.StringReader;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TSPSolutionViewProviderTest {
    @Test
    void capturesCoordinatesAndTourWithoutRetainingMutableSolutionState() throws Exception {
        var instance = new TSPInstanceImporter().importInstance(new BufferedReader(new StringReader("""
                NAME: triangle
                TYPE: TSP
                COMMENT: test
                DIMENSION: 3
                EDGE_WEIGHT_TYPE: EUC_2D
                NODE_COORD_SECTION
                1 -2 0
                2 1 0
                3 1 4
                EOF
                """)), "triangle");
        var solution = new TSPSolution(instance);
        solution.setOrderOfLocation(0, 2);
        solution.setOrderOfLocation(1, 0);
        solution.setOrderOfLocation(2, 1);
        var provider = new TSPSolutionViewProvider();
        var snapshot = provider.describe(solution);
        assertEquals("tsp", provider.rendererId());
        assertEquals(1, snapshot.get("version"));
        assertEquals(List.of(2, 0, 1), snapshot.get("tour"));
        assertEquals(List.of(Map.of("x", -2.0, "y", 0.0), Map.of("x", 1.0, "y", 0.0),
                Map.of("x", 1.0, "y", 4.0)), snapshot.get("cities"));

        solution.setOrderOfLocation(0, 0);
        instance.getLocations()[0] = new es.urjc.etsii.grafo.tsp.model.TSPInstance.Coordinate(99, 99);
        assertEquals(List.of(2, 0, 1), snapshot.get("tour"));
        var json = new JsonMapper().readTree(new JsonMapper().writeValueAsString(snapshot));
        assertEquals(-2.0, json.get("cities").get(0).get("x").asDouble());
        assertEquals(2, json.get("tour").get(0).asInt());
    }
}
