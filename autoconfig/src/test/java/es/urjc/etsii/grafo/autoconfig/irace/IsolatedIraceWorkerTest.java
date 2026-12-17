package es.urjc.etsii.grafo.autoconfig.irace;

import es.urjc.etsii.grafo.autoconfig.controller.dto.IraceExecuteConfig;
import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class IsolatedIraceWorkerTest {
    @TempDir Path root;

    private static List<String> fixtureCommand(Path dir) {
        return List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-D" + ExecutionJournalUtil.DIRECTORY_PROPERTY + "=" + dir,
                "-cp", System.getProperty("java.class.path"), Fixture.class.getName());
    }

    @Test void rejectsHungCaseReplaysInterruptedPeerAndReusesReplacement() throws Exception {
        var calls = new ArrayList<Path>();
        var results = new HashMap<String,Map<String,Object>>();
        var admissions = new HashSet<String>();
        String oldDir = System.setProperty(ExecutionJournalUtil.DIRECTORY_PROPERTY, root.toString());
        String oldGrace = System.setProperty("mork.execution.watchdog-grace", "400");
        try (var worker = new IsolatedIraceWorker(dir -> {
            calls.add(dir);
            return fixtureCommand(dir);
        })) {
            worker.run(List.of(task("hung"), task("peer"), task("slow"), task("queued")), 3, task ->
                    assertTrue(admissions.add(task.id())), row ->
                    assertNull(results.put((String) row.get("id"), row)));
            worker.run(List.of(task("later")), 3, _ -> {}, row -> assertNull(results.put((String) row.get("id"), row)));
            assertEquals("TIME_LIMIT_EXCEEDED", results.get("hung").get("rejectionCode"));
            for (String id : List.of("slow", "peer", "queued", "later")) assertEquals("SUCCEEDED", results.get(id).get("state"));
            assertEquals(Set.of("hung", "peer", "slow", "queued"), admissions);
            assertEquals(2, calls.size());
            assertTrue(Files.exists(calls.getFirst().resolve("slow.started")));
            assertFalse(Files.exists(calls.getLast().resolve("slow.started")));
            assertTrue(Files.exists(calls.getLast().resolve("peer.started")));
            assertFalse(Files.exists(calls.getLast().resolve("hung.started")));
        } finally {
            restore(ExecutionJournalUtil.DIRECTORY_PROPERTY, oldDir);
            restore("mork.execution.watchdog-grace", oldGrace);
        }
        for (Path call : calls) assertFalse(ProcessHandle.of(Long.parseLong(Files.readString(call.resolve("pid"))))
                .map(ProcessHandle::isAlive).orElse(false));
    }

    @Test void closeCancelsAnActiveBatchAndPreventsRestart() throws Exception {
        String oldDir = System.setProperty(ExecutionJournalUtil.DIRECTORY_PROPERTY, root.toString());
        var calls = new ArrayList<Path>();
        var admitted = new CountDownLatch(1);
        try (var worker = new IsolatedIraceWorker(dir -> {
            calls.add(dir);
            return fixtureCommand(dir);
        }); var pool = Executors.newFixedThreadPool(2)) {
            var active = pool.submit(() -> worker.run(List.of(task("hung")), 1, _ -> admitted.countDown(),
                    row -> fail("Unexpected candidate result " + row)));
            try {
                assertTrue(admitted.await(10, TimeUnit.SECONDS));
                pool.submit(worker::close).get(10, TimeUnit.SECONDS);
                var failure = assertThrows(ExecutionException.class, () -> active.get(1, TimeUnit.SECONDS));
                assertInstanceOf(CancellationException.class, failure.getCause());
                assertThrows(IllegalStateException.class, () -> worker.run(List.of(task("later")), 1, _ -> {}, _ -> {}));
                assertEquals(1, calls.size());
                long pid = Long.parseLong(Files.readString(calls.getFirst().resolve("pid")));
                assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
            } finally { active.cancel(true); }
        } finally { restore(ExecutionJournalUtil.DIRECTORY_PROPERTY, oldDir); }
    }

    @Test void repeatedCrashFailsWithoutRejectingCandidate() {
        String oldDir = System.setProperty(ExecutionJournalUtil.DIRECTORY_PROPERTY, root.toString());
        try (var worker = new IsolatedIraceWorker(IsolatedIraceWorkerTest::fixtureCommand)) {
            var error = assertThrows(IllegalStateException.class, () ->
                    worker.run(List.of(task("crash")), 1, _ -> {}, row -> fail("Unexpected candidate result " + row)));
            assertTrue(error.getMessage().contains("twice"), error.toString());
        } finally { restore(ExecutionJournalUtil.DIRECTORY_PROPERTY, oldDir); }
    }

    private static void restore(String key, String value) {
        if (value == null) System.clearProperty(key);
        else System.setProperty(key, value);
    }

    private static IsolatedIraceWorker.Task task(String id) {
        return new IsolatedIraceWorker.Task(id, IraceExecuteConfig.of(id, 1, "instance", 321, Map.of("ROOT", "A")), false);
    }

    public static class Fixture {
        public static void main(String[] args) throws Exception {
            Path dir = ExecutionJournalUtil.directory();
            Files.writeString(dir.resolve("pid"), String.valueOf(ProcessHandle.current().pid()));
            IsolatedIraceWorker.serve(dir, 3, task -> {
                try {
                    String id = task.configuration().getName();
                    Files.createFile(dir.resolve(id + ".started"));
                    long timeout = switch (id) { case "hung", "slow" -> 25; default -> 30_000; };
                    ExecutionJournalUtil.phase(id, "RUNNING", timeout, Map.of());
                    if (id.equals("crash")) Runtime.getRuntime().halt(3);
                    if (id.equals("hung") || id.equals("peer") && Files.notExists(dir.getParent().resolve("peer-attempt"))) {
                        if (id.equals("peer")) Files.createFile(dir.getParent().resolve("peer-attempt"));
                        Thread.sleep(60_000);
                    }
                    if (id.equals("slow")) Thread.sleep(150);
                    var row = Map.of("id", id, "state", "SUCCEEDED", "cost", 1);
                    ExecutionJournalUtil.write(id + ".result", row);
                    ExecutionJournalUtil.finished(id, row);
                } catch (Exception e) { throw new IllegalStateException(e); }
            });
        }
    }
}
