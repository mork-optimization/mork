package es.urjc.etsii.grafo.autoconfig.autollm;

import java.nio.file.Path;
import java.util.*;

import static es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFailureUtil.Category.INTEGRITY;

/** Compared against the unfiltered inventory of the built trial, independent of the winner. */
public record GenerationPortfolio(Status status, int count) {
    public enum Status { COMPLETE, PARTIAL, STOCK_CONTROL }

    static GenerationPortfolio verify(Path baseline, Path check, Path turn, boolean stockControl) {
        var original = components(baseline);
        var actual = components(check.resolve("components.json"));
        var removed = new TreeSet<>(original);
        removed.removeAll(actual);
        actual.removeAll(original);
        var declared = new TreeSet<String>();
        Status status = Status.STOCK_CONTROL;
        if (!stockControl) {
            if (turn == null)
                throw AutoLlmFailureUtil.error(INTEGRITY, "GENERATION_WRITE_UNVERIFIED", "Missing generation evidence. Resume generation.", check);
            var manifest = GenerationTaskRunner.requireManifest(turn);
            status = manifest.generationStatus() == GenerationTaskRunner.Status.PARTIAL ? Status.PARTIAL : Status.COMPLETE;
            for (var entry : manifest.generatedComponents()) declared.add(entry.className());
        }
        Path evidence = check.resolve("generation-verification.json");
        var missing = new TreeSet<>(declared);
        missing.removeAll(actual);
        var undeclared = new TreeSet<>(actual);
        undeclared.removeAll(declared);
        boolean valid = removed.isEmpty() && missing.isEmpty() && undeclared.isEmpty() && (stockControl || !actual.isEmpty());
        AutoLlmFileUtil.write(evidence, Map.of("valid", valid, "status", status, "added", actual, "missing", missing,
                "undeclared", undeclared, "removedBaseline", removed));
        if (!valid)
            throw AutoLlmFailureUtil.error(INTEGRITY, "GENERATION_INVENTORY_MISMATCH",
                    "Compiled inventory differs from the approved experiment or generation manifest. Added " + actual.size()
                            + ", missing " + missing.size() + ", undeclared " + undeclared.size()
                            + ", removed baseline " + removed.size() + ". Inspect " + evidence, evidence);
        return new GenerationPortfolio(status, actual.size());
    }

    private static Set<String> components(Path file) {
        return new TreeSet<>(Arrays.asList(AutoLlmFileUtil.read(file, String[].class)));
    }
}
