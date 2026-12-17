package es.urjc.etsii.grafo.autoconfig.irace;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFileUtil;
import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmProcessRunner;
import es.urjc.etsii.grafo.autoconfig.controller.dto.IraceExecuteConfig;
import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/** A persistent solver process. Only the coordinator accounts for the irace budget. */
final class IsolatedIraceWorker implements AutoCloseable {
    static final String HEAP = "mork.irace.worker.heap";
    static final String FOLLOWER = "mork.irace.worker.mailbox";
    private static final TypeReference<List<Task>> TASKS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> ROW = new TypeReference<>() {};
    record Task(String id, IraceExecuteConfig configuration, boolean preflight) {}
    private final Function<Path, List<String>> command;
    IsolatedIraceWorker(Function<Path, List<String>> command) {
        this.command = command;
    }

    private final Object batchLock = new Object();
    private final CountDownLatch closed = new CountDownLatch(1);
    private final Map<Long,ProcessHandle> descendants = new HashMap<>();
    private long nextProcessSample;
    private Process process;
    private Path directory;

    static boolean enabled() {
        return System.getProperty(HEAP) != null && System.getProperty(FOLLOWER) == null;
    }

    static void serve(Path directory, int slots, Consumer<Task> evaluate) {
        var request = directory.resolve("request.json");
        try (var pool = Executors.newFixedThreadPool(slots)) {
            AutoLlmFileUtil.write(directory.resolve("ready.json"), Map.of("pid", ProcessHandle.current().pid()));
            while (!Thread.currentThread().isInterrupted()) {
                if (Files.exists(request)) {
                    var tasks = AutoLlmFileUtil.read(request, TASKS);
                    Files.delete(request);
                    for (var task : tasks) pool.execute(() -> {
                        try { evaluate.accept(task); }
                        catch (Throwable error) {
                            AutoLlmFileUtil.write(directory.resolve(task.id() + ".error"), error.toString());
                        }
                    });
                } else Thread.sleep(5);
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    static List<String> followerCommand(Path directory, List<String> applicationArgs) {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin/java").toString());
        for (String arg : java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (arg.startsWith("-Xmx") || arg.startsWith("-D" + HEAP + "=")
                    || arg.startsWith("-D" + ExecutionJournalUtil.DIRECTORY_PROPERTY + "=")) continue;
            command.add(arg);
        }
        command.add("-Xmx" + System.getProperty(HEAP));
        command.add("-D" + FOLLOWER + "=" + directory);
        command.add("-D" + ExecutionJournalUtil.DIRECTORY_PROPERTY + "=" + directory);
        command.add("-jar");
        command.add(System.getProperty("java.class.path"));
        command.addAll(applicationArgs);
        command.add("--follower");
        command.add("--solver.integration-key=" + UUID.randomUUID());
        return command;
    }

    private void start() throws IOException, InterruptedException {
        if (process != null && process.isAlive()) return;
        var root = ExecutionJournalUtil.directory().resolve("solver-workers");
        Files.createDirectories(root);
        directory = Files.createTempDirectory(root, "worker-").toAbsolutePath();
        process = new ProcessBuilder(command.apply(directory)).redirectErrorStream(true)
                .redirectOutput(directory.resolve("worker.log").toFile()).start();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Long.getLong("mork.irace.worker.startup", 300_000L));
        while (!Files.exists(directory.resolve("ready.json"))) {
            if (!process.isAlive() || System.nanoTime() >= deadline)
                throw new IllegalStateException("Solver JVM did not become ready: " + directory);
            awaitPoll(50);
        }
    }

    private void awaitPoll(long millis) throws InterruptedException {
        if (closed.await(millis, TimeUnit.MILLISECONDS)) throw new CancellationException("Solver worker closed");
    }

    void run(List<Task> tasks, int slots, Consumer<Task> admit, Consumer<Map<String,Object>> commit) {
        synchronized (batchLock) {
            if (closed.getCount() == 0) throw new IllegalStateException("Solver worker closed");
            supervise(tasks, slots, admit, commit);
        }
    }

    /** Keep all slots busy, then stop admissions as soon as a case needs a worker replacement. */
    private void supervise(List<Task> tasks, int slots, Consumer<Task> admit, Consumer<Map<String,Object>> commit) {
        var queued = new ArrayDeque<>(tasks);
        var active = new LinkedHashMap<String, Task>();
        var retried = new HashSet<String>();
        var expired = new LinkedHashMap<String,String>();
        long grace = Long.getLong("mork.execution.watchdog-grace", 30_000L);
        long phaseTimeout = Long.getLong("mork.execution.phase-timeout", 300_000L);
        long drainUntil = Long.MAX_VALUE;
        long lastProgress = System.currentTimeMillis();
        boolean retriedCrash = false;
        try {
            while (!queued.isEmpty() || !active.isEmpty()) {
                if (closed.getCount() == 0) throw new CancellationException("Solver worker closed");
                if (process == null) start();
                long now = System.currentTimeMillis();
                int before = active.size();
                collect(active, commit, expired);
                if (active.size() < before) lastProgress = now;
                boolean alive = process.isAlive();
                if (alive && now >= nextProcessSample) {
                    process.descendants().forEach(child -> descendants.putIfAbsent(child.pid(), child));
                    nextProcessSample = now + 100;
                }
                boolean running = false;
                Path phases = directory.resolve("active.json");
                if (alive && !active.isEmpty() && Files.isRegularFile(phases)) {
                    for (var entry : AutoLlmFileUtil.JSON.readTree(Files.readAllBytes(phases)).properties()) {
                        if (!active.containsKey(entry.getKey())) continue;
                        running = true;
                        if (now > entry.getValue().path("deadline").asLong() + grace) {
                            expired.putIfAbsent(entry.getKey(), entry.getValue().path("phase").asString());
                            drainUntil = Math.min(drainUntil, now + grace);
                        }
                    }
                }
                if (!alive || !expired.isEmpty() && expired.size() == active.size() || now >= drainUntil
                        || !active.isEmpty() && !running && now - lastProgress > phaseTimeout) {
                    stopProcess();
                    collect(active, commit, expired);
                    for (var entry : expired.entrySet()) {
                        if (!"RUNNING".equals(entry.getValue()))
                            throw new IllegalStateException("Solver timed out during " + entry.getValue() + ": " + directory);
                        commit.accept(Map.of("id", entry.getKey(), "state", "REJECTED", "rejectionCode", "TIME_LIMIT_EXCEEDED",
                                "rejectionMessage", "Solver exceeded its deadline and watchdog grace"));
                        active.remove(entry.getKey());
                    }
                    AutoLlmFileUtil.write(directory.resolve("replacement.json"), Map.of("expired", expired, "interrupted", active.keySet()));
                    if (!alive && expired.isEmpty()) {
                        if (retriedCrash) throw new IllegalStateException("Solver JVM failed twice with unfinished work: " + directory);
                        retriedCrash = true;
                    }
                    for (var peer : active.values()) {
                        if (!retried.add(peer.id())) throw new IllegalStateException("Solver JVM failed twice with unfinished work: " + directory);
                        queued.addFirst(peer);
                    }
                    active.clear();
                    expired.clear();
                    drainUntil = Long.MAX_VALUE;
                    continue;
                }
                Path request = directory.resolve("request.json");
                if (expired.isEmpty() && !queued.isEmpty() && active.size() < slots && !Files.exists(request)) {
                    var batch = new ArrayList<Task>();
                    while (!queued.isEmpty() && active.size() < slots) {
                        var task = queued.removeFirst();
                        if (!retried.contains(task.id())) admit.accept(task);
                        batch.add(task);
                        active.put(task.id(), task);
                    }
                    AutoLlmFileUtil.write(request, batch);
                    lastProgress = now;
                }
                if (!active.isEmpty()) awaitPoll(5);
            }
        } catch (IOException e) { stopProcess(); throw new UncheckedIOException(e); }
        catch (InterruptedException e) { stopProcess(); Thread.currentThread().interrupt(); throw new IllegalStateException("Interrupted while supervising solver", e); }
        catch (RuntimeException e) { stopProcess(); throw e; }
    }

    private void collect(Map<String,Task> pending, Consumer<Map<String,Object>> commit, Map<String,String> expired) throws IOException {
        var it = pending.keySet().iterator();
        while (it.hasNext()) {
            var id = it.next();
            if (expired.containsKey(id)) continue;
            if (Files.exists(directory.resolve(id + ".error")))
                throw new IllegalStateException("Solver evaluation failed: " + Files.readString(directory.resolve(id + ".error")));
            var result = directory.resolve(id + ".result");
            if (!Files.exists(result)) continue;
            commit.accept(AutoLlmFileUtil.read(result, ROW));
            it.remove();
            Files.delete(result);
        }
    }

    @Override public void close() {
        // Wake a polling supervisor before waiting for exclusive access to its process.
        closed.countDown();
        synchronized (batchLock) { stopProcess(); }
    }

    private void stopProcess() {
        if (process != null) {
            new AutoLlmProcessRunner().stopTree(process.toHandle(), descendants.values());
            descendants.clear();
            nextProcessSample = 0;
            process = null;
        }
    }
}
