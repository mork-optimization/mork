package es.urjc.etsii.grafo.autoconfig.autollm;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmCampaignService.GenerationSettings;
import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmCampaignService.Proposal;
import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmCampaignService.Review;
import es.urjc.etsii.grafo.util.InstancePathUtil;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;

import java.nio.file.*;
import java.util.*;

/** A projection of one proposal. Only the canonical proposal evidence determines its digest. */
public record AutoLlmApprovalReview(
        String id, String digest, String approvedDigest, boolean ready, String status, boolean amendment,
        String project, String commit, String reference, String objective, GenerationSettings generation,
        int trials, int previousTrials, int remainingTrials, long seed, int maxConcurrentSessions,
        int maxRepairs, int localBuilds, int readyQueueSize, int maxParameters, Integer parameterCount,
        AutoLlmConfig.Tuning tuning, long tuningMillisPerEvaluation, long totalEvaluations, double tuningHours,
        Dataset dataset, AutoLlmConfig.Comparison comparison, Long minLimitMillis, Long maxLimitMillis,
        long pairs, long solverRuns, Double comparisonHours, Map<String,Target> targets, int capacity, int queued,
        Storage storage, List<String> blockers, List<String> warnings, List<WarningCode> warningCodes, List<String> changes) {

    public enum WarningCode { PREVIOUS_REVIEW_UNAVAILABLE, STORAGE_UNKNOWN, STORAGE_RISK, OBJECTIVE_UNKNOWN }

    public record Dataset(String origin, String mode, int training, int testing, int overlap, int outsideTraining,
                          Integer screened, Integer retained, Integer trivial, Integer includedTrivial, Integer inconclusive) {}
    public record Target(boolean selected, boolean ready, boolean draining, Integer workers, String heap) {}
    public record Storage(String observedAt, String approvalLine, Location controller, Map<String,Location> workers) {}
    public record Capacity(Long availableBytes, String observedAt) {}
    public record Location(String label, AutoLlmStorageEstimate.Range additionalPeak, Capacity capacity, String assessment) {
        static Location from(AutoLlmStorageEstimate.Location site) {
            return new Location(site.label(), site.additionalPeak(), new Capacity(site.capacity().availableBytes(),
                    site.capacity().observedAt()), site.assessment());
        }
    }
    record Full(@JsonUnwrapped Proposal proposal, Map<String,Long> comparisonLimits,
                List<AutoLlmNormalization.Difference> differences, String previousReviewWarning) {}
    record Checks(List<String> blockers, Map<String,Long> limits, Integer parameters, Set<String> failedTargets) {
        Checks blocked(String message) {
            var reasons = new ArrayList<>(blockers);
            reasons.add(message);
            return new Checks(List.copyOf(reasons), limits, parameters, failedTargets);
        }

        void requireReady() {
            if (!blockers.isEmpty()) throw new IllegalStateException(String.join(" ", blockers));
        }
    }

    /** Called under the coordinator on review, approval and draft launch. Never samples disk capacity. */
    static Checks check(AutoLlmCampaign c, Proposal p, Path root) {
        var errors = new ArrayList<String>();
        if (c.status.completed() || c.status == AutoLlmCampaign.CampaignStatus.CANCELLATION_PENDING)
            errors.add("This campaign cannot accept an amendment.");
        if (!p.generation().ready()) errors.add("Set generation.model explicitly and review the revised proposal.");
        if (p.training().isEmpty() || p.testing().isEmpty()) errors.add("Training and comparison each need at least one instance.");
        if (c.config.execution().target() == AutoLlmConfig.Target.SSH && (!c.localPreparation.baselineReady || c.localPreparation.problem != null))
            errors.add("Local preparation prerequisites are not qualified. Inspect the baseline check.");
        if (c.reviewedTargets.isEmpty()) errors.add("Select at least one server.");
        Map<String,Long> limits = Map.of();
        Integer parameters = null;
        var frozen = frozenLimits(root);
        if (frozen == null)
            errors.add("Qualify the baseline before approval. Its comparison fingerprint is missing.");
        var failed = new HashSet<String>();
        for (String id : new TreeSet<>(c.reviewedTargets)) {
            var target = c.targets.get(id);
            if (target == null || target.status == AutoLlmCampaign.TargetStatus.REMOVED ||
                    target.status == AutoLlmCampaign.TargetStatus.QUALIFYING || !target.baselineReady || target.problem != null) {
                errors.add("Selected server is not qualified: " + id);
                failed.add(id);
                continue;
            }
            Path directory = root.resolve(target.directory);
            try {
                var evidence = verify(directory, target, p.testing(), p.configuration(), frozen);
                parameters = parameters == null ? evidence.parameters() : Math.max(parameters, evidence.parameters());
                var budgets = evidence.limits();
                if (!limits.isEmpty() && !limits.equals(budgets))
                    throw new IllegalStateException("selected hosts disagree on comparison limits");
                limits = budgets;
            } catch (RuntimeException e) {
                errors.add("Requalify " + id + " before approval. " + bounded(e.getMessage()));
                failed.add(id);
            }
        }
        return new Checks(List.copyOf(errors), failed.isEmpty() ? limits : Map.of(), parameters, Set.copyOf(failed));
    }

    static Integer parameterCount(Path directory) {
        Path file = directory.resolve("baseline-preflight/check/execution/check.json");
        if (!Files.isRegularFile(file)) return null;
        int count = AutoLlmFileUtil.read(file, JsonNode.class).path("parameters").asInt(-1);
        return count < 0 ? null : count;
    }

    static JsonNode frozenLimits(Path root) {
        Path fingerprint = root.resolve("control/baseline-fingerprint.json");
        if (!Files.isRegularFile(fingerprint)) return null;
        var limits = AutoLlmFileUtil.read(fingerprint, JsonNode.class).path("comparisonLimits");
        return limits.isArray() ? limits : null;
    }

    record Evidence(int parameters, Map<String,Long> limits) {}

    static Evidence verify(Path directory, AutoLlmCampaign.TargetState target, List<String> testing,
                           AutoLlmConfig configuration, JsonNode frozen) {
        Integer parameters = parameterCount(directory);
        if (parameters == null) throw new IllegalStateException("Missing baseline parameter count.");
        if (parameters > configuration.maxParameters()) throw new IllegalStateException("Baseline exceeds the configured parameter limit.");
        long explicit = configuration.comparison().timeLimitMillis();
        Path file = directory.resolve("control/comparison-time-limits.json");
        if (!Files.isRegularFile(file)) throw new IllegalStateException("Missing frozen comparison limits.");
        Map<String,Long> budgets = AutoLlmFileUtil.read(file, new TypeReference<>() {});
        var order = target.resolvedConfig == null ? testing : InstancePathUtil.list(target.resolvedConfig.comparisonPath());
        if (!order.equals(testing) || budgets.size() != order.size() || frozen != null && frozen.size() != order.size())
            throw new IllegalStateException("Comparison limits do not cover the final set.");
        for (int i = 0; i < order.size(); i++) {
            Long limit = budgets.get(order.get(i));
            if (limit == null || limit <= 0 || explicit > 0 && limit != explicit ||
                    frozen != null && limit != frozen.path(i).asLong(-1))
                throw new IllegalStateException("Missing or inconsistent comparison limit at position " + (i + 1) + ".");
        }
        return new Evidence(parameters, budgets);
    }

    static Object view(AutoLlmCampaignStore store, Review review, String previousId, String previousDigest, boolean compact) {
        var c = review.campaign();
        var p = review.details();
        var changes = AutoLlmApprovalChanges.compare(store, c.id, p.digest(), previousId, previousDigest, compact);
        if (!compact) return new Full(p, review.checks().limits(), changes.differences(), changes.warning());
        var config = p.configuration();
        var limits = review.checks().limits();
        var work = AutoLlmSummaryUtil.workload(config, config.trials(), p.testing().size(), limits.values());
        var targets = new TreeMap<String, Target>();
        int capacity = 0;
        for (var entry : c.targets.entrySet()) {
            var t = entry.getValue();
            if (t.status == AutoLlmCampaign.TargetStatus.REMOVED) continue;
            boolean selected = c.reviewedTargets.contains(entry.getKey());
            boolean ready = t.baselineReady && t.problem == null && t.status != AutoLlmCampaign.TargetStatus.QUALIFYING
                    && !review.checks().failedTargets().contains(entry.getKey());
            boolean draining = c.status != AutoLlmCampaign.CampaignStatus.DRAFT && t.draining;
            if (selected && ready && !draining) capacity++;
            String heap = t.definition.heap() == null ? config.execution().heap() : t.definition.heap();
            if (t.resolvedConfig != null) heap = t.resolvedConfig.execution().heap();
            targets.put(entry.getKey(), new Target(selected, ready, draining, t.host == null ? null : t.host.effectiveWorkers(), displayHeap(heap)));
        }
        int remaining = p.storage().remainingTrials();
        capacity = Math.min(capacity, remaining);
        var warnings = new LinkedHashMap<WarningCode, String>();
        if (changes.warning() != null) warnings.put(WarningCode.PREVIOUS_REVIEW_UNAVAILABLE, changes.warning());
        var storage = p.storage();
        var workers = new TreeMap<String,Location>();
        var unknown = new ArrayList<String>();
        var risk = new ArrayList<String>();
        for (var entry : storage.workers().entrySet()) workers.put(entry.getKey(), Location.from(entry.getValue()));
        var disk = new Storage(storage.observedAt(), storage.approvalLine(), Location.from(storage.controller()), workers);
        var sites = new LinkedHashMap<String,Location>();
        sites.put("controller", disk.controller());
        sites.putAll(workers);
        for (var entry : sites.entrySet()) {
            if (entry.getValue().assessment().equals("UNKNOWN")) unknown.add(entry.getKey());
            if (entry.getValue().assessment().equals("MAY_NOT_FIT")) risk.add(entry.getKey());
        }
        if (!unknown.isEmpty()) warnings.put(WarningCode.STORAGE_UNKNOWN, "Free space unknown on " + String.join(", ", unknown) + ".");
        if (!risk.isEmpty()) warnings.put(WarningCode.STORAGE_RISK, "Storage may be insufficient on " + String.join(", ", risk) + " with 20% headroom.");
        var counts = AutoLlmFinalScope.counts(p.screening(), p.testing());
        String origin = c.screeningPath != null ? "Screening" : "Supplied";
        if (p.datasetOrigin() instanceof Map<?,?> sources) {
            for (var source : sources.values()) if (source instanceof Map<?,?> data && data.containsKey("selectionId")) origin = "Dataset library";
        }
        var dataset = new Dataset(origin, counts.mode(), p.training().size(), p.testing().size(), p.overlap(),
                p.testing().size() - p.overlap(), counts.screened(), counts.retained(), counts.trivial(), counts.includedTrivial(), counts.inconclusive());
        Path root = store.directory(c.id);
        String reference = AutoLlmFileUtil.read(root.resolve("control/sota.json"), JsonNode.class).path("$component").asString("SOTA");
        String objective = "Unknown";
        try {
            var selection = AutoLlmPortableReport.selection(c, root, null);
            if (selection.objective() != null) objective = selection.mode() + " " + selection.objective();
        } catch (IllegalStateException e) {
            warnings.put(WarningCode.OBJECTIVE_UNKNOWN, bounded(e.getMessage()));
        }
        if (objective.equals("Unknown")) warnings.putIfAbsent(WarningCode.OBJECTIVE_UNKNOWN, "No unambiguous objective and direction in the saved metadata.");
        var prep = config.preparation();
        var blockers = review.checks().blockers();
        return new AutoLlmApprovalReview(c.id, p.digest(), p.approvedDigest(), blockers.isEmpty(), c.status.name(),
                c.status != AutoLlmCampaign.CampaignStatus.DRAFT, config.project().artifact(), c.baselineCommit, reference,
                objective, p.generation(), config.trials(), c.config.trials(), remaining, config.seed(),
                p.generation().stockControl() ? 0 : config.generation().maxConcurrentSessions(),
                p.generation().stockControl() ? 0 : prep.maxRepairs(), prep.localBuilds(), prep.readyQueueSize(),
                config.maxParameters(), review.checks().parameters(), config.tuning(), work.tuningMillis(), work.totalEvaluations(),
                work.tuningHours(), dataset, config.comparison(), limits.isEmpty() ? null : Collections.min(limits.values()),
                limits.isEmpty() ? null : Collections.max(limits.values()), work.pairs(), work.solverRuns(), work.comparisonHours(),
                targets, capacity, remaining - capacity, disk, blockers, List.copyOf(warnings.values()), List.copyOf(warnings.keySet()), changes.lines());
    }

    static String bounded(String value) {
        if (value == null) return "Unavailable";
        return value.substring(0, Math.min(value.length(), 180)).replaceAll("[\\p{Cntrl}]+", " ") + (value.length() > 180 ? "…" : "");
    }

    private static String displayHeap(String value) {
        String heap = AutoLlmNormalization.heap(value);
        if (heap == null || !heap.matches("[1-9][0-9]*k")) return heap;
        long kib = Long.parseLong(heap.substring(0, heap.length() - 1));
        if (kib % 1048576 == 0) return kib / 1048576 + " GiB";
        if (kib % 1024 == 0) return kib / 1024 + " MiB";
        return kib + " KiB";
    }

    private static String seconds(long millis) {
        return java.math.BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString() + " s";
    }
    private static String number(long value) { return String.format(Locale.US, "%,d", value); }
    private static String quantity(int count, String noun) { return count + " " + noun + (count == 1 ? "" : "s"); }

    /** Terminal and chat clients can relay this directly, including when stdin is closed. */
    @JsonProperty("text")
    public String text() {
        var lines = new ArrayList<String>();
        lines.add("Mork AutoLLM  " + id + "  " + status);
        lines.add("SHA-256  " + digest);
        lines.add(bounded(project) + " @ " + commit.substring(0, Math.min(12, commit.length())));
        lines.add("Reference  " + bounded(reference) + " · " + bounded(objective));
        for (var change : changes) lines.add("Change     " + change);
        if (generation.stockControl()) lines.add("Generate   " + generation.approvalLine());
        else {
            lines.add("Generate   " + generation.agent() + " / " + (generation.ready() ? bounded(generation.model()) : "MODEL REQUIRED") +
                    " / " + (generation.reasoningEffort() == null ? "default effort (unpinned)" : bounded(generation.reasoningEffort()) + " effort"));
            lines.add("           Generation and repairs share the model. Provider inherited, no fallback.");
        }
        lines.add("Study      " + quantity(trials, "independent trial") + ", seed " + seed);
        if (amendment && trials != previousTrials) lines.add("Amendment  " + previousTrials + " to " + trials + " trials (+" + (trials - previousTrials) + "), " + remainingTrials + " remaining");
        String generatorLimits = generation.stockControl() ? "" : quantity(maxConcurrentSessions, "session") + ", " + quantity(maxRepairs, "repair") + "/trial, ";
        lines.add("Limits     " + generatorLimits + quantity(localBuilds, "build") + ", queue " + readyQueueSize);
        lines.add("Tuning     " + number(tuning.evaluations()) + " irace evaluations/trial, " + number(totalEvaluations) + " total");
        lines.add("           " + seconds(tuningMillisPerEvaluation) + " each, skip " + seconds(tuning.ignoreInitialMillis()) +
                ", score " + seconds(tuning.intervalDurationMillis()) + (tuning.logScaleArea() ? " (log AUC)" : " (linear AUC)"));
        lines.add("Cases      " + dataset.origin() + " · " + dataset.training() + " training, " + dataset.testing() + " final");
        lines.add("           " + dataset.overlap() + " shared, " + dataset.outsideTraining() + " outside training");
        if (dataset.screened() != null) {
            lines.add("Screening  " + dataset.screened() + " screened, " + dataset.retained() + " retained, " + dataset.inconclusive() + " inconclusive");
            lines.add("Trivial    " + dataset.includedTrivial() + " of " + dataset.trivial() + " included in finals");
            if ("CUSTOM".equals(dataset.mode())) lines.add("           Custom selection. Inspect membership and exclusions in details.");
        } else lines.add("Screening  Classification unknown. Preserve the supplied selection.");
        String limit = minLimitMillis == null ? "unresolved" : seconds(minLimitMillis) +
                (minLimitMillis.equals(maxLimitMillis) ? "" : " to " + seconds(maxLimitMillis));
        lines.add("Final      " + comparison.repetitions() + " shared seeds/case, " + limit + " per solver");
        lines.add("           " + (comparison.timeLimitMillis() > 0 ? "Explicit limit" : "Application calculator") + ", winner vs reference on same host");
        lines.add("Work       " + number(pairs) + " pairs, " + number(solverRuns) + " final solver runs");
        int selected = 0;
        var groups = new LinkedHashMap<String,List<String>>();
        for (var entry : targets.entrySet()) {
            var target = entry.getValue();
            if (!target.selected()) continue;
            selected++;
            String group = (target.ready() ? target.draining() ? "draining" : "ready" : "unqualified") +
                    ", workers " + Objects.toString(target.workers(), "unknown") + ", heap " + Objects.toString(target.heap(), "unknown");
            groups.computeIfAbsent(group, _ -> new ArrayList<>()).add(entry.getKey());
        }
        lines.add("Hosts      " + selected + " selected, up to " + quantity(capacity, "trial") + " at once, " + queued + " queued");
        for (var entry : groups.entrySet()) {
            lines.add("           " + entry.getKey());
            var row = new StringJoiner(", ");
            for (String id : entry.getValue()) {
                if (row.length() > 0 && row.length() + id.length() > 61) {
                    lines.add("             " + row);
                    row = new StringJoiner(", ");
                }
                row.add(id);
            }
            lines.add("             " + row);
        }
        lines.add("Disk       Estimated additional peak / available · " + storage.observedAt());
        lines.add(diskLine("controller", storage.controller()));
        for (var entry : storage.workers().entrySet()) lines.add(diskLine(entry.getKey(), entry.getValue()));
        for (String warning : warnings) lines.add("Warning    " + warning);
        for (String blocker : blockers) lines.add("Blocked    " + blocker);
        if (ready) {
            if (digest.equals(approvedDigest)) lines.add("Already approved. Check campaign state before starting.");
            else if (!amendment) lines.add("Awaiting approval to launch " + quantity(trials, "trial") + " on " + quantity(selected, "selected host") + ".");
            else lines.add("Awaiting amendment approval. An active campaign may dispatch work immediately.");
        }
        return String.join("\n", lines);
    }

    private static String diskLine(String label, Location location) {
        double gib = 1L << 30;
        var bytes = location.capacity().availableBytes();
        return String.format(Locale.ROOT, "           %s %.2f–%.2f GiB / %s", label,
                location.additionalPeak().lowBytes() / gib, location.additionalPeak().highBytes() / gib,
                bytes == null ? "unknown" : String.format(Locale.ROOT, "%.2f GiB free", bytes / gib));
    }
}
