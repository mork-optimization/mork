package es.urjc.etsii.grafo.orchestrator;

import es.urjc.etsii.grafo.monitoring.MonitorModeState.Mode;
import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import java.util.Map;

/** Serve the tools workspace without starting a solver experiment. */
public class ToolsOrchestrator extends AbstractOrchestrator {
    private final Environment environment;

    public ToolsOrchestrator(Environment environment) {
        this.environment = environment;
    }

    @Override public Mode getMode() { return Mode.TOOLS; }

    @Override public void run(String... args) {
        int port = environment.getRequiredProperty("local.server.port", Integer.class);
        ExecutionJournalUtil.write("readiness.json", Map.of("port", port, "pid", ProcessHandle.current().pid()));
        LoggerFactory.getLogger(getClass()).info("Mork Tools available at http://localhost:{}/", port);
    }
}
