package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.autoconfig.screening.ScreeningData;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.UncheckedIOException;

import java.nio.file.Path;
import java.util.*;
import java.util.function.UnaryOperator;

/** Descriptive results on matched repetitions, including trials excluded from headline statistics. */
public final class AutoLlmPairCoverage {
    public record Row(String subset, Long scheduled, Long returned, Long valid, Long invalid, Long missing,
                      Double sotaMean, Double proposalMean) {}
    public record Report(String objective, List<Row> totals, Map<Integer,List<Row>> byTrial) {}

    private static final String ALL = "All final";
    private static final String RETAINED = "Retained";
    private static final String TRIVIAL = "Trivial";
    private static final String OUTSIDE = "Outside training";

    private final String objective;
    private final int repetitions;
    private final Set<String> testing, training, trivialInstances;
    private final Map<Integer,List<Row>> byTrial = new LinkedHashMap<>();
    private final Map<String,Counts> totals = new LinkedHashMap<>();

    AutoLlmPairCoverage(AutoLlmCampaign campaign, Path root, String objective) {
        this.objective = objective;
        this.repetitions = campaign.config.comparison().repetitions();
        testing = members(root, "comparison");
        training = members(root, "training");
        trivialInstances = classifications(campaign, root, testing);
    }

    private static Set<String> members(Path root, String name) {
        var file = root.resolve("data/" + name + "-manifest.json");
        if (!AutoLlmEvidenceFiles.exists(file)) return null;
        try {
            var manifest = AutoLlmFileUtil.read(file, JsonNode.class);
            if (manifest.isObject() && !manifest.isEmpty()) return new HashSet<>(manifest.propertyNames());
        } catch (JacksonException | UncheckedIOException ignored) {
            // Trial manifests can still establish the final set if campaign metadata is unavailable.
        }
        return null;
    }

    // Only the approved snapshot can describe the screening used for this study.
    private static Set<String> classifications(AutoLlmCampaign campaign, Path root, Set<String> testing) {
        String digest = campaign.approvedProposal;
        if (testing == null || digest == null || !digest.matches("[a-f0-9]{64}")) return null;
        Path file = root.resolve("control/proposals/" + digest + ".json");
        if (!AutoLlmEvidenceFiles.exists(file)) return null;
        Map<String, ScreeningData.Decision> decisions;
        try {
            var snapshot = AutoLlmFileUtil.read(file, Map.class);
            if (!digest.equals(AutoLlmFileUtil.canonicalHash(snapshot))) return null;
            decisions = AutoLlmFinalScope.decisions(snapshot.get("screening"));
            if (decisions.isEmpty()) decisions = historicalDecisions(snapshot, testing);
        } catch (JacksonException | UncheckedIOException | IllegalArgumentException ignored) {
            // Unreadable screening evidence makes only the two screening subsets unavailable.
            return null;
        }
        var result = new HashSet<String>();
        for (String instance : testing) {
            var decision = decisions.get(instance);
            if (decision == null) return null;
            switch (decision.classification()) {
                case "TRIVIAL" -> result.add(instance);
                case "RETAINED", "INCONCLUSIVE" -> { }
                case null, default -> { return null; }
            }
        }
        return result;
    }

    /** Publishing a dataset changes its paths. Join the one saved screening by verified input hash. */
    private static Map<String, ScreeningData.Decision> historicalDecisions(Map<?,?> snapshot, Set<String> testing) {
        if (!(snapshot.get("datasetOrigin") instanceof Map<?,?> sources) || sources.size() != 1) return Map.of();
        if (!(snapshot.get("canonical") instanceof Map<?,?> hashes)) return Map.of();
        var source = sources.values().iterator().next();
        if (!(source instanceof Map<?,?> library) || !library.containsKey("selectionId")) return Map.of();
        if (!(library.get("historical") instanceof Map<?,?> history) || history.size() != 1) return Map.of();
        if (!(history.values().iterator().next() instanceof Map<?,?> evidence)) return Map.of();
        if (!(evidence.get("manifest.json") instanceof Map<?,?> manifest) ||
                !(evidence.get("proposal.json") instanceof Map<?,?> proposal)) return Map.of();
        if (!(manifest.get("fingerprint") instanceof String fingerprint) || !fingerprint.equals(proposal.get("fingerprint"))) return Map.of();
        if (!(manifest.get("inputs") instanceof List<?> inputs) || !(proposal.get("instances") instanceof List<?> instances)) return Map.of();
        var decisions = AutoLlmFinalScope.decisions(Map.of("decisions", instances));
        var byHash = new HashMap<String, ScreeningData.Decision>();
        for (var item : inputs) {
            if (!(item instanceof Map<?,?> input) || !(input.get("sha256") instanceof String hash)) return Map.of();
            var decision = decisions.get(input.get("path"));
            if (decision == null || byHash.put(hash, decision) != null) return Map.of();
        }
        var result = new HashMap<String, ScreeningData.Decision>();
        for (String id : testing) {
            var decision = byHash.get(hashes.get(id));
            if (decision == null) return Map.of();
            result.put(id, decision);
        }
        return result;
    }

    /** An absent role has no outcome. A failed role has an outcome with no scores. */
    private static final class Pair {
        final long seed;
        Map<?,?> sota, proposal;
        boolean duplicate;
        boolean differentSeeds;

        Pair(long seed) {
            this.seed = seed;
        }

        void count(Counts counts, String objective) {
            if (sota == null || proposal == null) return;
            counts.returned++;
            if (duplicate) return;
            if (!(sota.get(objective) instanceof Number reference) || !Double.isFinite(reference.doubleValue())) return;
            if (!(proposal.get(objective) instanceof Number candidate) || !Double.isFinite(candidate.doubleValue())) return;
            counts.valid++;
            counts.sota += reference.doubleValue();
            counts.proposal += candidate.doubleValue();
        }
    }

    /** One journal per trial. Keep only the scores needed when the user changes objective. */
    static final class Index {
        private final Map<String,Map<Integer,Pair>> instances = new HashMap<>();
        private boolean malformed;

        void accept(String path, String role, Map<String,Object> event) {
            int iteration;
            long seed;
            try {
                iteration = Integer.parseInt(String.valueOf(event.get("iteration")));
                seed = Long.parseLong(String.valueOf(event.get("seed")));
            } catch (NumberFormatException e) {
                malformed = true;
                return;
            }
            var slots = instances.computeIfAbsent(path, _ -> new HashMap<>());
            var pair = slots.computeIfAbsent(iteration, _ -> new Pair(seed));
            if (pair.seed != seed) pair.differentSeeds = true;
            var scores = scores(event);
            switch (role) {
                case "SOTA" -> {
                    if (pair.sota != null) pair.duplicate = true;
                    pair.sota = scores;
                }
                case "IraceProposal" -> {
                    if (pair.proposal != null) pair.duplicate = true;
                    pair.proposal = scores;
                }
                default -> malformed = true;
            }
        }

        private Map<?,?> scores(Map<String,Object> event) {
            if (!"SUCCEEDED".equals(event.get("state")) || !(event.get("objectives") instanceof Map<?,?> scores)) return Map.of();
            // The common single-objective case needs no hash table per evaluation.
            if (scores.size() == 1) {
                var score = scores.entrySet().iterator().next();
                if (score.getValue() instanceof Number value) return Map.of(score.getKey(), value);
            }
            return scores;
        }

        Observations summarize(long seed, int repetitions, String objective) {
            var results = new HashMap<String,Counts>();
            boolean unexpected = malformed;
            for (var instance : instances.entrySet()) {
                var counts = new Counts();
                results.put(instance.getKey(), counts);
                for (var entry : instance.getValue().entrySet()) {
                    int iteration = entry.getKey();
                    var pair = entry.getValue();
                    boolean scheduled = iteration >= 0 && iteration < repetitions;
                    boolean matchingSeed = !pair.differentSeeds && pair.seed == seed + iteration;
                    if (scheduled && matchingSeed) pair.count(counts, objective);
                    else unexpected = true;
                }
            }
            return new Observations(results, unexpected);
        }
    }

    record Observations(Map<String,Counts> results, boolean unexpected) {}

    private static final class Counts {
        long scheduled, returned, valid;
        double sota, proposal;

        void add(Counts other) {
            scheduled += other.scheduled;
            returned += other.returned;
            valid += other.valid;
            sota += other.sota;
            proposal += other.proposal;
        }

        Row row(String subset) {
            return new Row(subset, scheduled, returned, valid, returned - valid, scheduled - returned,
                    valid == 0 ? null : sota / valid, valid == 0 ? null : proposal / valid);
        }
    }

    /** Normalize worker paths against the assignment before combining any observations. */
    String add(AutoLlmCampaign.Trial trial, Observations observed, Map<String,String> aliases,
               UnaryOperator<String> local) {
        var expected = new HashSet<>(aliases.values());
        if (testing != null && !testing.equals(expected)) throw new IllegalStateException("Assignment differs from the approved comparison set");
        var normalized = new HashMap<String,Counts>();
        boolean unexpectedInstance = false;
        for (var entry : observed.results().entrySet()) {
            String id = aliases.get(local.apply(entry.getKey()));
            if (id == null || normalized.containsKey(id)) {
                unexpectedInstance = true;
                // Two journal paths for one approved input are ambiguous.
                if (id != null) normalized.put(id, null);
                continue;
            }
            normalized.put(id, entry.getValue());
        }
        var counts = record(trial.number, expected, normalized);
        if (unexpectedInstance) return "Comparison instances differ from the frozen approved set";
        if (observed.unexpected()) return "Unexpected comparison role, repetition or seed";
        if (counts.valid != counts.scheduled) return "Missing or invalid matched repetitions for the selected objective";
        return null;
    }

    void missing(int trial) {
        record(trial, testing, Map.of());
    }

    void unavailable(int trial) {
        if (!byTrial.containsKey(trial)) record(trial, null, Map.of());
    }

    private Counts record(int trial, Set<String> expected, Map<String,Counts> observed) {
        var all = new Counts();
        var retained = new Counts();
        var trivial = new Counts();
        var outside = new Counts();
        if (expected != null) for (String id : expected) {
            var counts = observed.get(id);
            if (counts == null) counts = new Counts();
            counts.scheduled = repetitions;
            all.add(counts);
            if (trivialInstances != null) {
                if (trivialInstances.contains(id)) trivial.add(counts);
                else retained.add(counts);
            }
            if (training != null && !training.contains(id)) outside.add(counts);
        }
        var rows = new ArrayList<Row>();
        append(rows, ALL, expected == null ? null : all);
        boolean classified = expected != null && trivialInstances != null;
        append(rows, RETAINED, classified ? retained : null);
        append(rows, TRIVIAL, classified ? trivial : null);
        append(rows, OUTSIDE, training == null || expected == null ? null : outside);
        byTrial.put(trial, rows);
        return all;
    }

    private void append(List<Row> rows, String subset, Counts counts) {
        rows.add(row(subset, counts));
        if (counts == null) totals.put(subset, null);
        else if (!totals.containsKey(subset)) totals.put(subset, counts);
        else if (totals.get(subset) != null) totals.get(subset).add(counts);
    }

    private static Row row(String subset, Counts counts) {
        return counts == null ? new Row(subset, null, null, null, null, null, null, null) : counts.row(subset);
    }

    Report report() {
        var rows = new ArrayList<Row>();
        for (var entry : totals.entrySet()) rows.add(row(entry.getKey(), entry.getValue()));
        return new Report(objective, rows, byTrial);
    }
}
