package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadProtocol;
import java.util.*;

public final class AutoLlmSummaryUtil {
    private AutoLlmSummaryUtil() {}
    record Workload(long totalEvaluations, long pairs, long solverRuns, long tuningMillis, double tuningHours, Double comparisonHours) {}

    static Workload workload(AutoLlmConfig config, int trials, int cases, Collection<Long> comparisonLimits) {
        long evaluations = Math.multiplyExact((long) trials, config.tuning().evaluations());
        long repetitions = Math.multiplyExact((long) trials, config.comparison().repetitions());
        long pairs = Math.multiplyExact(repetitions, cases);
        long horizon = Math.addExact(config.tuning().ignoreInitialMillis(), config.tuning().intervalDurationMillis());
        double comparison = 0;
        for (long limit : comparisonLimits) comparison += limit;
        Double comparisonHours = comparisonLimits.isEmpty() || comparisonLimits.size() != cases ? null :
                comparison * 2 * repetitions / 3_600_000;
        return new Workload(evaluations, pairs, Math.multiplyExact(2, pairs), horizon,
                (double) horizon * evaluations / 3_600_000, comparisonHours);
    }

    public static Map<String,Object> summarize(AutoLlmConfig config, WorkloadProtocol.Host host, Map<String,Long> comparisonLimits, int trials) {
        var result = new LinkedHashMap<String,Object>();
        var workload = workload(config, trials, comparisonLimits.size(), comparisonLimits.values());
        result.put("trials", trials); result.put("componentRepairsPerTrial", config.preparation().maxRepairs());
        result.put("infrastructureRetries", AutoLlmFailureUtil.MAX_RETRIES);
        result.put("probeMillisPerTrial", config.preparation().probeDurationMillis()); result.put("pilotMillisPerTrial", config.preparation().pilotDurationMillis());
        result.put("tuningEvaluationsPerTrial", config.tuning().evaluations()); result.put("tuningMillisPerEvaluation", workload.tuningMillis());
        result.put("comparisonRepetitions", config.comparison().repetitions()); result.put("comparisonTimeLimitMillis", config.comparison().timeLimitMillis());
        result.put("comparisonTimePolicy", config.comparison().timeLimitMillis() > 0 ? "EXPLICIT" : "APPLICATION_CALCULATOR");
        result.put("comparisonLimitsResolved", !comparisonLimits.isEmpty()); result.put("comparisonInstanceCount", comparisonLimits.size());
        result.put("comparisonLimitMillis", new TreeSet<>(comparisonLimits.values()));
        result.put("maxConcurrentSessions", config.generation().maxConcurrentSessions());
        result.put("requestedWorkers", config.execution().workers()); result.put("effectiveWorkers", host == null ? null : host.effectiveWorkers());
        result.put("tuningEvaluationHours", workload.tuningHours());
        result.put("comparisonEvaluationHours", workload.comparisonHours());
        result.put("idealTuningWallHours", host == null ? null : workload.tuningHours() / host.effectiveWorkers());
        result.put("estimateNote", "Evaluation-time estimates assume full configured horizons. Wall time also depends on racing, restarts, load and overhead; generation, builds, screening and repairs are excluded.");
        return result;
    }
}
