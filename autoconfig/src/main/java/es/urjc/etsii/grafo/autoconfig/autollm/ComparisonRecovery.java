package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.util.ExecutionJournalUtil.ComparisonCase;
import tools.jackson.core.type.TypeReference;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Checkpoint a stopped comparison and admit only outstanding cases in its replacement JVM. */
final class ComparisonRecovery {
    static final class ReplaceSolver extends RuntimeException {
        ReplaceSolver(String reason) { super(reason); }
    }

    private final Path output;
    private final Path execution;
    private final Set<String> overdue = new HashSet<>();
    private final Set<ComparisonCase> interrupted = new HashSet<>();
    private long drainDeadline = Long.MAX_VALUE;
    private boolean retriedCrash;
    private boolean partial;
    private int replacements;

    ComparisonRecovery(Path output) {
        this.output = output;
        this.execution = output.resolve("execution");
    }

    void observe(long now, long grace) throws IOException {
        var active = active();
        int expired = 0;
        for (var entry : active.entrySet()) {
            var row = entry.getValue();
            if (now <= ((Number) row.get("deadline")).longValue() + grace) continue;
            if (!Boolean.TRUE.equals(row.get("measured")) || !"RUNNING".equals(row.get("phase"))) {
                throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.UNKNOWN, "EVALUATION_TIMEOUT",
                        "Timeout during " + row.get("phase") + " for " + entry.getKey(), execution);
            }
            overdue.add(entry.getKey());
            expired++;
        }
        if (drainDeadline == Long.MAX_VALUE && !overdue.isEmpty()) {
            Files.writeString(execution.resolve("drain"), "Stop admitting comparison cases");
            drainDeadline = now + grace;
        }
        if (drainDeadline != Long.MAX_VALUE && (expired == active.size() || now >= drainDeadline)) {
            throw new ReplaceSolver("Comparison exceeded the solver deadline and watchdog grace");
        }
    }

    private Map<String,Map<String,Object>> active() {
        Path file = execution.resolve("active.json");
        return Files.exists(file) ? AutoLlmFileUtil.read(file, new TypeReference<>() {}) : Map.of();
    }

    private static ComparisonCase key(Map<String,Object> row) {
        return new ComparisonCase((String) row.get("instance"), (String) row.get("algorithm"),
                Integer.parseInt(row.get("iteration").toString()), ((Number) row.get("seed")).longValue());
    }

    /** The owner and every known descendant must have stopped before this method runs. */
    void checkpoint(Path cwd, String reason) throws IOException {
        AutoLlmProcessRunner.requireTerminated(output);
        Files.createDirectories(execution);
        Path journal = execution.resolve("events.jsonl");
        finishLastLine(journal);
        var active = active();
        var completed = new LinkedHashSet<ComparisonCase>();
        var committed = new HashSet<String>();
        AutoLlmFileUtil.forEachEvent(journal, row -> {
            if (!"evaluation-result".equals(row.get("kind"))) return;
            if (active.containsKey(row.get("id"))) committed.add((String) row.get("id"));
            if (Boolean.TRUE.equals(row.get("measured"))) {
                if (!completed.add(key(row))) throw new IllegalStateException("Duplicate comparison result: " + key(row));
                if (!"SUCCEEDED".equals(row.get("state"))) partial = true;
            }
        });
        boolean exhausted = false;
        for (var entry : active.entrySet()) {
            if (committed.contains(entry.getKey())) continue;
            var row = new LinkedHashMap<>(entry.getValue());
            boolean timeout = overdue.contains(entry.getKey());
            row.put("kind", timeout ? "evaluation-result" : "evaluation-interrupted");
            row.put("state", timeout ? "TIMED_OUT" : "INTERRUPTED");
            row.put("failure", reason);
            row.put("timestamp", Instant.now().toString());
            AutoLlmFileUtil.append(journal, row);
            if (timeout) {
                completed.add(key(row));
                partial = true;
            } else if (Boolean.TRUE.equals(row.get("measured")) && !interrupted.add(key(row))) exhausted = true;
        }
        Path attempt = output.resolve("attempts").resolve(Integer.toString(++replacements));
        Files.createDirectories(attempt);
        for (String name : List.of("process-intent.json", "owner.json", "process-children.json", "process-terminated.json"))
            if (Files.exists(output.resolve(name))) Files.copy(output.resolve(name), attempt.resolve(name));
        for (String name : List.of("stdout.log", "stderr.log", "execution/active.json", "execution/readiness.json", "execution/terminal.json")) {
            Path target = attempt.resolve(name);
            Files.createDirectories(target.getParent());
            if (Files.exists(output.resolve(name))) Files.move(output.resolve(name), target);
        }
        if (cwd.equals(output)) {
            for (String name : List.of("solutions", "results", "log.txt"))
                if (Files.exists(output.resolve(name))) Files.move(output.resolve(name), attempt.resolve(name));
        }
        AutoLlmFileUtil.write(attempt.resolve("replacement.json"), Map.of("reason", reason, "overdue", overdue));
        AutoLlmFileUtil.write(execution.resolve("completed-cases.json"), completed);
        Files.deleteIfExists(execution.resolve("drain"));
        if (overdue.isEmpty()) {
            exhausted |= retriedCrash;
            retriedCrash = true;
        }
        overdue.clear();
        drainDeadline = Long.MAX_VALUE;
        if (exhausted) throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INFRASTRUCTURE,
                "SOLVER_RETRY_EXHAUSTED", "Comparison solver failed repeatedly with unfinished work", attempt);
    }

    // A process can die partway through the last journal write. Preserve its bytes for diagnosis.
    private static void finishLastLine(Path journal) throws IOException {
        if (!Files.isRegularFile(journal)) return;
        try (var file = new RandomAccessFile(journal.toFile(), "rw")) {
            long end = file.length();
            if (end == 0) return;
            file.seek(end - 1);
            if (file.read() == '\n') return;
            long start = end - 1;
            while (start > 0) {
                file.seek(start - 1);
                if (file.read() == '\n') break;
                start--;
            }
            file.seek(start);
            byte[] tail = new byte[Math.toIntExact(end - start)];
            file.readFully(tail);
            try { AutoLlmFileUtil.JSON.readValue(tail, Map.class); }
            catch (RuntimeException e) {
                Files.write(Files.createTempFile(journal.getParent(), "incomplete-", ".json"), tail);
                file.setLength(start);
                return;
            }
            file.write('\n');
        }
    }

    void finish() {
        Path terminal = execution.resolve("terminal.json");
        if (partial && Files.exists(terminal)) {
            var status = AutoLlmFileUtil.read(terminal, new TypeReference<Map<String,Object>>() {});
            if ("SUCCEEDED".equals(status.get("outcome"))) {
                status.put("outcome", "COMPLETED_WITH_ERRORS");
                AutoLlmFileUtil.write(terminal, status);
            }
        }
    }
}
