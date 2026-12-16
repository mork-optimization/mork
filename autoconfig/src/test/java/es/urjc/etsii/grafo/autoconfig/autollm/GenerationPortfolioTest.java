package es.urjc.etsii.grafo.autoconfig.autollm;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class GenerationPortfolioTest {
    @TempDir Path temp;

    @Test void inventoryTracksQualifiedNamesAndRemovedBaselineClasses() {
        Path baseline = temp.resolve("original.json"), check = temp.resolve("check"), turn = temp.resolve("turn");
        AutoLlmFileUtil.write(baseline, List.of("stock.Keep", "stock.Missing"));
        AutoLlmFileUtil.write(check.resolve("components.json"), List.of("stock.Keep", "other.BuildNew"));
        AutoLlmFileUtil.write(turn.resolve("write-check.json"), Map.of("verified", true));
        var declared = new GenerationTaskRunner.GeneratedComponent("expected.BuildNew", "constructive", "Build");
        AutoLlmFileUtil.write(turn.resolve("manifest.json"), new GenerationTaskRunner.Manifest(
                List.of(), List.of(), List.of(), null, List.of(), List.of(), List.of(declared), GenerationTaskRunner.Status.COMPLETE));
        var failure = assertThrows(AutoLlmFailureUtil.StageException.class, () -> GenerationPortfolio.verify(baseline, check, turn, false));
        assertEquals("GENERATION_INVENTORY_MISMATCH", failure.failure().code());
        var details = AutoLlmFileUtil.read(check.resolve("generation-verification.json"), Map.class);
        assertEquals(List.of("other.BuildNew"), details.get("undeclared"));
        assertEquals(List.of("expected.BuildNew"), details.get("missing"));
        assertEquals(List.of("stock.Missing"), details.get("removedBaseline"));
        assertEquals(false, details.get("valid"));
    }

    @Test void stockCannotHideAnAdditionOrRemoval() {
        Path baseline = temp.resolve("original.json");
        AutoLlmFileUtil.write(baseline, List.of("stock.Original"));
        AutoLlmFileUtil.write(temp.resolve("components.json"), List.of("stock.Original", "test.BuildNew"));
        assertThrows(AutoLlmFailureUtil.StageException.class, () -> GenerationPortfolio.verify(baseline, temp, null, true));
        AutoLlmFileUtil.write(temp.resolve("components.json"), List.of());
        assertThrows(AutoLlmFailureUtil.StageException.class, () -> GenerationPortfolio.verify(baseline, temp, null, true));
    }

    @Test void partialNeedsAnExplanationAndUniqueComponents() {
        AutoLlmFileUtil.write(temp.resolve("write-check.json"), Map.of("verified", true));
        var entry = new GenerationTaskRunner.GeneratedComponent("test.BuildNew", "constructive", "Build");
        for (var entries : List.of(List.of(entry), List.of(entry, entry))) {
            var manifest = new GenerationTaskRunner.Manifest(List.of(), List.of(), List.of(), null, List.of(),
                    List.of(entries.size() == 1 ? " " : "Other work pending"), entries, GenerationTaskRunner.Status.PARTIAL);
            AutoLlmFileUtil.write(temp.resolve("manifest.json"), manifest);
            var failure = assertThrows(AutoLlmFailureUtil.StageException.class, () -> GenerationTaskRunner.requireManifest(temp));
            assertEquals("GENERATION_INVALID_MANIFEST", failure.failure().code());
        }
    }
}
