package es.urjc.etsii.grafo.orchestrator;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.events.MorkEventPublisher;
import es.urjc.etsii.grafo.events.types.ExecutionStartedEvent;
import es.urjc.etsii.grafo.io.Instance;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.services.ExecutionLifecycleCoordinator;
import es.urjc.etsii.grafo.util.Context;
import es.urjc.etsii.grafo.util.IOUtil;
import es.urjc.etsii.grafo.util.PythonUtil;
import org.apache.commons.io.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static es.urjc.etsii.grafo.events.types.ExecutionEndedEvent.Outcome.*;

public class InstanceSelector<I extends Instance> extends InstanceProperties<I> {

    private static final Logger log = LoggerFactory.getLogger(InstanceSelector.class);

    public InstanceSelector(
            InstanceManager<I> instanceManager,
            InstanceConfiguration instanceConfiguration,
            MorkEventPublisher eventPublisher,
            ExecutionLifecycleCoordinator lifecycleCoordinator
    ) {
        super(instanceManager, instanceConfiguration, eventPublisher, lifecycleCoordinator);
    }

    @Override
    public void run(String... args) {
        long start = System.nanoTime();
        var outcome = SUCCEEDED;
        try {
            eventPublisher.publish(new ExecutionStartedEvent(Context.getObjectivesW(), List.of("Instance analysis")));
            analyzeInstances();
            log.info("Launching selector");
            selectInstances();
            log.info("Completed");
        } catch (RuntimeException | Error e) {
            outcome = FAILED;
            throw e;
        } finally {
            long end = System.nanoTime();
            lifecycleCoordinator.complete(end - start, outcome);
        }
    }

    protected void selectInstances() {
        try {
            var directory = Files.createTempDirectory("mork-selector-");
            try {
                runSelector(directory);
            } finally {
                FileUtils.deleteDirectory(directory.toFile());
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot manage temporary instance selector files", e);
        }
    }

    private void runSelector(Path directory) {
        boolean isJar = IOUtil.isJAR(InstanceSelector.class);
        String script = directory.resolve("instance-selector.py").toString();
        String requirements = directory.resolve("requirements.txt").toString();
        IOUtil.extractResource("instance-selector/instance-selector.py", script, isJar, false);
        IOUtil.extractResource("instance-selector/requirements.txt", requirements, isJar, false);

        PythonUtil.run(true, "-m", "pip", "install", "-r", requirements);
        PythonUtil.run(true, script, "-o", instanceConfiguration.getPreliminarOutputPath(),
                "-p", DEFAULT_OUTPUT_PATH, "-s", String.valueOf(instanceConfiguration.getPreliminarPercentage()));
    }
}
