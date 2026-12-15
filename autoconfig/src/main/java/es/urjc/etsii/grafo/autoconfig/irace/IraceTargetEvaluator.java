package es.urjc.etsii.grafo.autoconfig.irace;

import es.urjc.etsii.grafo.algorithms.Algorithm;
import es.urjc.etsii.grafo.algorithms.FMode;
import es.urjc.etsii.grafo.algorithms.multistart.MultiStartAlgorithm;
import es.urjc.etsii.grafo.autoconfig.builder.AlgorithmBuilder;
import es.urjc.etsii.grafo.autoconfig.controller.dto.ExecuteResponse;
import es.urjc.etsii.grafo.autoconfig.controller.dto.IraceExecuteConfig;
import es.urjc.etsii.grafo.autoconfig.service.AutoconfigRunState;
import es.urjc.etsii.grafo.config.SolverConfig;
import es.urjc.etsii.grafo.create.builder.SolutionBuilder;
import es.urjc.etsii.grafo.exception.IllegalAlgorithmConfigException;
import es.urjc.etsii.grafo.executors.Executor;
import es.urjc.etsii.grafo.io.Instance;
import es.urjc.etsii.grafo.io.InstanceManager;
import es.urjc.etsii.grafo.metrics.MetricUtil;
import es.urjc.etsii.grafo.metrics.Metrics;
import es.urjc.etsii.grafo.services.ReflectiveSolutionBuilder;
import es.urjc.etsii.grafo.services.TimeLimitCalculator;
import es.urjc.etsii.grafo.solution.Objective;
import es.urjc.etsii.grafo.solution.Solution;
import es.urjc.etsii.grafo.solution.SolutionValidator;
import es.urjc.etsii.grafo.util.ConcurrencyUtil;
import es.urjc.etsii.grafo.util.Context;
import es.urjc.etsii.grafo.util.ExecutionJournalUtil;
import es.urjc.etsii.grafo.util.ExceptionUtil;
import es.urjc.etsii.grafo.util.TimeControl;
import es.urjc.etsii.grafo.util.TimeUtil;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static es.urjc.etsii.grafo.orchestrator.AbstractOrchestrator.decideImplementation;
import static java.util.concurrent.TimeUnit.*;

/**
 * Executes target configurations requested by IRACE.
 */
@Service
public class IraceTargetEvaluator<S extends Solution<S, I>, I extends Instance> {

    private static final Logger log = LoggerFactory.getLogger(IraceTargetEvaluator.class);
    private static final String IRACE_INSTANCE_PATH_KEY = "irace";

    private final SolverConfig solverConfig;
    private final IraceConfig iraceConfig;
    private final InstanceManager<I> instanceManager;
    private final SolutionBuilder<S, I> solutionBuilder;
    private final AlgorithmBuilder<S, I> algorithmBuilder;
    private final Optional<SolutionValidator<S, I>> validator;
    private final Optional<TimeLimitCalculator<S, I>> timeLimitCalculator;
    private final AutoconfigRunState runState;
    private IsolatedIraceWorker isolatedWorker;

    void configureWorker(String[] args) {
        var applicationArgs = List.of(args);
        isolatedWorker = new IsolatedIraceWorker(directory -> IsolatedIraceWorker.followerCommand(directory, applicationArgs));
    }
    private final ThreadLocal<String> journalId = new ThreadLocal<>();

    public IraceTargetEvaluator(
            SolverConfig solverConfig,
            IraceConfig iraceConfig,
            InstanceManager<I> instanceManager,
            List<SolutionBuilder<S, I>> solutionBuilders,
            List<AlgorithmBuilder<S, I>> algorithmBuilders,
            Optional<SolutionValidator<S, I>> validator,
            Optional<TimeLimitCalculator<S, I>> timeLimitCalculator,
            AutoconfigRunState runState
    ) {
        this.solverConfig = solverConfig;
        this.iraceConfig = iraceConfig;
        this.instanceManager = instanceManager;
        this.solutionBuilder = decideImplementation(solutionBuilders, ReflectiveSolutionBuilder.class);
        this.algorithmBuilder = decideImplementation(algorithmBuilders, AutomaticAlgorithmBuilder.class);
        this.validator = validator;
        this.timeLimitCalculator = timeLimitCalculator;
        this.runState = runState;
    }

    /**
     * Execute and record a batch of IRACE target evaluations.
     *
     * @param configurations configurations to evaluate
     * @return results in request order
     */
    public List<ExecuteResponse> evaluateBatch(List<IraceExecuteConfig> configurations) {
        if (isolatedWorker != null) return isolatedBatch(configurations, false);
        boolean automaticMode = runState.isAutomaticMode();
        return executeBatch(
                configurations,
                config -> evaluateAndRecord(new IraceRuntimeConfiguration(config), automaticMode)
        );
    }

    /**
     * Execute an IRACE scenario-check batch without recording it as tuning work.
     *
     * @param configurations configurations to validate
     * @return results in request order
     */
    public List<ExecuteResponse> preflightBatch(List<IraceExecuteConfig> configurations) {
        return preflightBatch(configurations, null);
    }

    public List<ExecuteResponse> preflightBatch(List<IraceExecuteConfig> configurations, Long deadlineMillis) {
        if (isolatedWorker != null && deadlineMillis == null) return isolatedBatch(configurations, true);
        boolean automaticMode = runState.isAutomaticMode();
        return executeBatch(
                configurations,
                config -> evaluateAndRecord(new IraceRuntimeConfiguration(config), automaticMode, false, deadlineMillis)
        );
    }

    @PreDestroy
    public void closeWorker() {
        if (isolatedWorker != null) isolatedWorker.close();
    }

    void serveWorker(java.nio.file.Path directory) {
        IsolatedIraceWorker.serve(directory, solverConfig.getnWorkers(), task ->
                evaluateAndRecord(new IraceRuntimeConfiguration(task.configuration()), runState.isAutomaticMode(),
                        !task.preflight(), null, task.id()));
    }

    private synchronized List<ExecuteResponse> isolatedBatch(List<IraceExecuteConfig> configurations, boolean preflight) {
        var tasks = new ArrayList<IsolatedIraceWorker.Task>();
        for (var request : configurations)
            tasks.add(new IsolatedIraceWorker.Task(java.util.UUID.randomUUID().toString(), request, preflight));
        var revisions = new java.util.HashMap<String,Long>();
        var starts = new java.util.HashMap<String,java.util.Map<String,Object>>();
        var replies = new java.util.HashMap<String,ExecuteResponse>();
        int slots = solverConfig.isParallelExecutor() ? solverConfig.getnWorkers() : 1;
        try {
            isolatedWorker.run(tasks, slots, task -> {
                var config = new IraceRuntimeConfiguration(task.configuration());
                var metadata = requestMetadata(config, task.id(), preflight);
                starts.put(task.id(), metadata);
                ExecutionJournalUtil.append("evaluation-start", metadata);
                ExecutionJournalUtil.phase(task.id(), "IN_SOLVER", 0, metadata);
                if (!preflight) revisions.put(task.id(), runState.evaluationStarted(config));
            }, row -> {
                var id = (String) row.get("id");
                var result = starts.get(id);
                result.putAll(row);
                boolean rejected = "REJECTED".equals(result.get("state"));
                long overrun = ((Number) result.getOrDefault("slowOverrunMillis", 0)).longValue();
                var response = rejected ? new ExecuteResponse() : new ExecuteResponse(
                        ((Number) result.get("cost")).doubleValue(), ((Number) result.get("seconds")).doubleValue());
                ExecutionJournalUtil.finished(id, result);
                if (!preflight) {
                    long revision = revisions.remove(id);
                    if (rejected) runState.evaluationRejected(revision, (String) result.get("rejectionCode"),
                            (String) result.get("rejectionMessage"), overrun);
                    else runState.evaluationSucceeded(revision, response.getCost(), response.getTime(), overrun);
                }
                replies.put(id, response);
                starts.remove(id);
            });
        } catch (RuntimeException e) {
            for (var entry : starts.entrySet()) {
                entry.getValue().put("state", "FAILED");
                entry.getValue().put("failure", e.toString());
                ExecutionJournalUtil.finished(entry.getKey(), entry.getValue());
                if (!preflight && revisions.containsKey(entry.getKey())) runState.evaluationFailed(revisions.get(entry.getKey()), e);
            }
            throw e;
        }
        var responses = new ArrayList<ExecuteResponse>(tasks.size());
        for (var task : tasks) responses.add(replies.get(task.id()));
        return responses;
    }

    private List<ExecuteResponse> executeBatch(
            List<IraceExecuteConfig> configurations,
            Function<IraceExecuteConfig, ExecuteResponse> evaluator
    ) {
        if (solverConfig.isParallelExecutor()) {
            try (var executor = Executors.newFixedThreadPool(solverConfig.getnWorkers())) {
                var futures = new ArrayList<Future<ExecuteResponse>>(configurations.size());
                for (var configuration : configurations) {
                    futures.add(executor.submit(() -> evaluator.apply(configuration)));
                }
                return ConcurrencyUtil.awaitAll(futures);
            }
        }

        var results = new ArrayList<ExecuteResponse>(configurations.size());
        for (var configuration : configurations) {
            results.add(evaluator.apply(configuration));
        }
        return results;
    }

    private ExecuteResponse evaluateAndRecord(IraceRuntimeConfiguration config, boolean automaticMode) {
        return evaluateAndRecord(config, automaticMode, true, null);
    }

    private ExecuteResponse evaluateAndRecord(IraceRuntimeConfiguration config, boolean automaticMode, boolean tuning, Long deadlineMillis) {
        return evaluateAndRecord(config, automaticMode, tuning, deadlineMillis, java.util.UUID.randomUUID().toString());
    }

    private java.util.Map<String,Object> requestMetadata(IraceRuntimeConfiguration config, String id, boolean preflight) {
        var metadata = new java.util.LinkedHashMap<String, Object>();
        metadata.put("id", id);
        metadata.put("configurationId", config.getCandidateConfiguration());
        metadata.put("parameters", config.getAlgorithmConfig().getConfig());
        metadata.put("instance", config.getInstanceName());
        metadata.put("seed", config.getSeed());
        metadata.put("preflight", preflight);
        return metadata;
    }

    private ExecuteResponse evaluateAndRecord(IraceRuntimeConfiguration config, boolean automaticMode, boolean tuning, Long deadlineMillis, String id) {
        boolean account = tuning && System.getProperty(IsolatedIraceWorker.FOLLOWER) == null;
        long evaluationId = account ? runState.evaluationStarted(config) : -1;
        journalId.set(id);
        var metadata = requestMetadata(config, id, !tuning);
        if (deadlineMillis != null) metadata.put("timeLimitMillis", deadlineMillis);
        ExecutionJournalUtil.append("evaluation-start", metadata);
        phase("LOADING", Long.getLong("mork.execution.phase-timeout", 300_000L));
        try {
            var result = evaluate(config, automaticMode, deadlineMillis);
            if (account && result.rejectionCode() != null) {
                runState.evaluationRejected(
                        evaluationId,
                        result.rejectionCode(),
                        result.rejectionMessage(),
                        result.slowOverrunMillis()
                );
            } else if (account) {
                runState.evaluationSucceeded(
                        evaluationId,
                        result.response().getCost(),
                        result.response().getTime(),
                        result.slowOverrunMillis()
                );
            }
            metadata.put("state", result.rejectionCode() == null ? "SUCCEEDED" : "REJECTED");
            metadata.put("rejectionCode", result.rejectionCode());
            metadata.put("rejectionMessage", result.rejectionMessage());
            metadata.put("cost", Double.isFinite(result.response().getCost()) ? result.response().getCost() : null);
            metadata.put("seconds", Double.isFinite(result.response().getTime()) ? result.response().getTime() : null);
            metadata.put("slowOverrunMillis", result.slowOverrunMillis());
            if (ExecutionJournalUtil.enabled() && result.rejectionCode() == null && Metrics.areMetricsEnabled()) {
                var curves = new java.util.LinkedHashMap<String,Object>();
                for (var entry : Metrics.getCurrentThreadMetrics().getMetrics().entrySet()) curves.put(entry.getKey(), entry.getValue().getValues());
                metadata.put("curves", curves);
            }
            if (System.getProperty(IsolatedIraceWorker.FOLLOWER) != null) ExecutionJournalUtil.write(id + ".result", metadata);
            ExecutionJournalUtil.finished(id, metadata);
            return result.response();
        } catch (RuntimeException e) {
            if (account) runState.evaluationFailed(evaluationId, e);
            metadata.put("state", "FAILED");
            metadata.put("failure", ExceptionUtil.stacktrace(e));
            ExecutionJournalUtil.finished(id, metadata);
            throw e;
        } finally {
            journalId.remove();
        }
    }

    private void phase(String name, long millis) {
        ExecutionJournalUtil.phase(journalId.get(), name, millis, java.util.Map.of());
    }

    private ExecutionResult candidateFailure(Throwable failure) {
        if (!iraceConfig.isRejectExecutionErrors()) {
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw (AssertionError) failure;
        }
        return new ExecutionResult(new ExecuteResponse(), 0, "CANDIDATE_EXCEPTION", ExceptionUtil.stacktrace(failure));
    }

    private ExecutionResult evaluate(IraceRuntimeConfiguration config, boolean automaticMode, Long deadlineMillis) {
        if (ExecutionJournalUtil.enabled() && java.nio.file.Files.exists(ExecutionJournalUtil.directory().resolve("stop"))) {
            return new ExecutionResult(new ExecuteResponse(), 0, "PILOT_STOPPED", "Pilot admission deadline reached");
        }
        var instancePath = instanceManager.requireConfiguredInstancePath(
                IRACE_INSTANCE_PATH_KEY,
                config.getInstanceName()
        );
        var instance = instanceManager.getInstance(instancePath);
        Algorithm<S, I> algorithm;
        try {
            algorithm = buildAlgorithm(config, automaticMode);
        } catch (IllegalAlgorithmConfigException e) {
            log.debug("Invalid config, reason {}, config: {}", e.getMessage(), config);
            return new ExecutionResult(
                    new ExecuteResponse(),
                    0,
                    "INVALID_CONFIGURATION",
                    e.getMessage()
            );
        } catch (RuntimeException | AssertionError e) {
            return candidateFailure(e);
        }

        log.debug("Config {}. Built algorithm: {}", config, algorithm);
        Context.Configurator.resetRandom(solverConfig.getRandomType(), config.getSeed());
        var previousValidator = Context.Configurator.<S,I>getValidator();
        Context.Configurator.setValidator(validator.orElse(null));

        try {
            Long limit = deadlineMillis;
            if (limit == null && automaticMode) {
                limit = solverConfig.getIgnoreInitialMillis() + solverConfig.getIntervalDurationMillis();
            } else if (limit == null && iraceConfig.isTimecontrol()) {
                limit = timeLimitCalculator.orElseThrow(() -> new IllegalStateException("irace.timecontrol requires a time limit calculator"))
                        .timeLimitInMillis(instance, algorithm);
            }
            phase("RUNNING", limit != null ? limit : Long.getLong("mork.execution.phase-timeout", 300_000L));
            if (limit != null) {
                TimeControl.setMaxExecutionTime(limit, MILLISECONDS);
                TimeControl.start();
            }
            if (automaticMode) Metrics.enableMetrics();

            if (Metrics.areMetricsEnabled()) {
                Metrics.resetMetrics();
            }

            long startTime = System.nanoTime();
            S solution;
            try { solution = algorithm.algorithm(instance); }
            catch (RuntimeException | AssertionError e) { return candidateFailure(e); }
            long endTime = System.nanoTime();
            long remaining = limit == null ? 0 : TimeControl.remaining();
            phase("VALIDATING", Long.getLong("mork.execution.phase-timeout", 300_000L));

            double score;
            long slowOverrunMillis = 0;
            Objective<?, S, I> mainObj = Context.getMainObjective();
            if (limit != null) {
                slowOverrunMillis = checkExecutionTime(algorithm, instance, remaining);
                if (iraceConfig.isRejectExecutionErrors() && NANOSECONDS.toMillis(-remaining) > Long.getLong("mork.execution.watchdog-grace", 30_000L)) {
                    return new ExecutionResult(new ExecuteResponse(), slowOverrunMillis, "TIME_LIMIT_EXCEEDED", "Algorithm returned after its deadline and watchdog grace");
                }
            }
            if (validator.isPresent()) {
                es.urjc.etsii.grafo.solution.ValidationResult validation;
                try { validation = validator.get().validate(solution); }
                catch (RuntimeException | AssertionError e) { return candidateFailure(e); }
                if (!validation.isValid()) {
                    String reason = validation.getReasonFailed();
                    log.warn("Rejecting invalid solution for configuration {}, instance {}, seed {}: {}. Parameters: {}",
                            config.getCandidateConfiguration(), config.getInstanceName(), config.getSeed(),
                            reason, config.getAlgorithmConfig().getConfig());
                    return new ExecutionResult(
                            new ExecuteResponse(),
                            slowOverrunMillis,
                            "INVALID_SOLUTION",
                            reason
                    );
                }
            }
            if (deadlineMillis != null) {
                score = mainObj.evalSol(solution);
            } else if (automaticMode) {
                try {
                    score = MetricUtil.areaUnderCurve(
                            mainObj,
                            TimeUtil.convert(
                                    solverConfig.getIgnoreInitialMillis(),
                                    MILLISECONDS,
                                    NANOSECONDS
                            ),
                            TimeUtil.convert(
                                    solverConfig.getIntervalDurationMillis(),
                                    MILLISECONDS,
                                    NANOSECONDS
                            ),
                            solverConfig.isLogScaleArea()
                    );
                    if (!solverConfig.isLogScaleArea()) {
                        score /= TimeUtil.NANOS_IN_MILLISECOND;
                    }
                } catch (IllegalArgumentException e) {
                    log.debug("Error while calculating AUC: ", e);
                    return new ExecutionResult(
                            new ExecuteResponse(),
                            slowOverrunMillis,
                            "INVALID_AUC",
                            e.getMessage()
                    );
                }
            } else if (iraceConfig.isAuc()) {
                score = MetricUtil.areaUnderCurve(
                        mainObj,
                        TimeUtil.convert(
                                solverConfig.getIgnoreInitialMillis(),
                                MILLISECONDS,
                                NANOSECONDS
                        ),
                        TimeUtil.convert(
                                solverConfig.getIntervalDurationMillis(),
                                MILLISECONDS,
                                NANOSECONDS
                        ),
                        solverConfig.isLogScaleArea()
                );
            } else {
                score = mainObj.evalSol(solution);
            }

            if (mainObj.getFMode() == FMode.MAXIMIZE) {
                score *= -1;
            }

            double elapsedSeconds = TimeUtil.nanosToSecs(endTime - startTime);
            log.debug("IRACE Iteration: {} {}", score, elapsedSeconds);
            return new ExecutionResult(
                    new ExecuteResponse(score, elapsedSeconds),
                    slowOverrunMillis,
                    null,
                    null
            );
        } finally {
            Context.Configurator.setValidator(previousValidator);
            TimeControl.remove();
        }
    }

    private Algorithm<S, I> buildAlgorithm(IraceRuntimeConfiguration config, boolean automaticMode) {
        Algorithm<S, I> algorithm = algorithmBuilder.buildFromConfig(config.getAlgorithmConfig());
        algorithm.setBuilder(solutionBuilder);
        if (automaticMode && solverConfig.isAutorestart()) {
            int iterations = Integer.MAX_VALUE / 2;
            algorithm = new MultiStartAlgorithm<>(
                    algorithm.getName(),
                    Context.getMainObjective(),
                    algorithm,
                    iterations,
                    iterations,
                    iterations,
                    solverConfig.isValidateRestarts()
            );
            algorithm.setBuilder(solutionBuilder);
        }
        return algorithm;
    }

    private long checkExecutionTime(Algorithm<S, I> algorithm, I instance, long remaining) {
        if (remaining < -TimeUtil.secsToNanos(Executor.EXTRA_SECS_BEFORE_WARNING)) {
            log.warn(
                    "Algorithm takes too long to stop after time is up in instance {}. Algorithm::toString {}",
                    instance.getId(),
                    algorithm
            );
            return NANOSECONDS.toMillis(-remaining);
        }
        return 0;
    }

    private record ExecutionResult(
            ExecuteResponse response,
            long slowOverrunMillis,
            String rejectionCode,
            String rejectionMessage
    ) {
    }
}
