package es.urjc.etsii.grafo.autoconfig.autollm;

import org.springframework.stereotype.Service;
import org.springframework.core.env.Environment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;

@Service
public class GenerationTaskRunner {
    public enum Status { COMPLETE, PARTIAL, BLOCKED }
    public record GeneratedComponent(String className, String role, String description) {}
    public record Manifest(List<String> inventory, List<String> metaheuristics, List<String> components,
                           String blacklist, List<String> tests, List<String> limitations,
                           List<GeneratedComponent> generatedComponents, Status generationStatus) {}
    public record Result(String sessionId, Manifest manifest) {}
    private final AutoLlmProcessRunner processes;
    private final GenerationBackend codexBackend;
    private final GenerationBackend claudeBackend;
    public GenerationTaskRunner(AutoLlmProcessRunner processes, Environment environment) {
        this.processes = processes;
        this.codexBackend = new CodexBackend(environment);
        this.claudeBackend = new ClaudeCodeBackend(environment);
    }

    public GenerationEvidence.Evidence archive(Path checkout, Path output, String sessionId) {
        return backend(output).archive(checkout, output, sessionId);
    }

    public Result run(AutoLlmConfig config, Path checkout, Path output, String prompt, String sessionId, BooleanSupplier cancelled) {
        try {
            Files.createDirectories(output);
            var writeCheck = GenerationWriteCheck.prepare(checkout, output);
            prompt += "\n\n" + writeCheck.instruction();
            try (var input = getClass().getResourceAsStream("/autollm/source-instructions.txt")) {
                prompt += "\n\n" + new String(Objects.requireNonNull(input).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            Files.writeString(output.resolve("prompt.txt"), prompt);
            var properties = new LinkedHashMap<String, Object>();
            for (String field : List.of("inventory", "metaheuristics", "components", "tests", "limitations")) properties.put(field, Map.of("type", "array", "items", Map.of("type", "string")));
            properties.put("blacklist", Map.of("type", List.of("string", "null")));
            properties.put("generationStatus", Map.of("type", "string", "enum", Status.values()));
            properties.put("generatedComponents", Map.of("type", "array", "items", Map.of("type", "object",
                    "properties", Map.of("className", Map.of("type", "string"), "role", Map.of("type", "string"), "description", Map.of("type", "string")),
                    "required", List.of("className", "role", "description"), "additionalProperties", false)));
            AutoLlmFileUtil.write(output.resolve("schema.json"), Map.of("type", "object", "properties", properties, "required", properties.keySet(), "additionalProperties", false));
            var startedAt = Instant.now();
            AutoLlmFileUtil.write(output.resolve("generation-launch.json"), Map.of("startedAt", startedAt.toString(), "agent", config.generation().agent()));
            var backend = backend(output);
            var launch = backend.prepare(config, checkout, output, prompt, sessionId);
            AutoLlmProcessRunner.Result result;
            RuntimeException processFailure = null;
            try {
                result = processes.run(launch.command(), checkout, output, config.execution().generationTimeoutMillis(), 0, config.execution().watchdogGraceMillis(), cancelled, false, config.execution().startupTimeoutMillis(), launch.environment(), launch.removeEnvironment(), () -> backend.refresh(output));
                writeCheck.collect();
                AutoLlmFileUtil.write(output.resolve("process-result.json"), result);
            } catch (RuntimeException e) { processFailure = e; throw e; }
            finally {
                try { archive(checkout, output, sessionId); }
                catch (GenerationEvidence.ArchiveException e) { if (processFailure != null) e.addSuppressed(processFailure); throw e; }
            }
            return completedResult(output, sessionId, result, startedAt);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    /** Read a completed turn after evidence recovery, without launching a new generation turn. */
    public Result recoveredResult(Path output, String sessionId) {
        Path result = output.resolve("process-result.json");
        if (!Files.isRegularFile(result)) return null;
        var process = AutoLlmFileUtil.read(result, AutoLlmProcessRunner.Result.class);
        if (process.exitCode() != 0) return null;
        try {
            return completedResult(output, sessionId, process, Instant.parse(
                    AutoLlmFileUtil.JSON.readTree(read(output.resolve("generation-launch.json"))).path("startedAt").asString()));
        } catch (AutoLlmFailureUtil.StageException e) {
            if (!e.failure().code().startsWith("GENERATION_")) throw e;
            return null;
        }
    }
    private GenerationBackend backend(Path output) {
        if (!Files.isRegularFile(output.resolve("generation-launch.json"))) throw new GenerationEvidence.ArchiveException("Generation launch identity is missing", null);
        var agent = AutoLlmFileUtil.JSON.readTree(read(output.resolve("generation-launch.json"))).path("agent").asString();
        return switch (AutoLlmConfig.Agent.valueOf(agent)) { case CODEX -> codexBackend; case CLAUDE_CODE -> claudeBackend; };
    }
    private static String read(Path file) {
        try { return Files.readString(file); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
    private Result completedResult(Path output, String sessionId, AutoLlmProcessRunner.Result result, Instant startedAt) {
        String actualThread = backend(output).completed(output, sessionId, result, startedAt);
        return new Result(actualThread, requireManifest(output));
    }

    private static AutoLlmFailureUtil.StageException invalidManifest(Path output, String message) {
        return AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INTEGRITY, "GENERATION_INVALID_MANIFEST", message, output);
    }

    static Manifest requireManifest(Path output) {
        if (!GenerationWriteCheck.verified(output))
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INFRASTRUCTURE, "GENERATION_WRITE_UNVERIFIED",
                    "The agent did not verify writes to the assigned checkout and .mork-metadata. Check the session permissions and resume.", output);
        Manifest manifest;
        try {
            manifest = AutoLlmFileUtil.read(output.resolve("manifest.json"), Manifest.class);
        } catch (UncheckedIOException | tools.jackson.core.JacksonException e) {
            throw invalidManifest(output, "Cannot read generation manifest. " + e.getMessage());
        }
        if (manifest == null || manifest.generationStatus() == null) throw invalidManifest(output, "Generation status is missing");
        if (manifest.generationStatus() == Status.BLOCKED)
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INFRASTRUCTURE, "GENERATION_BLOCKED",
                    "The generator reported a blocker. Inspect manifest.json and resolve it before resuming.", output);
        if (manifest.inventory() == null || manifest.metaheuristics() == null || manifest.components() == null || manifest.tests() == null || manifest.limitations() == null) throw invalidManifest(output, "Incomplete generation manifest");
        if (manifest.generatedComponents() == null) throw invalidManifest(output, "Generated component catalog is missing");
        if (manifest.generatedComponents().isEmpty())
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INTEGRITY, "GENERATION_EMPTY",
                    "A generation trial requires at least one new algorithm component. Inspect the manifest and resume generation.", output);
        if (manifest.generationStatus() == Status.PARTIAL && String.join("", manifest.limitations()).isBlank())
            throw invalidManifest(output, "A partial portfolio must describe its limitations");
        var names = new HashSet<String>();
        for (var component : manifest.generatedComponents()) {
            if (component == null || component.className() == null || component.className().isBlank() || component.role() == null || component.role().isBlank()
                    || component.description() == null || component.description().isBlank() || !names.add(component.className()))
                throw invalidManifest(output, "Generated components require unique class names, roles and descriptions");
        }
        return manifest;
    }
}
