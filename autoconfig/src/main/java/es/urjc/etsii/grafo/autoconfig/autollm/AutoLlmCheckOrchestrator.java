package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.annotations.AlgorithmComponent;
import es.urjc.etsii.grafo.autoconfig.builder.*;
import es.urjc.etsii.grafo.autoconfig.irace.*;
import es.urjc.etsii.grafo.autoconfig.service.*;
import es.urjc.etsii.grafo.autoconfig.controller.dto.IraceExecuteConfig;
import es.urjc.etsii.grafo.config.*;
import es.urjc.etsii.grafo.io.*;
import es.urjc.etsii.grafo.orchestrator.AbstractOrchestrator;
import es.urjc.etsii.grafo.services.ExecutionLifecycleCoordinator;
import es.urjc.etsii.grafo.services.TimeLimitCalculator;
import es.urjc.etsii.grafo.solution.*;
import es.urjc.etsii.grafo.util.*;
import org.springframework.core.env.Environment;
import java.io.*;
import java.lang.reflect.Modifier;
import java.nio.file.*;
import java.util.*;

/** Child-only metadata checks, targeted seed/component probes, and winner export. */
public class AutoLlmCheckOrchestrator<S extends Solution<S,I>, I extends Instance> extends AbstractOrchestrator {
    public record Check(int parameters, List<String> added, List<String> training, List<String> comparison) {}
    /** Indexes refer to the frozen seed list, never to the trial's irace parameter encoding. */
    record SeedProbe(List<Integer> indexes, String instance, int randomSeed, long ignoreInitialMillis,
                     long intervalDurationMillis, boolean logScaleArea, Long deadlineMillis) {}
    record SeedReplay(SeedProbe probe, Map<String, String> failures) {}

    private final Environment environment;
    private final AutoconfigSearchSpace space;
    private final AutomaticAlgorithmBuilder<S,I> builder;
    private final InstanceManager<I> instances;
    private final IraceTargetEvaluator<S,I> evaluator;
    private final AutoconfigRunState state;
    private final SolverConfig solver;
    private final BlockConfig blocks;
    private final IraceConfig irace;
    private final Optional<TimeLimitCalculator<S,I>> limits;
    private final Optional<SolutionValidator<S,I>> validator;
    private final ExecutionLifecycleCoordinator lifecycle;
    public AutoLlmCheckOrchestrator(Environment environment, AutoconfigSearchSpace space, AutomaticAlgorithmBuilder<S,I> builder,
            InstanceManager<I> instances, IraceTargetEvaluator<S,I> evaluator, AutoconfigRunState state, SolverConfig solver,
            BlockConfig blocks, IraceConfig irace, Optional<TimeLimitCalculator<S,I>> limits, Optional<SolutionValidator<S,I>> validator, ExecutionLifecycleCoordinator lifecycle) {
        this.environment = environment; this.space = space; this.builder = builder; this.instances = instances; this.evaluator = evaluator;
        this.state = state; this.solver = solver; this.blocks = blocks; this.irace = irace; this.limits = limits; this.validator = validator; this.lifecycle = lifecycle;
    }
    @Override public List<String> getNames() { return List.of("autollm-check", "autollm-probe", "autollm-seed-replay", "autollm-export", "autollm-inventory"); }
    @Override public es.urjc.etsii.grafo.monitoring.MonitorModeState.Mode getMode() { return es.urjc.etsii.grafo.monitoring.MonitorModeState.Mode.UTILITY; }
    @Override public void run(String... args) {
        var outcome = es.urjc.etsii.grafo.events.types.ExecutionEndedEvent.Outcome.SUCCEEDED;
        try {
            if (!ExecutionJournalUtil.enabled()) throw new IllegalStateException("AutoLLM checks require a child execution directory");
            if (validator.isEmpty()) throw new IllegalStateException("AutoLLM requires a solution validator");
            Context.Configurator.setSolverConfig(solver); Context.Configurator.setBlockConfig(blocks);
            var objectiveModes = new TreeMap<String, String>();
            var declaredObjectives = Context.getObjectivesW();
            if (declaredObjectives != null) for (var entry : declaredObjectives.entrySet()) objectiveModes.put(entry.getKey(), entry.getValue().getFMode().name());
            String primaryObjective = null;
            try { var mainObjective = Context.getMainObjective(); if (mainObjective != null) primaryObjective = mainObjective.getName(); }
            catch (IllegalStateException ignored) { /* Multi-objective projects need an explicit report selection. */ }
            var reportingMetadata = new LinkedHashMap<String, Object>();
            reportingMetadata.put("objectives", objectiveModes); reportingMetadata.put("primaryObjective", primaryObjective);
            ExecutionJournalUtil.write("reporting-metadata.json", reportingMetadata);
            ExecutionJournalUtil.write("readiness.json", Map.of("startedAtMillis", System.currentTimeMillis(), "pid", ProcessHandle.current().pid(), "port", environment.getProperty("local.server.port", Integer.class, 0)));
            for (String arg : args) if (arg.equals("--autollm-inventory")) {
                ExecutionJournalUtil.write("components.json", components());
                ExecutionJournalUtil.write("search-space.json", space.snapshot());
                return;
            }
            var config = AutoLlmFileUtil.read(Path.of(environment.getRequiredProperty("autollm.child.config-file")), AutoLlmConfig.class);
            for (String arg : args) if (arg.equals("--autollm-export")) { exportWinner(); return; }
            String baselineFile = environment.getProperty("autollm.child.baseline-components-file");
            if (space.roots().isEmpty()) throw AutoLlmFailureUtil.error(baselineFile == null ? AutoLlmFailureUtil.Category.UNKNOWN : AutoLlmFailureUtil.Category.COMPONENT,
                    "EMPTY_SEARCH_SPACE", "No valid algorithm remains after dependency pruning and exploration limits", ExecutionJournalUtil.directory());
            var codec = new ComponentSpecJsonCodec();
            var seeds = codec.parseList(Files.readString(Path.of(irace.getInitialConfigurationsFile())));
            for (String arg : args) if (arg.equals("--autollm-seed-replay")) {
                replaySeeds(config, seeds);
                return;
            }
            try { InitialConfigurationUtil.toIraceTable(space, seeds); }
            catch (IllegalArgumentException | IllegalStateException e) { throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.COMPONENT, "SEED_ENCODING", e.toString(), ExecutionJournalUtil.directory()); }
            var components = components();
            List<String> added = new ArrayList<>();
            if (baselineFile != null) {
                var baseline = new HashSet<>(List.of(AutoLlmFileUtil.read(Path.of(baselineFile), String[].class)));
                try { added = AutoLlmComponentUtil.validate(components, baseline, space.iraceParameters().size(), config.maxParameters()); }
                catch (IllegalStateException e) { throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.COMPONENT, "SEARCH_SPACE", e.toString(), ExecutionJournalUtil.directory()); }
            }
            var training = instances.getInstanceSolveOrder("irace", false);
            var comparison = instances.getInstanceSolveOrder("autollm-comparison", false);
            if (training.isEmpty() || comparison.isEmpty()) throw new IllegalStateException("Training and comparison inputs must be nonempty");
            if (config.comparison().timeLimitMillis() <= 0 && limits.isEmpty()) throw new IllegalStateException("Comparison needs a time limit calculator or explicit limit");
            if (baselineFile == null) {
                var sota = AutoLlmComparisonUtil.restart("SOTA", builder.buildFromJson(codec.toJson(seeds.getFirst())),
                        solver.isValidateRestarts());
                var budgets = new LinkedHashMap<String,Long>();
                for (String path : comparison) {
                    long budget = config.comparison().timeLimitMillis() > 0 ? config.comparison().timeLimitMillis() : limits.orElseThrow().timeLimitInMillis(instances.getInstance(path), sota);
                    if (budget <= 0) throw new IllegalStateException("Comparison time budget must be positive: " + path);
                    budgets.put(path, budget);
                }
                ExecutionJournalUtil.write("comparison-time-limits.json", budgets);
            }
            ExecutionJournalUtil.write("components.json", components);
            ExecutionJournalUtil.write("search-space.json", space.snapshot());
            ExecutionJournalUtil.write("check.json", new Check(space.iraceParameters().size(), added, training, comparison));
            for (String arg : args) if (arg.equals("--autollm-probe")) {
                if (space.iraceParameters().size() > config.maxParameters())
                    throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INFRASTRUCTURE, "BASELINE_SEARCH_SPACE", "Baseline exceeds the configured parameter limit", ExecutionJournalUtil.directory());
                String expected = environment.getProperty("autollm.child.expected-space");
                if (expected != null && !expected.equals(AutoLlmFileUtil.canonicalHash(space.snapshot())))
                    throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INTEGRITY, "PREPARATION_METADATA_CHANGED", "Generated search space differs from local preparation", ExecutionJournalUtil.directory());
                String reference = instances.getReferenceInstancePath("irace");
                ExecutionJournalUtil.write("probe-instance.json", Map.of("instance", reference));
                state.prepareCoordinator(AutoconfigRunState.RunMode.AUTOCONFIG, IraceCostMetricUtil.describe(AutoconfigRunState.RunMode.AUTOCONFIG, solver, irace));
                var indexes = new ArrayList<Integer>();
                for (int i = 0; i < seeds.size(); i++) indexes.add(i);
                probe(seeds, added, seedProbe(indexes, reference, null), false);
                var deadline = config.preparation().deadlineProbe();
                if (deadline != null) {
                    if (deadline.trainingIndex() > training.size()) throw new IllegalArgumentException("Deadline probe index exceeds training set size");
                    String instance = training.get(deadline.trainingIndex() - 1);
                    ExecutionJournalUtil.write("deadline-instance.json", Map.of("instance", instance, "timeLimitMillis", deadline.timeLimitMillis()));
                    probe(seeds, added, seedProbe(indexes, instance, deadline.timeLimitMillis()), false);
                }
            }
        } catch (IOException e) { outcome = es.urjc.etsii.grafo.events.types.ExecutionEndedEvent.Outcome.FAILED; throw new UncheckedIOException(e); }
        catch (RuntimeException | Error e) {
            outcome = es.urjc.etsii.grafo.events.types.ExecutionEndedEvent.Outcome.FAILED;
            ExecutionJournalUtil.write("failure.json", AutoLlmFailureUtil.describe(e, ExecutionJournalUtil.directory()));
            throw e;
        }
        finally { lifecycle.complete(0, outcome); }
    }
    private SortedSet<String> components() {
        var components = new TreeSet<String>();
        for (String pkg : environment.getProperty("advanced.scan-pkgs", "es.urjc.etsii").split(",")) {
            for (var type : ReflectionUtil.findTypesByAnnotation(pkg, AlgorithmComponent.class)) {
                if (Modifier.isPublic(type.getModifiers()) && !Modifier.isAbstract(type.getModifiers())) components.add(type.getName());
            }
        }
        return components;
    }
    private void exportWinner() throws IOException {
        Path file = Path.of(environment.getRequiredProperty("autollm.child.elites-file"));
        var elite = IraceFinalElitesUtil.read(file).getFirst();
        String json = builder.asJson(new AlgorithmConfiguration(elite.parameters()));
        builder.buildFromJson(json);
        ExecutionJournalUtil.write("winner.json", AutoLlmFileUtil.JSON.readTree(json));
        ExecutionJournalUtil.write("winner-parameters.json", elite);
    }
    private void replaySeeds(AutoLlmConfig config, List<ComponentSpec> seeds) {
        var file = Path.of(environment.getRequiredProperty("autollm.child.failed-seeds-file"));
        var replay = AutoLlmFileUtil.read(file, SeedProbe.class);
        var training = instances.getInstanceSolveOrder("irace", false);
        if (replay.indexes().isEmpty() || !training.contains(replay.instance())
                || !replay.equals(seedProbe(replay.indexes(), replay.instance(), replay.deadlineMillis())))
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INTEGRITY, "SEED_REPLAY_MISMATCH",
                    "Baseline replay inputs or solver settings differ from the failed probe", file);
        if (replay.deadlineMillis() != null) {
            var deadline = config.preparation().deadlineProbe();
            if (deadline == null || deadline.trainingIndex() > training.size() || deadline.timeLimitMillis() != replay.deadlineMillis()
                    || !training.get(deadline.trainingIndex() - 1).equals(replay.instance()))
                throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.INTEGRITY, "SEED_REPLAY_MISMATCH",
                        "Baseline replay differs from the approved deadline probe", file);
        }
        state.prepareCoordinator(AutoconfigRunState.RunMode.AUTOCONFIG, IraceCostMetricUtil.describe(AutoconfigRunState.RunMode.AUTOCONFIG, solver, irace));
        probe(seeds, List.of(), replay, true);
    }

    private SeedProbe seedProbe(List<Integer> indexes, String instance, Long deadlineMillis) {
        return new SeedProbe(indexes, instance, (int) solver.getSeed(), solver.getIgnoreInitialMillis(),
                solver.getIntervalDurationMillis(), solver.isLogScaleArea(), deadlineMillis);
    }

    private void probe(List<ComponentSpec> seeds, List<String> added, SeedProbe request, boolean replay) {
        String instance = request.instance();
        Long deadlineMillis = request.deadlineMillis();
        var specs = new ArrayList<ComponentSpec>();
        var names = new ArrayList<String>();
        for (int index : request.indexes()) {
            specs.add(seeds.get(index));
            names.add("seed-" + index);
        }
        var skipped = new LinkedHashMap<String, String>();
        for (String component : added) {
            try { specs.add(AutoLlmProbeUtil.sample(space, component)); names.add(component); }
            catch (IllegalArgumentException e) { skipped.put(component, e.getMessage()); }
        }
        String outcomeFile = deadlineMillis == null ? "probes.json" : "deadline-probes.json";
        var outcomes = new LinkedHashMap<String, String>();
        String prefix = deadlineMillis == null ? "" : "deadline-";
        var requests = new ArrayList<IraceExecuteConfig>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            var parameters = InitialConfigurationUtil.parameters(space, specs.get(i));
            requests.add(IraceExecuteConfig.of(prefix + names.get(i), 1, instance, request.randomSeed(), parameters));
        }
        ExecutionJournalUtil.write(outcomeFile, Map.of("outcomes", outcomes, "skipped", skipped));
        var responses = deadlineMillis == null ? evaluator.preflightBatch(requests) : evaluator.preflightBatch(requests, deadlineMillis);
        if (responses.size() != requests.size()) throw new IllegalStateException("Incomplete preflight response batch");
        for (int i = 0; i < responses.size(); i++) outcomes.put(names.get(i), responses.get(i).toIraceResultString());
        ExecutionJournalUtil.write(outcomeFile, Map.of("outcomes", outcomes, "skipped", skipped));
        String context = instance + (deadlineMillis == null ? "" : " with a " + deadlineMillis + " ms deadline");
        var rejected = new LinkedHashMap<String, String>();
        var events = AutoLlmFileUtil.events(ExecutionJournalUtil.directory().resolve("events.jsonl"));
        for (var event : events) {
            if (!"evaluation-result".equals(event.get("kind")) || event.get("rejectionCode") == null) continue;
            String id = Objects.toString(event.get("configurationId"), "");
            if (!id.startsWith(prefix)) continue;
            String name = id.substring(prefix.length());
            if (!names.contains(name)) continue;
            String cause = event.get("rejectionCode") + " " + event.get("rejectionMessage");
            if (name.startsWith("seed-") || deadlineMillis != null || "CANDIDATE_EXCEPTION".equals(event.get("rejectionCode")))
                rejected.put(name, cause);
        }
        // A parallel component can finish before a failing frozen seed. Resolve seed attribution first.
        var failed = new ArrayList<Integer>();
        for (int index : request.indexes()) {
            String name = "seed-" + index;
            if (outcomes.get(name).startsWith("Inf")) rejected.putIfAbsent(name, "Non-finite probe score");
            if (rejected.containsKey(name)) failed.add(index);
        }
        if (replay) {
            ExecutionJournalUtil.write("seed-replay.json", new SeedReplay(request, rejected));
            return;
        }
        if (!failed.isEmpty()) {
            ExecutionJournalUtil.write("failed-seeds.json", seedProbe(failed, instance, deadlineMillis));
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.UNKNOWN, "SEED_PROBE",
                    "Probe failed on " + context + " " + rejected, ExecutionJournalUtil.directory());
        }
        if (!rejected.isEmpty())
            throw AutoLlmFailureUtil.error(AutoLlmFailureUtil.Category.COMPONENT, "COMPONENT_PROBE",
                    "Component probe failed on " + context + " " + rejected, ExecutionJournalUtil.directory());
    }
}
