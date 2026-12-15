package es.urjc.etsii.grafo.autoconfig.autollm;

import tools.jackson.databind.JsonNode;
import java.nio.file.*;
import java.util.*;

/** Compare the explicitly displayed revisions, never a mutable "latest" file or live capacity samples. */
record AutoLlmApprovalChanges(List<String> lines, List<AutoLlmNormalization.Difference> differences, String warning) {
    private static final int MAX_CHANGES = 16;
    static AutoLlmApprovalChanges compare(AutoLlmCampaignStore store, String id, String digest,
                                           String previousId, String previousDigest, boolean compact) {
        if (previousDigest == null || id.equals(previousId) && digest.equals(previousDigest))
            return new AutoLlmApprovalChanges(List.of(), List.of(), null);
        Path previous = store.directory(previousId).resolve("control/proposals/" + previousDigest + ".json");
        if (!Files.isRegularFile(previous))
            return new AutoLlmApprovalChanges(List.of(), List.of(), "Previous review unavailable. Inspect the complete proposal.");
        JsonNode before = AutoLlmFileUtil.read(previous, JsonNode.class);
        JsonNode after = AutoLlmFileUtil.read(store.directory(id).resolve("control/proposals/" + digest + ".json"), JsonNode.class);
        if (!compact) return new AutoLlmApprovalChanges(List.of(), AutoLlmNormalization.diff(before, after), null);
        var lines = new ArrayList<String>();
        if (!previousId.equals(id)) lines.add("Replaces campaign " + previousId);
        if (!before.path("source").equals(after.path("source"))) lines.add("Baseline commit changed");
        membership(lines, "Training", before.path("training"), after.path("training"));
        membership(lines, "Final", before.path("testing"), after.path("testing"));
        var oldHosts = selected(before);
        var newHosts = selected(after);
        if (!oldHosts.equals(newHosts)) lines.add("Hosts " + shortText(oldHosts) + " → " + shortText(newHosts));
        else if (!before.path("targets").equals(after.path("targets"))) lines.add("Target definitions or allocation changed");
        var oldSettings = before.path("configuration");
        var newSettings = after.path("configuration");
        long oldPairs = pairs(oldSettings, before.path("testing").size());
        long newPairs = pairs(newSettings, after.path("testing").size());
        if (oldPairs != newPairs) {
            long delta = newPairs - oldPairs;
            lines.add(String.format(Locale.US, "%+,d pairs, %+,d final solver runs", delta, Math.multiplyExact(delta, 2)));
        }
        for (var difference : AutoLlmNormalization.diff(oldSettings, newSettings)) {
            var field = difference.path();
            if (Set.of("trainingPath", "comparisonPath", "sotaFile", "initialConfigurationsFile").contains(field)) continue;
            // Do not echo arbitrary prompts, shell arguments or environment values in the compact output.
            if (sensitive(field))
                lines.add("Additional configuration changed. See details.");
            else lines.add(AutoLlmApprovalReview.bounded(field) + " " + shortText(difference.reviewed()) + " → " + shortText(difference.current()));
            if (lines.size() >= MAX_CHANGES) {
                lines.add("See full details for all changes.");
                break;
            }
        }
        if (!before.path("seeds").equals(after.path("seeds"))) lines.add("Reference or initial configurations changed");
        if (!before.path("prompt").equals(after.path("prompt"))) lines.add("Generation prompt changed");
        if (!before.path("canonical").equals(after.path("canonical"))) lines.add("Frozen inputs or baseline evidence changed");
        if (lines.isEmpty()) lines.add("Proposal evidence changed. Inspect full details.");
        return new AutoLlmApprovalChanges(lines, List.of(), null);
    }

    /** A conflict must stay small even when a new dataset reorders thousands of inputs. */
    static List<AutoLlmNormalization.Difference> conflictPreview(List<AutoLlmNormalization.Difference> changes) {
        var result = new ArrayList<AutoLlmNormalization.Difference>();
        for (var change : changes) {
            if (result.size() == MAX_CHANGES) break;
            if (!sensitive(change.path()) && change.path().length() <= 180 &&
                    smallValue(change.reviewed()) && smallValue(change.current())) result.add(change);
        }
        return result;
    }

    private static boolean sensitive(String field) {
        return field.contains("environment") || field.contains("prompt") || field.contains("Arguments") || field.contains("buildCommand");
    }

    private static boolean smallValue(JsonNode value) {
        return !value.isContainer() && value.asString("").length() <= 180;
    }

    private static long pairs(JsonNode config, int size) {
        return Math.multiplyExact(Math.multiplyExact(config.path("trials").asLong(), size), config.path("comparison").path("repetitions").asLong());
    }
    private static String shortText(Object value) {
        if (value instanceof JsonNode node && node.isContainer()) return "(see details)";
        return AutoLlmApprovalReview.bounded(value instanceof JsonNode node ? node.asString("unset") : value.toString());
    }
    private static Set<String> selected(JsonNode evidence) {
        var ids = new TreeSet<String>();
        for (var item : evidence.path("targets").properties()) if (item.getValue().path("selected").asBoolean()) ids.add(item.getKey());
        return ids;
    }
    private static void membership(List<String> lines, String label, JsonNode before, JsonNode after) {
        if (before.equals(after)) return;
        var oldSet = new HashSet<String>();
        for (var input : before) oldSet.add(input.asString());
        var retained = new HashSet<String>();
        for (var input : after) if (oldSet.contains(input.asString())) retained.add(input.asString());
        var common = new ArrayDeque<String>();
        for (var input : before) if (retained.contains(input.asString())) common.add(input.asString());
        boolean reordered = false;
        for (var input : after) if (retained.contains(input.asString()) && !input.asString().equals(common.poll())) {
            reordered = true;
            break;
        }
        lines.add(label + " " + before.size() + " → " + after.size() + " (" + (after.size() - retained.size()) +
                " added, " + (before.size() - retained.size()) + " removed" + (reordered ? ", order changed" : "") + ")");
    }
}
