package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ComparisonRecoveryTest {
    @TempDir Path output;

    @Test void resumesOnlyUnsettledCasesAndKeepsValidationFailure() {
        var result = new AutoLlmProcessRunner().run(List.of(
                Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Dmork.execution.recover-comparison=true",
                "-Dmork.execution.directory=" + output.resolve("execution"),
                "-cp", System.getProperty("java.class.path"), Fixture.class.getName()),
                output, output, 30_000, 0, 300, () -> false, true, 10_000);
        assertEquals(0, result.exitCode());
        var states = new TreeMap<String,String>();
        int[] interrupted = {0};
        AutoLlmFileUtil.forEachEvent(output.resolve("execution/events.jsonl"), row -> {
            if ("evaluation-interrupted".equals(row.get("kind"))) interrupted[0]++;
            if ("evaluation-result".equals(row.get("kind")))
                assertNull(states.put((String) row.get("algorithm"), (String) row.get("state")));
        });
        assertEquals(Map.of("hung","TIMED_OUT","valid","SUCCEEDED","invalid","FAILED","peer","SUCCEEDED","queued","SUCCEEDED"), states);
        assertEquals(1, interrupted[0]);
        assertEquals("COMPLETED_WITH_ERRORS", AutoLlmFileUtil.read(output.resolve("execution/terminal.json"), Map.class).get("outcome"));
        assertTrue(Files.exists(output.resolve("attempts/1/process-terminated.json")));
        assertFalse(Files.exists(output.resolve("attempts/2")));
    }

    @Test void checkpointKeepsCommittedResultWhenTheProcessDiesBeforeUpdatingActive() throws Exception {
        Path execution = output.resolve("execution");
        var row = new HashMap<>(Fixture.row("valid"));
        row.put("kind", "evaluation-result");
        row.put("state", "SUCCEEDED");
        Path events = execution.resolve("events.jsonl");
        AutoLlmFileUtil.append(events, row);
        Files.writeString(events, "{\"kind\":", StandardOpenOption.APPEND);
        AutoLlmFileUtil.write(execution.resolve("active.json"), Map.of("valid", Fixture.row("valid")));
        var recovery = new ComparisonRecovery(output);
        recovery.checkpoint(output, "Unexpected child exit");
        assertEquals(1, AutoLlmFileUtil.events(events).size());
        assertEquals(1, AutoLlmFileUtil.read(execution.resolve("completed-cases.json"), List.class).size());
        assertThrows(AutoLlmFailureUtil.StageException.class, () -> recovery.checkpoint(output, "Second child exit"));
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            ExecutionJournalUtil.write("readiness.json", Map.of("startedAtMillis", System.currentTimeMillis()));
            var completed = ExecutionJournalUtil.completedComparisonCases();
            if (completed.isEmpty()) {
                for (String alg : List.of("valid", "invalid", "peer", "hung")) {
                    var row = row(alg);
                    ExecutionJournalUtil.phase(alg, "RUNNING", alg.equals("hung") ? 50 : 20_000, row);
                    if (alg.equals("valid") || alg.equals("invalid")) finish(alg);
                }
                while (!Files.exists(ExecutionJournalUtil.directory().resolve("drain"))) Thread.sleep(10);
                ExecutionJournalUtil.awaitComparisonAdmission();
                throw new IllegalStateException("Admitted new work during drain");
            }
            if (completed.size() != 3) throw new IllegalStateException("Unexpected checkpoint " + completed);
            for (String name : List.of("valid", "invalid", "peer", "hung", "queued")) {
                if (!completed.contains(new ExecutionJournalUtil.ComparisonCase("instance", name, 0, 321))) finish(name);
            }
            ExecutionJournalUtil.terminal("SUCCEEDED");
        }

        private static Map<String,Object> row(String name) {
            return Map.of("id", name, "algorithm", name, "instance", "instance", "instanceId", "instance",
                    "iteration", "0", "seed", 321, "measured", true);
        }

        private static void finish(String name) {
            var result = new HashMap<>(row(name));
            result.put("state", name.equals("invalid") ? "FAILED" : "SUCCEEDED");
            ExecutionJournalUtil.finished(name, result);
        }
    }
}
