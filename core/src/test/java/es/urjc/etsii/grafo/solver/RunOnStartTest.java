package es.urjc.etsii.grafo.solver;

import es.urjc.etsii.grafo.monitoring.MonitorModeState;
import es.urjc.etsii.grafo.orchestrator.AbstractOrchestrator;
import es.urjc.etsii.grafo.orchestrator.ToolsOrchestrator;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RunOnStartTest {
    @Test
    void toolsAndIraceAreMutuallyExclusive() throws Exception {
        var tools = new ToolsOrchestrator(new MockEnvironment().withProperty("local.server.port", "1234"));
        var irace = mock(AbstractOrchestrator.class);
        when(irace.getNames()).thenReturn(List.of("irace", "autoconfig"));
        when(irace.getMode()).thenReturn(MonitorModeState.Mode.TUNING);
        var mode = new MonitorModeState();
        var runner = new RunOnStart(List.of(tools, irace), mode);

        assertThrows(IllegalArgumentException.class, () -> runner.run("--tools", "--irace", "--follower"));
        assertThrows(IllegalArgumentException.class, () -> runner.run("--follower", "--tools"));
        runner.run("--irace", "--follower");
        assertEquals(MonitorModeState.Mode.WORKER, mode.mode());
        runner.run("--tools");
        assertEquals(MonitorModeState.Mode.TOOLS, mode.mode());
    }

    @Test
    void missingAutoconfigCannotFallBackToARegularExperiment() {
        var defaultRun = mock(AbstractOrchestrator.class);
        when(defaultRun.getNames()).thenReturn(List.of("default"));
        var runner = new RunOnStart(List.of(defaultRun), new MonitorModeState());
        for (String flag : List.of("--follower", "--irace", "--instance-screening", "--instance-screening-approve")) {
            assertThrows(IllegalArgumentException.class, () -> runner.run(flag));
        }
        verify(defaultRun, never()).run(any(String[].class));
    }
}
