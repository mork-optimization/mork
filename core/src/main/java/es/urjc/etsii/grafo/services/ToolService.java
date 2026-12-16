package es.urjc.etsii.grafo.services;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.experiment.AbstractExperiment;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.monitoring.MonitoringArtifactRegistry;
import es.urjc.etsii.grafo.orchestrator.AbstractOrchestrator;
import es.urjc.etsii.grafo.solution.SolutionValidator;
import es.urjc.etsii.grafo.util.ApplicationLauncher;
import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import es.urjc.etsii.grafo.util.InstancePathUtil;
import es.urjc.etsii.grafo.util.IOUtil;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** One local child at a time. Only the server chooses the executable, options and output paths. */
@Service
@ConditionalOnProperty(name = "tools")
public class ToolService implements DisposableBean {
    public enum Tool { SELECT, SCREEN, COMPLEXITY }
    public record Request(Tool tool, String input, Double fraction, String sota, Double thresholdMillis,
                          String experiment, Integer repetitions, String run, String properties) {}
    public record Options(String input, double fraction, boolean screening, List<String> experiments) {}
    public record Job(UUID id, Tool tool, String state, String directory, String log, String recording, String proposalSha256,
                      List<MonitoringArtifactRegistry.Artifact> artifacts) {}

    private final Path root = Path.of("").toAbsolutePath().normalize();
    private final Options options;
    private final Class<?> application;
    private final List<String> settings = new ArrayList<>();
    private final JsonMapper json = new JsonMapper();
    private Process child;
    private Path directory;
    private Tool tool;
    private UUID id;
    private boolean cancelled;
    private MonitoringArtifactRegistry artifacts;
    private String recording;
    private String proposalSha256;

    public ToolService(InstanceConfiguration config, InstanceManager<?> instances, List<AbstractExperiment<?, ?>> experiments,
                       List<AbstractOrchestrator> orchestrators, Optional<SolutionValidator<?, ?>> validator,
                       ApplicationArguments arguments) {
        var names = new ArrayList<String>();
        for (var experiment : experiments) names.add(experiment.getName());
        names.sort(String::compareTo);
        boolean screening = false;
        for (var orchestrator : orchestrators) {
            if (orchestrator.getNames().contains("instance-screening")) screening = validator.isPresent();
        }
        String input = config.getForSelection();
        if (input == null || input.isBlank()) input = config.getPath("default");
        options = new Options(input, config.getPreliminarPercentage(), screening, names);
        application = instances.getUserImporterImplementation().getClass();
        // Retain trusted project-specific CLI settings. Job settings are built below.
        for (String arg : arguments.getSourceArgs()) {
            String key = arg.split("=", 2)[0].replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
            if (key.equals("tools.python") || key.equals("whitelist") || key.startsWith("custom.")
                    || key.startsWith("spring.profiles.") || key.equals("solver.seed") || key.equals("solver.nworkers")
                    || key.equals("solver.parallelexecutor") || key.equals("instancescreening.python")) settings.add(arg);
        }
        settings.addAll(List.of("--server.address=127.0.0.1", "--server.port=0",
                "--event.webserver.stop-on-execution-end=true", "--solver.benchmark=false"));
    }

    public Options options() { return options; }

    /** Validate all browser choices before creating a job or starting the child. */
    public synchronized Job start(Request request) throws IOException {
        if (child != null && child.isAlive()) throw new IllegalStateException("Another tool is running");
        var next = UUID.randomUUID();
        var output = root.resolve(".mork/tools").resolve(next.toString());
        var args = ApplicationLauncher.javaCommand(application, "-D" + ExecutionJournalUtil.DIRECTORY_PROPERTY + "=" + output.resolve("execution"));
        args.addAll(settings);
        if (request.tool == null) throw new IllegalArgumentException("Select a tool");
        switch (request.tool) {
            case COMPLEXITY -> complexity(request, output, args);
            case SELECT, SCREEN -> selection(request, output, args);
        }
        for (var parent : List.of(root.resolve(".mork"), output.getParent())) {
            if (Files.isSymbolicLink(parent)) throw new IllegalArgumentException("Tools output cannot be a symbolic link");
        }
        Files.createDirectories(output.getParent());
        Files.createDirectory(output);
        child = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(output.resolve("tool.log").toFile()).start();
        directory = output;
        id = next;
        tool = request.tool;
        cancelled = false;
        artifacts = null;
        recording = null;
        proposalSha256 = null;
        return status();
    }

    private void complexity(Request request, Path output, List<String> args) throws IOException {
        args.add("--complexity-analysis");
        args.add("--complexity.output=" + output.resolve("complexity.json"));
        args.add("--complexity.charts=" + output.resolve("charts"));
        if (request.run != null && !request.run.isBlank()) {
            var trace = input(request.run);
            for (String file : List.of("manifest.json", "events.csv", "executions.csv")) {
                if (!Files.isRegularFile(trace.resolve(file), LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("Choose a completed TimeStats directory");
            }
            args.add("--complexity.run=" + trace);
            var properties = request.properties;
            if (properties == null || properties.isBlank()) {
                var local = trace.resolve("instance_properties.csv");
                properties = Files.isRegularFile(local) ? local.toString() : "instance_properties.csv";
            }
            var csv = input(properties);
            if (!Files.isRegularFile(csv)) throw new IllegalArgumentException("Select the instance properties CSV");
            args.add("--complexity.properties=" + csv);
        } else {
            if (request.experiment == null || !options.experiments.contains(request.experiment)) throw new IllegalArgumentException("Select an experiment");
            if (request.repetitions == null || request.repetitions < 1 || request.repetitions > 10000) throw new IllegalArgumentException("Repetitions must be between 1 and 10000");
            args.addAll(List.of("--solver.experiments=" + Pattern.quote(request.experiment),
                    "--solver.repetitions=" + request.repetitions, "--complexity.input=" + instances(request.input),
                    "--time-stats.output-directory=" + output.resolve("time-stats"),
                    "--serializers.xlsx.enabled=false", "--serializers.csv.enabled=false", "--serializers.solution-json.enabled=false"));
        }
    }

    private void selection(Request request, Path output, List<String> args) throws IOException {
        if (request.fraction == null || !(request.fraction > 0 && request.fraction < 1)) throw new IllegalArgumentException("Choose a fraction between 0 and 1");
        args.add("--instances.for-selection=" + instances(request.input));
        args.add("--instances.preliminar-percentage=" + request.fraction);
        if (request.tool == Tool.SCREEN) {
            if (!options.screening) throw new IllegalArgumentException("Screening requires the autoconfig module and a SolutionValidator");
            if (request.thresholdMillis == null || !(request.thresholdMillis > 0) || !Double.isFinite(request.thresholdMillis)) {
                throw new IllegalArgumentException("Choose a positive threshold in milliseconds");
            }
            var sota = input(request.sota);
            if (!Files.isRegularFile(sota)) throw new IllegalArgumentException("Select a SOTA JSON file");
            args.addAll(List.of("--instance-screening", "--autollm.execution.target=LOCAL",
                    "--instance-screening.sota-file=" + sota, "--instance-screening.threshold-millis=" + request.thresholdMillis,
                    "--instance-screening.output=" + output.resolve("screening")));
        } else {
            args.addAll(List.of("--instance-selector", "--instances.properties-output=" + output.resolve("instance_properties.csv"),
                    "--instances.preliminar-output-path=" + output.resolve("selection")));
        }
    }

    private Path instances(String value) throws IOException {
        var path = input(value);
        if (root.resolve(".mork/tools").startsWith(path.toRealPath())) {
            throw new IllegalArgumentException("Choose an instance folder separate from the tools output");
        }
        if (Files.isDirectory(path)) {
            try (var files = Files.walk(path)) {
                for (var iterator = files.iterator(); iterator.hasNext();) {
                    var file = iterator.next();
                    if (Files.isSymbolicLink(file)) input(file.toString());
                }
            }
        } else if (value.endsWith(InstanceManager.INDEX_SUFFIX)) {
            for (var token : InstancePathUtil.list(path.toString())) input(IOUtil.containerPath(token));
        }
        return path;
    }

    private Path input(String value) throws IOException {
        if (value == null || value.isBlank() || value.contains("${") || value.contains("#{")) {
            throw new IllegalArgumentException("Provide a project input path");
        }
        var path = root.resolve(value).normalize();
        if (!path.startsWith(root) || !(Files.isRegularFile(path) || Files.isDirectory(path)) || !path.toRealPath().startsWith(root)) {
            throw new IllegalArgumentException("Choose an existing path inside " + root);
        }
        return path;
    }

    /** Report a bounded UTF-8 log tail. A zero exit alone cannot establish successful completion. */
    public synchronized Job status() throws IOException {
        if (child == null) return null;
        String state = "RUNNING";
        if (!child.isAlive()) {
            if (artifacts == null) collect();
            state = cancelled ? "CANCELLED" : "FAILED";
            var terminal = directory.resolve("execution/terminal.json");
            if (!cancelled && child.exitValue() == 0 && Files.isRegularFile(terminal)
                    && "SUCCEEDED".equals(json.readTree(terminal.toFile()).path("outcome").asString())) {
                state = switch (tool) {
                    case SELECT -> Files.isRegularFile(directory.resolve("selection/selected_instances.index")) ? "SUCCEEDED" : "FAILED";
                    case COMPLEXITY -> Files.isRegularFile(directory.resolve("complexity.json")) ? "SUCCEEDED" : "FAILED";
                    case SCREEN -> proposalSha256 != null ? "READY_FOR_REVIEW" : "FAILED";
                };
            }
        }
        String tail;
        try (var file = new RandomAccessFile(directory.resolve("tool.log").toFile(), "r")) {
            var bytes = new byte[(int) Math.min(16384L, file.length())];
            file.seek(file.length() - bytes.length);
            file.readFully(bytes);
            tail = new String(bytes, StandardCharsets.UTF_8);
        }
        return new Job(id, tool, state, root.relativize(directory).toString(), tail, recording, proposalSha256,
                artifacts == null ? List.of() : artifacts.manifest());
    }

    private void collect() throws IOException {
        artifacts = new MonitoringArtifactRegistry();
        register("tool.log");
        if (tool == Tool.COMPLEXITY) {
            register("complexity.json");
            var traces = directory.resolve("time-stats");
            if (Files.isDirectory(traces)) try (var entries = Files.newDirectoryStream(traces)) {
                for (var trace : entries) {
                    if (Files.isRegularFile(trace.resolve("manifest.json"))) recording = root.relativize(trace).toString();
                    for (String file : List.of("instance_properties.csv", "manifest.json", "events.csv", "executions.csv")) {
                        register(directory.relativize(trace.resolve(file)).toString());
                    }
                }
            }
        } else {
            if (tool == Tool.SCREEN) {
                var journal = directory.resolve("execution/screening.json");
                if (Files.isRegularFile(journal)) {
                    var result = json.readTree(journal.toFile());
                    if (result.path("ready").asBoolean()) proposalSha256 = result.path("proposalSha256").asString();
                }
                for (String file : List.of("report.md", "instances.csv", "properties.csv", "proposal.json", "proposed-retained.index",
                        "proposed-train.index", "proposed-test.index")) register("screening/" + file);
            } else register("instance_properties.csv");
            String prefix = tool == Tool.SCREEN ? "screening/selection/" : "selection/";
            for (String file : List.of("selected_instances.index", "selected_instances.csv", "selection-diagnostics.json", "correlation.pdf",
                    "pca.pdf", "kElbow.pdf", "pairPlot.pdf", "silhouette.pdf")) register(prefix + file);
        }
    }

    private void register(String name) throws IOException {
        Path file = directory.resolve(name);
        if (Files.isRegularFile(file) && file.toRealPath().startsWith(directory)) artifacts.register(file, tool.name(), null);
    }

    public synchronized Path artifact(UUID job, String artifact) {
        return job.equals(id) && artifacts != null ? artifacts.available(artifact) : null;
    }

    public synchronized Path charts(UUID job, int group, int component) throws IOException {
        if (!job.equals(id) || tool != Tool.COMPLEXITY || child.isAlive() || cancelled || group < 0 || component < 0) return null;
        var path = directory.resolve("charts").resolve(Integer.toString(group)).resolve(component + ".json");
        return Files.isRegularFile(path) && path.equals(path.toRealPath()) ? path : null;
    }

    public synchronized void cancel(UUID job) {
        if (!job.equals(id) || !child.isAlive()) throw new IllegalStateException("This tool is no longer running");
        destroy();
    }

    @Override public synchronized void destroy() {
        if (child == null || !child.isAlive()) return;
        cancelled = true;
        var descendants = child.descendants().toList();
        child.destroyForcibly();
        for (var process : descendants) process.destroyForcibly();
    }
}
