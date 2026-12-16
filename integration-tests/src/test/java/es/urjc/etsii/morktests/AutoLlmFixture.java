package es.urjc.etsii.morktests;

import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import javax.tools.ToolProvider;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFileUtil;
import tools.jackson.databind.json.JsonMapper;

/** Deterministic Codex/build replacements; the child Mork and R processes are real. */
public class AutoLlmFixture {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("login")) { System.out.println("Authenticated fixture"); return; }
        if (args[0].equals("build")) { build(); return; }
        if (List.of(args).contains("--version")) { System.out.println("fixture-codex 1"); return; }
        int resume = List.of(args).indexOf("resume");
        String thread = resume >= 0 ? args[resume + 1] : UUID.randomUUID().toString();
        var json = new JsonMapper();
        System.out.println(json.writeValueAsString(Map.of("type", "thread.started", "thread_id", thread)));
        System.out.println("{\"type\":\"turn.started\"}"); System.out.flush();
        Path check = Path.of(args[List.of(args).indexOf("--output-last-message") + 1]).resolveSibling("write-check.py");
        if (new ProcessBuilder("python3", check.toString()).start().waitFor() != 0) throw new IllegalStateException("Write check failed");
        Path source = Path.of("src/main/java/es/urjc/etsii/grafo/autoconfigtests/components/FasterInvertedConstructiveNew.java");
        Files.createDirectories(source.getParent()); Files.writeString(source, """
                package es.urjc.etsii.grafo.autoconfigtests.components;
                import es.urjc.etsii.grafo.annotations.*;
                public class FasterInvertedConstructiveNew extends FasterInvertedConstructive {
                    @AutoconfigConstructor
                    public FasterInvertedConstructiveNew(@RealParam(min=-50, max=50) double sumThis) { super(sumThis); }
                }
                """);
        int output = List.of(args).indexOf("--output-last-message");
        Path session = Path.of(System.getenv("CODEX_HOME"), "sessions", "rollout-" + thread + ".jsonl");
        AutoLlmFileUtil.append(session, Map.of("type", "session_meta", "payload", Map.of("id", thread, "cwd", Path.of("").toAbsolutePath().toString(), "cli_version", "fixture-1")));
        AutoLlmFileUtil.append(session, Map.of("type", "turn_context", "payload", Map.of("model", "fixture-model")));
        AutoLlmFileUtil.append(session, Map.of("type", "token_usage_record", "payload", Map.of("response_id", UUID.randomUUID().toString(), "usage", Map.of("input_tokens", 10, "cached_input_tokens", 2, "cache_write_input_tokens", 0, "output_tokens", 10, "reasoning_output_tokens", 4, "total_tokens", 20))));
        Path checkout = Path.of("").toAbsolutePath();
        Path helper = checkout.getParent().resolve("control/metadata-check-" + Integer.parseInt(checkout.getParent().getFileName().toString()) + ".py");
        if (Files.exists(helper)) {
            System.out.println(json.writeValueAsString(Map.of("type", "item.started", "item", Map.of("type", "command_execution", "command", "metadata-check")))); System.out.flush();
            Path log = checkout.resolve("helper.log");
            var process = new ProcessBuilder("python3", helper.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            // Alias-backed workers serialize whole assignments, including collection.
            if (!process.waitFor(540, java.util.concurrent.TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IllegalStateException("Metadata helper timed out"); }
            System.out.println(json.writeValueAsString(Map.of("type", "item.completed", "item", Map.of("type", "command_execution", "command", "metadata-check", "aggregated_output", Files.readString(log)))));
            if (process.exitValue() != 0) throw new IllegalStateException("Local preparation metadata helper failed");
        }
        Files.writeString(Path.of(args[output + 1]), json.writeValueAsString(Map.of("inventory", List.of("SimpleAlgorithm"), "metaheuristics", List.of("SimpleAlgorithm"), "components", List.of("FasterInvertedConstructiveNew"), "blacklist", "", "tests", List.of("fixture build"), "limitations", List.of("Deterministic fixture"), "generationStatus", "COMPLETE", "generatedComponents", List.of(Map.of("className", "es.urjc.etsii.grafo.autoconfigtests.components.FasterInvertedConstructiveNew", "role", "Constructive", "description", "Deterministic fixture constructor")))));
        System.out.println("{\"type\":\"turn.completed\"}");
    }
    private static void build() throws Exception {
        Path classes = Path.of("target/classes"); Files.createDirectories(classes);
        var command = new ArrayList<>(List.of("-classpath", System.getProperty("java.class.path"), "-d", classes.toString()));
        try (var files = Files.walk(Path.of("src/main/java"))) { for (Path file : files.toList()) if (file.toString().endsWith(".java")) command.add(file.toString()); }
        if (command.size() > 4 && ToolProvider.getSystemJavaCompiler().run(null, null, null, command.toArray(String[]::new)) != 0) throw new IllegalStateException("Fixture compilation failed");
        var manifest = new Manifest(); manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, "es.urjc.etsii.grafo.autoconfigtests.Main");
        var classpath = new ArrayList<String>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) classpath.add(Path.of(entry).toAbsolutePath().toUri().toString());
        manifest.getMainAttributes().put(Attributes.Name.CLASS_PATH, String.join(" ", classpath));
        try (var jar = new JarOutputStream(Files.newOutputStream(Path.of("target/project.jar")), manifest); var files = Files.walk(classes)) {
            for (Path file : files.toList()) if (!file.equals(classes)) {
                boolean directory = Files.isDirectory(file);
                jar.putNextEntry(new JarEntry(classes.relativize(file).toString() + (directory ? "/" : "")));
                if (!directory) Files.copy(file, jar); jar.closeEntry();
            }
        }
    }
}
