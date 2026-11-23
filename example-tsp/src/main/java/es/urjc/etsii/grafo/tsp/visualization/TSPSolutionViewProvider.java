package es.urjc.etsii.grafo.tsp.visualization;

import es.urjc.etsii.grafo.monitoring.SolutionViewProvider;
import es.urjc.etsii.grafo.tsp.model.TSPInstance;
import es.urjc.etsii.grafo.tsp.model.TSPSolution;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Captures a route before the framework releases the Java solution. City IDs are zero-based. */
@Component
public class TSPSolutionViewProvider implements SolutionViewProvider<TSPSolution, TSPInstance> {
    @Override
    public String rendererId() {
        return "tsp";
    }

    @Override
    public Map<String, Object> describe(TSPSolution solution) {
        var instance = solution.getInstance();
        var cities = new ArrayList<Map<String, Double>>(instance.numberOfLocations());
        var tour = new ArrayList<Integer>(instance.numberOfLocations());
        for (int i = 0; i < instance.numberOfLocations(); i++) {
            var coordinate = instance.getCoordinate(i);
            cities.add(Map.of("x", coordinate.x(), "y", coordinate.y()));
            tour.add(solution.getLocation(i));
        }
        return Map.of("version", 1, "cities", List.copyOf(cities), "tour", List.copyOf(tour));
    }
}
