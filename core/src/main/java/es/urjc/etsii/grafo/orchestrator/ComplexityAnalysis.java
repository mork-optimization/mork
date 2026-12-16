package es.urjc.etsii.grafo.orchestrator;

import es.urjc.etsii.grafo.io.Instance;
import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.monitoring.MonitorModeState.Mode;
import es.urjc.etsii.grafo.services.ExecutionLifecycleCoordinator;
import es.urjc.etsii.grafo.services.PythonTools;
import es.urjc.etsii.grafo.util.InstanceSelectionUtil;
import org.springframework.core.env.Environment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static es.urjc.etsii.grafo.events.types.ExecutionEndedEvent.Outcome.*;

/** Record and fit a normal experiment, or fit an existing completed TimeStats recording. */
public class ComplexityAnalysis<I extends Instance> extends AbstractOrchestrator {
    private final DefaultOrchestrator<?, I> experiments;
    private final InstanceManager<I> instances;
    private final InstanceConfiguration inputs;
    private final ExecutionLifecycleCoordinator lifecycle;
    private final PythonTools python;
    private final Environment config;

    public ComplexityAnalysis(DefaultOrchestrator<?, I> experiments, InstanceManager<I> instances, InstanceConfiguration inputs,
                              ExecutionLifecycleCoordinator lifecycle, PythonTools python, Environment config) {
        this.experiments = experiments;
        this.instances = instances;
        this.inputs = inputs;
        this.lifecycle = lifecycle;
        this.python = python;
        this.config = config;
    }

    @Override public Mode getMode() {
        return config.containsProperty("complexity.run") ? Mode.UTILITY : Mode.STANDARD;
    }

    @Override public void run(String... args) {
        if (getMode() == Mode.STANDARD) {
            if (config.containsProperty("complexity.input")) {
                var input = config.getRequiredProperty("complexity.input");
                inputs.setPath(java.util.Map.of("default", input));
            }
            experiments.runExperiments((directory, paths) -> {
                Path properties = directory.resolve("instance_properties.csv");
                InstanceSelectionUtil.writeProperties(properties, paths, instances);
                fit(directory, properties);
            });
            return;
        }
        long start = System.nanoTime();
        var outcome = FAILED;
        try {
            var directory = Path.of(config.getRequiredProperty("complexity.run"));
            var properties = directory.resolve("instance_properties.csv");
            if (!Files.isRegularFile(properties)) properties = Path.of("instance_properties.csv");
            fit(directory, Path.of(config.getProperty("complexity.properties", properties.toString())));
            outcome = SUCCEEDED;
        } finally {
            lifecycle.complete(System.nanoTime() - start, outcome);
        }
    }

    private void fit(Path directory, Path properties) {
        if (!Files.isRegularFile(directory.resolve("manifest.json"))) {
            throw new IllegalArgumentException("Expected a complete TimeStats recording in " + directory);
        }
        if (!Files.isRegularFile(properties)) {
            throw new IllegalArgumentException("Supply --complexity.properties=<instance_properties.csv> for this recording");
        }
        var output = config.getProperty("complexity.output", directory.resolve("complexity.json").toString());
        var args = new ArrayList<>(List.of("--data", directory.toString(), "--properties", properties.toString(), "--report", output));
        for (String name : List.of("experiment", "algorithm", "charts")) {
            var value = config.getProperty("complexity." + name);
            if (value != null && !value.isBlank()) args.add("--" + name + "=" + value);
        }
        python.run("complexity-analysis", args);
    }
}
