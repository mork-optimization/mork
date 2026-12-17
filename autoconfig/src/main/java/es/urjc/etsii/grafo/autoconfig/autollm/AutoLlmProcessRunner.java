package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.autoconfig.autollm.execution.ProcessIdentity;
import org.springframework.stereotype.Service;
import java.io.Closeable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** One owned process tree per stage; no asynchronous Java-thread termination. */
@Service
public class AutoLlmProcessRunner {
    public record Result(int exitCode, boolean plannedDeadline, long elapsedMillis) {}
    public Result run(List<String> command, Path cwd, Path output, long timeoutMillis, long plannedMillis,
                      long graceMillis, BooleanSupplier cancelled, boolean watchEvaluations, long startupMillis) {
        return run(command, cwd, output, timeoutMillis, plannedMillis, graceMillis, cancelled, watchEvaluations, startupMillis, Map.of(), Set.of(), () -> {});
    }
    public Result run(List<String> command, Path cwd, Path output, long timeoutMillis, long plannedMillis,
                      long graceMillis, BooleanSupplier cancelled, boolean watchEvaluations, long startupMillis,
                      Map<String,String> environment, Set<String> removeEnvironment, Runnable observe) {
        boolean recover = watchEvaluations && command.contains("-Dmork.execution.recover-comparison=true");
        var recovery = recover ? new ComparisonRecovery(output) : null;
        long start = System.nanoTime();
        while (true) {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (elapsed >= timeoutMillis) throw new IllegalStateException("Stage exceeded its hard timeout");
            try {
                var result = runOnce(command, cwd, output, timeoutMillis - elapsed, plannedMillis, graceMillis,
                        cancelled, watchEvaluations, startupMillis, environment, removeEnvironment, observe, recovery);
                if (recovery != null) recovery.finish();
                return new Result(result.exitCode(), result.plannedDeadline(), elapsed + result.elapsedMillis());
            } catch (ComparisonRecovery.ReplaceSolver e) {
                if (recovery == null) throw e;
                if (e.getSuppressed().length != 0) throw new IllegalStateException("Cannot replace solver after termination failed", e);
                if (cancelled.getAsBoolean() || AutoLlmCleanup.requested(output)) throw new CancellationException("Campaign cancelled");
                try { recovery.checkpoint(cwd, e.getMessage()); }
                catch (IOException failure) { throw new UncheckedIOException(failure); }
            }
        }
    }

    private Result runOnce(List<String> command, Path cwd, Path output, long timeoutMillis, long plannedMillis,
                           long graceMillis, BooleanSupplier cancelled, boolean watchEvaluations, long startupMillis,
                           Map<String,String> environment, Set<String> removeEnvironment, Runnable observe,
                           ComparisonRecovery recovery) {
        try {
            Files.createDirectories(output);
            requireTerminated(output);
            Files.deleteIfExists(output.resolve("owner.json"));
            Files.deleteIfExists(output.resolve("process-terminated.json"));
            Files.deleteIfExists(output.resolve("process-children.json"));
            String submission = UUID.randomUUID().toString();
            AutoLlmFileUtil.write(output.resolve("process-intent.json"), Map.of("submission", submission));
            Process process;
            try {
                var builder = new ProcessBuilder(command).directory(cwd.toFile());
                for (String key : removeEnvironment) builder.environment().remove(key);
                builder.environment().putAll(environment);
                process = builder
                        .redirectOutput(output.resolve("stdout.log").toFile()).redirectError(output.resolve("stderr.log").toFile()).start();
            } catch (IOException failure) {
                AutoLlmFileUtil.write(output.resolve("process-terminated.json"), Map.of("submission", submission, "notStarted", true));
                throw failure;
            }
            long begin = System.currentTimeMillis();
            boolean planned = false;
            var children = new LinkedHashMap<Long,ProcessHandle>();
            try (Closeable _ = () -> terminate(process, children.values(), output, submission)) {
                process.getOutputStream().close();
                var start = process.info().startInstant().map(Instant::toString).orElse("");
                // A fast child can lose its OS metadata before the process reaper reports its exit.
                if (start.isEmpty() && !process.waitFor(100, TimeUnit.MILLISECONDS)) throw new IllegalStateException("Cannot establish child process identity");
                AutoLlmFileUtil.write(output.resolve("owner.json"), Map.of("pid", process.pid(), "start", start, "command", command,
                        "executionTarget", Boolean.getBoolean("mork.execution.remote") ? "SSH" : "LOCAL"));
                while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                    boolean discovered = false;
                    for (var child : process.descendants().toList()) if (children.putIfAbsent(child.pid(), child) == null) discovered = true;
                    if (discovered) {
                        var identities = new ArrayList<Map<String,Object>>();
                        for (var child : children.values()) identities.add(Map.of("pid", child.pid(), "start", child.info().startInstant().map(Instant::toString).orElse("")));
                        AutoLlmFileUtil.write(output.resolve("process-children.json"), Map.of("submission", submission, "children", identities));
                    }
                    observe.run();
                    if (cancelled.getAsBoolean() || AutoLlmCleanup.requested(output) || Thread.currentThread().isInterrupted()) throw new CancellationException("Campaign cancelled");
                    long now = System.currentTimeMillis();
                    if (now - begin > timeoutMillis) throw new IllegalStateException("Stage exceeded its hard timeout");
                    if (recovery != null) recovery.observe(now, graceMillis);
                    else if (watchEvaluations) checkDeadlines(output.resolve("execution/active.json"), now, graceMillis);
                    Path ready = output.resolve("execution/readiness.json");
                    if (startupMillis > 0 && !Files.exists(ready) && now - begin > startupMillis) throw AutoLlmFailureUtil.error(
                            AutoLlmFailureUtil.Category.INFRASTRUCTURE, "STARTUP_TIMEOUT", "Child did not become ready before startup timeout", output);
                    if (plannedMillis > 0 && Files.exists(ready)) {
                        long readyAt = AutoLlmFileUtil.JSON.readTree(Files.readString(ready)).path("startedAtMillis").longValue();
                        if (!planned && now - readyAt >= plannedMillis) {
                            Files.writeString(output.resolve("execution/stop"), "pilot deadline");
                            planned = true;
                        }
                        if (planned && now - readyAt >= plannedMillis + graceMillis && !hasActive(output)) {
                            return new Result(-1, true, now - begin);
                        }
                    }
                }
                observe.run();
                if (recovery != null && !Files.exists(output.resolve("execution/terminal.json")))
                    throw new ComparisonRecovery.ReplaceSolver("Comparison solver exited without a terminal record (exit " + process.exitValue() + ")");
                AutoLlmFileUtil.unfinished(output, "FAILED", "Child exited with unfinished evaluations");
                if (process.exitValue() != 0) BuildDiagnostics.capture(cwd, output);
                return new Result(process.exitValue(), planned, System.currentTimeMillis() - begin);
            } catch (RuntimeException | InterruptedException failure) {
                if (!(failure instanceof ComparisonRecovery.ReplaceSolver) && Files.isRegularFile(output.resolve("process-terminated.json"))) {
                    try {
                        boolean interrupted = failure instanceof CancellationException || failure instanceof InterruptedException;
                        AutoLlmFileUtil.unfinished(output, interrupted ? "INTERRUPTED" : "FAILED", failure.toString());
                    } catch (RuntimeException recordingFailure) { failure.addSuppressed(recordingFailure); }
                }
                throw failure;
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            var cancelledStage = new CancellationException("Campaign interrupted");
            cancelledStage.initCause(e);
            throw cancelledStage;
        }
    }

    private void terminate(Process process, Collection<ProcessHandle> children, Path output, String submission) {
        boolean interrupted = Thread.interrupted();
        try {
            stopTree(process.toHandle(), children);
            if (process.isAlive()) throw new IllegalStateException("Process termination is unconfirmed");
            for (var child : children) if (child.isAlive()) throw new IllegalStateException("Child termination is unconfirmed");
            AutoLlmFileUtil.write(output.resolve("process-terminated.json"), Map.of("pid", process.pid(), "submission", submission, "confirmedAt", Instant.now().toString()));
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private boolean hasActive(Path output) {
        Path file = output.resolve("execution/active.json");
        try { return Files.exists(file) && !AutoLlmFileUtil.JSON.readTree(Files.readString(file)).isEmpty(); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private void checkDeadlines(Path file, long now, long grace) throws IOException {
        if (!Files.exists(file)) return;
        for (var entry : AutoLlmFileUtil.JSON.readTree(Files.readString(file)).properties()) {
            String phase = entry.getValue().path("phase").asString();
            // The irace coordinator supervises the detailed phases inside its replaceable solver.
            if (phase.equals("IN_SOLVER")) continue;
            if (now > entry.getValue().path("deadline").longValue() + grace) {
                throw AutoLlmFailureUtil.error(phase.equals("RUNNING") ? AutoLlmFailureUtil.Category.COMPONENT : AutoLlmFailureUtil.Category.UNKNOWN,
                        "EVALUATION_TIMEOUT", "Hung evaluation " + entry.getKey() + " in phase " + phase, file);
            }
        }
    }
    /** A dead parent alone does not establish that its children stopped. */
    public static void requireTerminated(Path root) {
        requireTerminated(root, false);
    }
    /** Controller cleanup checks local processes; remote termination is checked on the owning worker. */
    static void requireTerminated(Path root, boolean localOnly) {
        boolean interrupted = Thread.interrupted();
        try { verifyTerminated(root, localOnly); }
        finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private static void verifyTerminated(Path root, boolean localOnly) {
        for (Path intent : AutoLlmFileUtil.ownedFiles(root, "process-intent.json")) {
            if (localOnly && remoteEvidence(intent.getParent())) continue;
            if (AutoLlmLocalRecovery.operatorConfirmed(intent.getParent())) continue;
            Path proof = intent.resolveSibling("process-terminated.json");
            String submission = Objects.toString(AutoLlmFileUtil.read(intent, Map.class).get("submission"), "");
            if (submission.isEmpty() || !Files.isRegularFile(proof)
                    || !submission.equals(AutoLlmFileUtil.read(proof, Map.class).get("submission")))
                throw new IllegalStateException("Process submission is unreconciled: " + intent);
        }
        for (Path file : AutoLlmFileUtil.ownedFiles(root, "owner.json")) {
            if (localOnly && remoteEvidence(file.getParent())) continue;
            var owner = AutoLlmFileUtil.read(file, Map.class);
            if (!(owner.get("pid") instanceof Number pid)) continue;
            requireStopped(owner, file);
            if (AutoLlmLocalRecovery.operatorConfirmed(file.getParent())) continue;
            Path proof = file.resolveSibling("process-terminated.json");
            if (!Files.isRegularFile(proof)
                    || !(AutoLlmFileUtil.read(proof, Map.class).get("pid") instanceof Number terminated)
                    || terminated.longValue() != pid.longValue())
                throw new IllegalStateException("Process-tree termination is unconfirmed: " + file);
        }
        for (Path file : AutoLlmFileUtil.ownedFiles(root, "process-children.json")) {
            if (localOnly && remoteEvidence(file.getParent())) continue;
            var children = AutoLlmFileUtil.read(file, tools.jackson.databind.JsonNode.class);
            Path intent = file.resolveSibling("process-intent.json");
            if (!Files.isRegularFile(intent) || !Objects.equals(children.path("submission").asString(),
                    AutoLlmFileUtil.read(intent, Map.class).get("submission")))
                throw new IllegalStateException("Child process submission is unreconciled: " + file);
            for (var child : children.path("children"))
                requireStopped(AutoLlmFileUtil.JSON.convertValue(child, Map.class), file);
        }
    }
    private static boolean remoteEvidence(Path output) {
        Path owner = output.resolve("owner.json");
        return Files.isRegularFile(owner)
                && "SSH".equals(AutoLlmFileUtil.read(owner, Map.class).get("executionTarget"));
    }
    private static void requireStopped(Map<?,?> process, Path evidence) {
        if (process.get("pid") instanceof Number pid
                && new ProcessIdentity(pid.longValue(), Objects.toString(process.get("start"), "")).alive())
            throw new IllegalStateException("Recorded process is live or its identity is unavailable: " + evidence);
    }
    public void reconcile(Path campaign) {
        if (!Files.isDirectory(campaign)) return;
        try {
            // Report publication can remove temporary files while recovery scans the same tree.
            for (Path file : AutoLlmFileUtil.ownedFiles(campaign, "owner.json", Set.of("source"))) {
                var record = AutoLlmFileUtil.JSON.readTree(Files.readString(file));
                if ("SSH".equals(record.path("executionTarget").asString()) && !Boolean.getBoolean("mork.execution.remote")) continue;
                ProcessHandle.of(record.path("pid").longValue()).ifPresent(process -> {
                    String start = record.path("start").stringValue();
                    if (process.isAlive() && !start.isBlank() && process.info().startInstant().map(Instant::toString).orElse("").equals(start)) stop(process);
                });
                AutoLlmFileUtil.unfinished(file.getParent(), "INTERRUPTED", "Parent interrupted before stage completion");
            }
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private void stop(ProcessHandle process) {
        stopTree(process, List.of());
    }
    public void stopTree(ProcessHandle process, Collection<ProcessHandle> known) {
        boolean interrupted = Thread.interrupted();
        var tree = new LinkedHashMap<Long,ProcessHandle>();
        for (var child : known) tree.put(child.pid(), child);
        try { for (var child : process.descendants().toList()) tree.put(child.pid(), child); }
        catch (RuntimeException ignored) { /* Restricted hosts can deny process-tree enumeration. Still stop the owned process. */ }
        tree.put(process.pid(), process);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        try {
            for (var child : tree.values()) if (child.isAlive()) child.destroy();
            awaitTree(tree.values(), Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(2)));
            for (var child : tree.values()) if (child.isAlive()) child.destroyForcibly();
            awaitTree(tree.values(), deadline);
            for (var child : tree.values()) if (child.isAlive()) throw new IllegalStateException("Process-tree termination is unconfirmed: " + child.pid());
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private void awaitTree(Collection<ProcessHandle> tree, long deadline) {
        boolean interrupted = false;
        try {
            for (var child : tree) while (child.isAlive() && System.nanoTime() < deadline) {
                try { child.onExit().get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); }
                catch (InterruptedException e) { interrupted = true; }
                catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) { break; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
}
