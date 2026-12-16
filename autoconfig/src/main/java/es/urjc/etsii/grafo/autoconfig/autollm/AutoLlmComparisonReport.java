package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.algorithms.FMode;
import java.util.*;
import java.nio.file.Path;
import tools.jackson.databind.JsonNode;

/** Aggregates journal measurements without loading curve arrays or exported workbooks. */
public final class AutoLlmComparisonReport {
    private AutoLlmComparisonReport() {}
    record Result(Run run, List<AutoLlmComparisonUtil.MeasuredInstance> rows, String exclusion, String journal) {}
    static Result evaluate(AutoLlmCampaign c, Path root, AutoLlmCampaign.Trial t, String objective, FMode mode,
                           AutoLlmComparisonUtil.Cache cache, AutoLlmPairCoverage coverage) {
        var partial = new ArrayList<AutoLlmComparisonUtil.MeasuredInstance>();
        AutoLlmComparisonReport.Run comparison = null; String exclusion = null;
        String relative = null;
        String comparisonDir = t.latestDirectory(AutoLlmCampaign.Stage.COMPARISON);
        if (objective == null) exclusion = "Objective and direction are not selected";
        else if (comparisonDir == null) {
            coverage.missing(t.number);
            exclusion = "Comparison has not started";
        } else {
            relative = comparisonDir + "/execution/events.jsonl"; Path journal = AutoLlmFileUtil.inside(root, relative);
            try {
                if (!AutoLlmEvidenceFiles.exists(journal)) {
                    coverage.missing(t.number);
                    return new Result(null, partial, "Comparison evidence is not collected", relative);
                }
                var measurements = cache.measured(journal, objective, mode, t.comparisonSeed, c.config.comparison().repetitions());
                partial.addAll(measurements.instances());
                var expected = expectedInstances(root, t);
                var local = AutoLlmPoolUtil.localInstances(c, root, t);
                String pairError = coverage.add(t, measurements.pairs(), expected, local);
                if (measurements.omitted() != 0) throw new IllegalStateException("Comparison journal contains omitted or malformed events");
                if (t.status != AutoLlmCampaign.TrialStatus.SUCCEEDED) throw new IllegalStateException("Trial is " + t.status + "; partial results excluded from headline statistics");
                if (pairError != null) throw new IllegalStateException(pairError);
                var seen = new HashSet<String>();
                for (var row : partial) {
                    String identity = expected.get(local.apply(row.instance()));
                    if (identity == null || !seen.add(identity)) throw new IllegalStateException("Comparison instances differ from the frozen approved set");
                }
                var identities = new HashSet<>(expected.values());
                if (!seen.equals(identities)) throw new IllegalStateException("Missing approved comparison instances");
                comparison = AutoLlmComparisonReport.run(t.number, t.targetId, c.config.comparison().repetitions(), identities.size(), relative, partial, mode);
            } catch (RuntimeException e) {
                coverage.unavailable(t.number);
                exclusion = e.getMessage();
            }
        }
        return new Result(comparison, partial, exclusion, relative);
    }
    /** Alias to frozen identity; reading this never opens original instance files. */
    static Map<String,String> expectedInstances(Path root, AutoLlmCampaign.Trial t) {
        if (t.executionDirectory() == null) throw new IllegalStateException("Execution assignment is unavailable");
        Path file = AutoLlmFileUtil.inside(root, t.executionDirectory() + "/data/comparison-manifest.json");
        if (!AutoLlmEvidenceFiles.exists(file)) throw new IllegalStateException("Frozen comparison membership is unavailable");
        var result = new LinkedHashMap<String,String>();
        var manifest = AutoLlmFileUtil.read(file, JsonNode.class);
        for (var field : manifest.properties()) {
            result.put(field.getKey(), field.getKey());
            String local = field.getValue().path("path").asString("");
            if (!local.isBlank()) result.put(local, field.getKey());
        }
        if (result.isEmpty()) throw new IllegalStateException("Frozen comparison membership is empty");
        return result;
    }
    public enum Ranking { NONE, COMMON_SOTA }
    public record Row(String instanceId, String instance, AutoLlmComparisonUtil.Measured sota,
                      AutoLlmComparisonUtil.Measured proposal, double difference, Double improvementPercent, String outcome) {}
    public record Run(int trial, String targetId, int repetitions, String journal, List<Row> instances,
                      int wins, int ties, int losses, int undefinedPercentages, Double meanImprovementPercent) {}
    public record Ranked(int trial, double meanImprovementPercent) {}

    record Summary(int trial, String targetId, int repetitions, int instanceCount, int wins, int ties, int losses,
                   int undefinedPercentages, Double meanImprovementPercent) {}

    static List<Summary> summaries(List<Run> runs) {
        var summaries = new ArrayList<Summary>();
        for (var run : runs) {
            summaries.add(new Summary(run.trial(), run.targetId(), run.repetitions(), run.instances().size(),
                    run.wins(), run.ties(), run.losses(), run.undefinedPercentages(), run.meanImprovementPercent()));
        }
        return summaries;
    }

    public static Run run(int trial, String target, int repetitions, int expectedInstances, String journal,
                          List<AutoLlmComparisonUtil.MeasuredInstance> instances, FMode mode) {
        if (instances.size() != expectedInstances) throw new IllegalStateException("Instance count differs from the approved testing set");
        var rows = new ArrayList<Row>(); int wins = 0, ties = 0, losses = 0, undefined = 0; double sum = 0;
        for (var instance : instances) {
            var sota = instance.algorithms().get("SOTA"); var proposal = instance.algorithms().get("IraceProposal");
            if (sota == null || proposal == null || sota.objective().count() != repetitions || proposal.objective().count() != repetitions)
                throw new IllegalStateException("Missing objective or repetitions for " + instance.instance());
            for (var algorithm : instance.counts().values()) for (var count : algorithm.entrySet())
                if (!count.getKey().equals("SUCCEEDED") && count.getValue() > 0) throw new IllegalStateException("Failed evaluations for " + instance.instance());
            double reference = sota.objective().mean(), candidate = proposal.objective().mean();
            double gain = mode == FMode.MINIMIZE ? reference - candidate : candidate - reference;
            boolean tie = Math.abs(gain) <= 1e-9 * Math.max(1, Math.max(Math.abs(reference), Math.abs(candidate)));
            String outcome = tie ? "TIE" : gain > 0 ? "WIN" : "LOSS";
            if (tie) ties++; else if (gain > 0) wins++; else losses++;
            Double percent = reference == 0 ? null : 100 * gain / Math.abs(reference);
            if (percent == null) undefined++; else sum += percent;
            rows.add(new Row(instance.instanceId(), instance.instance(), sota, proposal, candidate - reference, percent, outcome));
        }
        return new Run(trial, target, repetitions, journal, rows, wins, ties, losses, undefined,
                undefined > 0 || rows.isEmpty() ? null : sum / rows.size());
    }

    public static List<Ranked> rank(List<Run> runs, FMode mode) {
        if (runs.isEmpty()) return List.of();
        var references = new TreeMap<String,Double>(); var expected = new TreeSet<String>();
        for (var row : runs.getFirst().instances()) expected.add(row.instanceId());
        for (var run : runs) {
            var identities = new TreeSet<String>();
            for (var row : run.instances()) {
                identities.add(row.instanceId()); references.merge(row.instanceId(), row.sota().objective().mean() / runs.size(), Double::sum);
            }
            if (!identities.equals(expected)) throw new IllegalStateException("Cross-run ranking requires identical instance identities");
        }
        var result = new ArrayList<Ranked>();
        for (var run : runs) {
            double sum = 0;
            for (var row : run.instances()) {
                double reference = references.get(row.instanceId());
                if (reference <= 0) throw new IllegalStateException("Common-reference ranking requires positive SOTA references; use host-matched absolute differences for zero/negative objectives");
                double gain = mode == FMode.MINIMIZE ? reference - row.proposal().objective().mean() : row.proposal().objective().mean() - reference;
                sum += 100 * gain / reference;
            }
            result.add(new Ranked(run.trial(), sum / run.instances().size()));
        }
        result.sort(Comparator.comparingDouble(Ranked::meanImprovementPercent).reversed().thenComparingInt(Ranked::trial));
        return result;
    }
}
