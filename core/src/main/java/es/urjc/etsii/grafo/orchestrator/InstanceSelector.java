package es.urjc.etsii.grafo.orchestrator;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.events.MorkEventPublisher;
import es.urjc.etsii.grafo.io.Instance;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.services.ExecutionLifecycleCoordinator;
import es.urjc.etsii.grafo.services.PythonTools;

import java.util.List;

/** Export properties and select a representative preliminary set in the same execution. */
public class InstanceSelector<I extends Instance> extends InstanceProperties<I> {
    private final PythonTools python;

    public InstanceSelector(InstanceManager<I> instances, InstanceConfiguration config, MorkEventPublisher events,
                            ExecutionLifecycleCoordinator lifecycle, PythonTools python) {
        super(instances, config, events, lifecycle);
        this.python = python;
    }

    @Override
    public void analyzeInstances() {
        super.analyzeInstances();
        python.run("instance-selector", List.of("-o", instanceConfiguration.getPreliminarOutputPath(),
                "-p", instanceConfiguration.getPropertiesOutput(), "-s", String.valueOf(instanceConfiguration.getPreliminarPercentage())));
    }
}
