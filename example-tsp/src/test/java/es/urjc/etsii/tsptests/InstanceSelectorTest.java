package es.urjc.etsii.tsptests;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.orchestrator.InstanceSelector;
import es.urjc.etsii.grafo.services.PythonTools;
import es.urjc.etsii.grafo.tsp.model.TSPInstanceImporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class InstanceSelectorTest {
    @Test
    void exportsPropertiesAndPassesTheSameCsvToSelection(@TempDir Path output) throws IOException {
        var csv = output.resolve("data/properties.csv");
        var config = new InstanceConfiguration();
        config.setPath(Map.of("default", "instances/small"));
        config.setPropertiesOutput(csv.toString());
        config.setPreliminarOutputPath(output.toString());
        config.setPreliminarPercentage(0.2);
        var manager = new InstanceManager<>(config, new TSPInstanceImporter());
        var python = mock(PythonTools.class);
        new InstanceSelector<>(manager, config, null, null, python).analyzeInstances();

        var lines = Files.readAllLines(csv);
        try (var files = Files.list(Path.of("instances/small"))) {
            assertEquals(files.count() + 1, lines.size());
        }
        assertTrue(lines.getFirst().startsWith("\"id\",\"path\","));
        verify(python).run("instance-selector", List.of("-o", output.toString(), "-p", csv.toString(), "-s", "0.2"));
    }
}
