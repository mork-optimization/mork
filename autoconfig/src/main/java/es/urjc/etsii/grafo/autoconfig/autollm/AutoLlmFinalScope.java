package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmCampaignService.DatasetSelection;
import es.urjc.etsii.grafo.autoconfig.autollm.execution.AutoLlmExecutionService;
import es.urjc.etsii.grafo.autoconfig.screening.RemoteScreeningService;
import es.urjc.etsii.grafo.autoconfig.screening.ScreeningData;
import es.urjc.etsii.grafo.util.InstancePathUtil;
import tools.jackson.core.type.TypeReference;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** A reversible edit of a draft's final comparison, independent of screening publication. */
public final class AutoLlmFinalScope {
    private AutoLlmFinalScope() {}

    public record Preview(String id, String digest, boolean includeTrivial, boolean available, String reason, String mode,
                          Integer training, Integer comparison, Integer proposedComparison, Integer overlap, Integer proposedOverlap,
                          Integer trivial, Integer includedTrivial, int eligible, int restorable, int added, int removed,
                          long deltaPairs, long deltaSolverRuns) {}

    public record Counts(Integer screened, Integer retained, Integer trivial, Integer inconclusive, Integer includedTrivial, String mode) {}
    private static final Counts UNKNOWN = new Counts(null, null, null, null, null, "UNKNOWN");

    /** The caller supplies the same local identities that were included in the proposal digest. */
    public static Counts counts(Object screening, List<String> testing) {
        return countMembers(decisions(screening), testing);
    }

    static Map<String, ScreeningData.Decision> decisions(Object screening) {
        if (!(screening instanceof Map<?, ?> data)) return Map.of();
        if (data.get("screening") instanceof Map<?, ?> nested) data = nested;
        if (!(data.get("decisions") instanceof List<?> decisions) || decisions.isEmpty()) return Map.of();
        var inputs = new HashMap<String, ScreeningData.Decision>();
        for (var item : decisions) {
            var decision = item instanceof ScreeningData.Decision d ? d : AutoLlmFileUtil.JSON.convertValue(item, ScreeningData.Decision.class);
            if (decision == null || inputs.put(decision.instance(), decision) != null) return Map.of();
        }
        return inputs;
    }

    private static Counts countMembers(Map<String, ScreeningData.Decision> decisions, List<String> testing) {
        var members = new HashSet<>(testing);
        if (decisions.isEmpty() || !decisions.keySet().containsAll(members)) return UNKNOWN;
        int trivial = 0, inconclusive = 0, included = 0;
        for (var entry : decisions.entrySet()) {
            switch (entry.getValue().classification()) {
                case "TRIVIAL" -> {
                    trivial++;
                    if (members.contains(entry.getKey())) included++;
                }
                case "INCONCLUSIVE" -> inconclusive++;
                case "RETAINED" -> { }
                case null, default -> { return UNKNOWN; }
            }
        }
        int retained = decisions.size() - trivial;
        String mode = "CUSTOM";
        if (members.size() == retained && included == 0) mode = "RETAINED";
        else if (members.size() == decisions.size()) mode = "INCLUDED";
        return new Counts(decisions.size(), retained, trivial, inconclusive, included, mode);
    }

    // Kept in dataset-decisions.json, where the existing proposal digest covers the exact selection.
    // Only the server can assign additions to this option. Manual row edits cannot inject undo history.
    record Evidence(boolean includeTrivial, String proposalSha256, Set<String> additions, Set<String> manualExclusions) {}
    record Saved(List<String> training, List<String> testing, Map<String, String> excluded, Evidence finalScope) {
        Saved(DatasetSelection selection, Evidence scope) {
            this(selection.training(), selection.testing(), selection.excluded(), scope);
        }
    }
    record Plan(Preview preview, DatasetSelection selection, Evidence evidence) {}

    static Saved saved(Path root) {
        Path file = root.resolve("control/dataset-decisions.json");
        return Files.isRegularFile(file) ? AutoLlmFileUtil.read(file, Saved.class) : null;
    }

    /** A manual removal stays excluded even when it reuses the original screening reason. */
    static Saved manualEdit(Path root, AutoLlmCampaign draft, DatasetSelection selection) {
        var previous = saved(root);
        var training = InstancePathUtil.list(draft.config.trainingPath());
        var testing = InstancePathUtil.list(draft.config.comparisonPath());
        if (selection.training().equals(training) && selection.testing().equals(testing)) {
            boolean unchanged;
            if (previous != null) unchanged = selection.excluded().equals(previous.excluded());
            else if (draft.screeningPath == null) unchanged = selection.excluded().isEmpty();
            else unchanged = selection.equals(plan(root, draft, false).selection());
            if (unchanged) return null;
        }
        if (draft.screeningPath == null) return new Saved(selection, null);
        var history = previous == null ? null : previous.finalScope();
        var members = new HashSet<>(testing);
        members.addAll(training);
        var manual = new TreeSet<String>();
        for (var path : selection.excluded().keySet()) {
            if (members.contains(path) || history != null && history.manualExclusions().contains(path)
                    || previous != null && !Objects.equals(previous.excluded().get(path), selection.excluded().get(path))) manual.add(path);
        }
        var additions = new TreeSet<String>();
        if (history != null) {
            additions.addAll(history.additions());
            additions.retainAll(new HashSet<>(selection.testing()));
            additions.removeAll(new HashSet<>(selection.training()));
        }
        String hash = AutoLlmFileUtil.hash(Path.of(draft.screeningPath).resolve("proposal/proposal.json"));
        return new Saved(selection, new Evidence(!additions.isEmpty(), hash, additions, manual));
    }

    static Plan plan(Path root, AutoLlmCampaign draft, boolean include) {
        Integer training = null, comparison = null, overlap = null;
        try {
            var train = InstancePathUtil.list(draft.config.trainingPath());
            var test = InstancePathUtil.list(draft.config.comparisonPath());
            training = train.size();
            comparison = test.size();
            var shared = new HashSet<>(train);
            shared.retainAll(new HashSet<>(test));
            overlap = shared.size();
            if (train.isEmpty() || test.isEmpty()) throw new IllegalStateException("Training and comparison must both be nonempty");
            if (draft.screeningPath == null) throw new IllegalStateException("This selection has no verified screening pool. Its existing membership is preserved.");
            return propose(root, draft, include, train, test, overlap);
        } catch (RuntimeException e) {
            String reason = switch (e) {
                case IllegalStateException error -> error.getMessage();
                case ArithmeticException overflow -> "The projected comparison exceeds the supported solver run count.";
                default -> "Original screening evidence or inputs are missing or unreadable.";
            };
            return new Plan(new Preview(draft.id, "", include, false, reason, "UNKNOWN", training, comparison, comparison,
                    overlap, overlap, null, null, 0, 0, 0, 0, 0, 0), null, null);
        }
    }

    private static Plan propose(Path root, AutoLlmCampaign draft, boolean include, List<String> train, List<String> test, int overlap) {
        Path source = Path.of(draft.screeningPath), file = source.resolve("proposal/proposal.json");
        var screening = AutoLlmFileUtil.read(file, ScreeningData.Proposal.class);
        if (screening.splitFailure() != null || screening.trainingCount() <= 0 || screening.testingCount() <= 0)
            throw new IllegalStateException("Screening did not produce a usable training and comparison split.");
        var pool = InstancePathUtil.list(source.resolve("control/original.index").toString());
        var decisions = verifiedDecisions(root, source, screening, pool);
        var counts = countMembers(decisions, test);
        if (counts == UNKNOWN || !decisions.keySet().containsAll(train))
            throw new IllegalStateException("The selected instances do not match the screening evidence.");
        if (counts.retained() == 0) throw new IllegalStateException("All cases are trivial. A final-only edit cannot create a training set.");
        var previous = saved(root);
        var history = previous == null ? null : previous.finalScope();
        String hash = AutoLlmFileUtil.hash(file);
        if ((previous != null && (!train.equals(previous.training()) || !test.equals(previous.testing())))
                || (history != null && !hash.equals(history.proposalSha256())))
            throw new IllegalStateException("The screening or saved selection has changed.");

        var training = new HashSet<>(train);
        var comparison = new LinkedHashSet<>(test);
        var exclusions = new LinkedHashMap<String, String>();
        var manual = history == null ? Set.<String>of() : new TreeSet<>(history.manualExclusions());
        var restored = new LinkedHashSet<String>();
        var eligible = new LinkedHashSet<String>();
        for (var path : pool) {
            if (training.contains(path)) continue;
            var decision = decisions.get(path);
            if (comparison.contains(path)) {
                if (history != null && history.additions().contains(path) && "TRIVIAL".equals(decision.classification())) restored.add(path);
                continue;
            }
            String reason = previous == null ? decision.reason() : previous.excluded().get(path);
            if (reason == null || reason.isBlank()) throw new IllegalStateException("An exclusion reason is missing.");
            exclusions.put(path, reason);
            if ("TRIVIAL".equals(decision.classification()) && reason.equals(decision.reason()) && !manual.contains(path)) eligible.add(path);
        }
        int added = include ? eligible.size() : 0;
        int removed = include ? 0 : restored.size();
        if (include) {
            comparison.addAll(eligible);
            for (var path : eligible) exclusions.remove(path);
        } else {
            comparison.removeAll(restored);
            for (var path : restored) exclusions.put(path, decisions.get(path).reason());
        }
        if (comparison.isEmpty()) throw new IllegalStateException("The final comparison would be empty.");
        var additions = new TreeSet<String>();
        if (include) {
            additions.addAll(restored);
            additions.addAll(eligible);
        }
        var evidence = new Evidence(include, hash, additions, manual);
        var selection = new DatasetSelection(train, List.copyOf(comparison), exclusions);
        String aliases = AutoLlmFileUtil.hash(source.resolve("data/original-inputs.json"));
        String digest = AutoLlmFileUtil.canonicalHash(List.of(draft.id, draft.config, test, pool, aliases, selection, evidence));
        long pairs = Math.multiplyExact(Math.multiplyExact((long) draft.config.trials(), draft.config.comparison().repetitions()), added - removed);
        boolean available = added + removed > 0;
        String reason = null;
        if (!available) reason = include ? "No verified trivial exclusions are available to add." : "This option has no additions to undo.";
        var preview = new Preview(draft.id, digest, include, available, reason, counts.mode(), train.size(), test.size(),
                comparison.size(), overlap, overlap, counts.trivial(), counts.includedTrivial(), eligible.size(), restored.size(),
                added, removed, pairs, Math.multiplyExact(2L, pairs));
        return new Plan(preview, selection, evidence);
    }

    /** Check the frozen mirrored payloads, including archive members, without contacting the screening host. */
    private static Map<String, ScreeningData.Decision> verifiedDecisions(Path root, Path source, ScreeningData.Proposal proposal, List<String> pool) {
        Path directory = source.resolve("proposal");
        var origin = AutoLlmFileUtil.read(root.resolve("control/dataset-origin.json"), new TypeReference<Map<String, Map<String, Object>>>() {});
        var recorded = origin.get(directory.toString());
        if (recorded == null || !Objects.equals(recorded.get("proposal.json"), AutoLlmFileUtil.read(directory.resolve("proposal.json"), Object.class)))
            throw new IllegalStateException("The screening proposal no longer matches the draft's recorded origin.");
        var prep = AutoLlmFileUtil.read(source.resolve("remote-screening.json"), RemoteScreeningService.Preparation.class);
        var local = AutoLlmExecutionService.localPaths(prep.config(), source);
        var decisions = new HashMap<String, ScreeningData.Decision>();
        for (var decision : proposal.instances()) {
            if (decisions.put(local.apply(decision.instance()), decision) != null)
                throw new IllegalStateException("Duplicate screening decision.");
        }
        Path file = directory.resolve("manifest.json");
        if (!AutoLlmFileUtil.hash(file).equals(proposal.files().get("manifest.json")))
            throw new IllegalStateException("Screening input manifest changed.");
        var manifest = AutoLlmFileUtil.read(file, ScreeningData.Manifest.class);
        var hashes = new HashMap<String, String>();
        for (var input : manifest.inputs()) hashes.put(local.apply(input.path()), input.sha256());
        var originals = AutoLlmFileUtil.read(source.resolve("data/original-inputs.json"), new TypeReference<Map<String, ScreeningData.Input>>() {});
        var members = new HashSet<>(pool);
        if (members.size() != pool.size() || !members.equals(decisions.keySet()) || !members.equals(hashes.keySet())
                || !manifest.fingerprint().equals(proposal.fingerprint()) || originals.size() != members.size())
            throw new IllegalStateException("Screening evidence is incomplete or does not match the original pool.");
        for (var input : originals.values()) {
            if (!members.remove(input.path()) || !input.sha256().equals(hashes.get(input.path()))
                    || !input.sha256().equals(AutoLlmFileUtil.inputHash(input.path())))
                throw new IllegalStateException("A screening input has changed since screening.");
        }
        return decisions;
    }
}
