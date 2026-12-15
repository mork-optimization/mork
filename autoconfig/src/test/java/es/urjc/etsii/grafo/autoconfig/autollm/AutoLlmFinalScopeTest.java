package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmCampaignService.DatasetSelection;
import es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadPathUtil;
import es.urjc.etsii.grafo.autoconfig.screening.RemoteScreeningService;
import es.urjc.etsii.grafo.autoconfig.screening.ScreeningData;
import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.util.InstancePathUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutoLlmFinalScopeTest {
    @TempDir Path temp;
    Path source;
    AutoLlmCampaignService service;
    AutoLlmCampaignStore store;
    String retained, inconclusive, easy, zipped;

    @AfterEach void close() {
        if (service != null) service.close();
    }

    /** A local or mirrored SSH screening. The order of screening decisions differs from original input order. */
    private AutoLlmCampaign draft(boolean remote, boolean noTrivial, String failure) throws Exception {
        Path repo = temp.toRealPath();
        Files.createDirectory(repo.resolve(".git"));
        source = Files.createDirectory(repo.resolve("screening"));
        var data = Files.createDirectories(source.resolve("data"));
        retained = Files.writeString(data.resolve("hard.txt"), "hard").toString();
        inconclusive = Files.writeString(data.resolve("unknown.txt"), "unknown").toString();
        easy = Files.writeString(data.resolve("easy.txt"), "easy").toString();
        try (var zip = new ZipOutputStream(Files.newOutputStream(data.resolve("archive.zip")))) {
            zip.putNextEntry(new ZipEntry("nested/case.txt"));
            zip.write(1);
        }
        zipped = data.resolve("archive.zip") + "!nested/case.txt";
        var original = List.of(zipped, retained, easy, inconclusive);
        Files.write(Files.createDirectory(source.resolve("control")).resolve("original.index"), original);
        var proposal = Files.createDirectory(source.resolve("proposal"));
        Path train = Files.write(proposal.resolve("proposed-train.index"), List.of(inconclusive));
        Path test = Files.write(proposal.resolve("proposed-test.index"), noTrivial ? original : List.of(inconclusive, retained));
        Path sota = Files.writeString(repo.resolve("sota.json"), "{\"$component\":\"Fixture\"}");
        var project = new AutoLlmConfig.Project(repo.toString(), "fixed", List.of("build"), null, null);
        var config = new AutoLlmConfig(project, repo.resolve("campaigns").toString(), 10, null, null, sota.toString(),
                null, train.toString(), test.toString(), null, null, null, null, null);
        var screening = config;
        if (remote) {
            var server = new AutoLlmConfig.Server("fixture", "fixture", "/remote", "java", null, null, null, null);
            var execution = new AutoLlmConfig.Execution(null, null, null, null, null, null, null, null, null,
                    AutoLlmConfig.Target.SSH, new AutoLlmConfig.Ssh("fixture", null, List.of(server), null));
            screening = new AutoLlmConfig(project, config.workspace(), null, null, null, null, null, null, null,
                    null, null, null, null, execution);
        }
        AutoLlmFileUtil.write(source.resolve("remote-screening.json"), new RemoteScreeningService.Preparation(
                "fixed", "project.jar", "hash", "hash", screening, null, List.of(), 1234L, "fixture", .15, "pool", null));
        var decisions = new ArrayList<ScreeningData.Decision>();
        var inputs = new ArrayList<ScreeningData.Input>();
        var aliases = new LinkedHashMap<String, ScreeningData.Input>();
        for (String token : original.reversed()) {
            String encoded = remote ? WorkloadPathUtil.translate(token, source.toString(), WorkloadPathUtil.remoteRoot(screening, source)) : token;
            String hash = AutoLlmFileUtil.inputHash(token);
            aliases.put("original-" + aliases.size(), new ScreeningData.Input(token, hash));
            inputs.add(new ScreeningData.Input(encoded, hash));
            String label = token.equals(inconclusive) ? "INCONCLUSIVE" : token.equals(retained) || noTrivial ? "RETAINED" : "TRIVIAL";
            decisions.add(new ScreeningData.Decision(encoded, label, null, null, 0, 0, 0, "screened"));
        }
        AutoLlmFileUtil.write(data.resolve("original-inputs.json"), aliases);
        Path manifest = proposal.resolve("manifest.json");
        AutoLlmFileUtil.write(manifest, new ScreeningData.Manifest(3, "id", null, 0L, "fixture", .15, "cost",
                null, Map.of(), inputs, "hash", "hash", List.of(), "fixture"));
        AutoLlmFileUtil.write(proposal.resolve("proposal.json"), new ScreeningData.Proposal("id", "PENDING_REVIEW",
                decisions, Map.of("manifest.json", AutoLlmFileUtil.hash(manifest)), 1, noTrivial ? 4 : 2, failure));
        store = new AutoLlmCampaignStore(config);
        service = new AutoLlmCampaignService(config, store, mock(AutoLlmProcessRunner.class), mock(GenerationTaskRunner.class),
                mock(AutoLlmReportService.class), new InstanceConfiguration());
        return service.create(config);
    }

    @Test void mirroredScreeningIsReversibleBeforeQualificationAndBoundToTheExactPreview() throws Exception {
        var draft = draft(true, false, null);
        var preview = service.finalScope(draft.id, true);
        assertTrue(preview.available(), preview.reason());
        assertEquals("RETAINED", preview.mode());
        assertEquals(2, preview.eligible());
        assertEquals(4, preview.proposedComparison());
        assertEquals(1, preview.proposedOverlap());
        assertEquals(600, preview.deltaPairs());
        assertEquals(1200, preview.deltaSolverRuns());
        assertThrows(IllegalArgumentException.class, () -> service.applyFinalScope(draft.id, false, preview.digest()));
        assertThrows(IllegalArgumentException.class, () -> service.applyFinalScope(draft.id, true, "a".repeat(64)));
        var replacement = service.applyFinalScope(draft.id, true, preview.digest());
        assertNotEquals(draft.id, replacement.id);
        assertNull(replacement.baselineCommit);
        assertNull(replacement.approvedProposal);
        assertEquals(List.of(inconclusive), InstancePathUtil.list(replacement.config.trainingPath()));
        assertEquals(List.of(inconclusive, retained, zipped, easy), InstancePathUtil.list(replacement.config.comparisonPath()));
        assertEquals(List.of(inconclusive, retained), InstancePathUtil.list(draft.config.comparisonPath()));
        assertThrows(IllegalStateException.class, () -> service.applyFinalScope(draft.id, true, preview.digest()));
        var unchanged = service.finalScope(replacement.id, true);
        assertFalse(unchanged.available());
        assertEquals("INCLUDED", unchanged.mode());
        assertEquals(2, unchanged.restorable());
        assertEquals(replacement.id, service.applyFinalScope(replacement.id, true, unchanged.digest()).id);
        var undo = service.finalScope(replacement.id, false);
        assertEquals(-1200, undo.deltaSolverRuns());
        var reverted = service.applyFinalScope(replacement.id, false, undo.digest());
        assertEquals(List.of(inconclusive, retained), InstancePathUtil.list(reverted.config.comparisonPath()));
        assertEquals(List.of(inconclusive), InstancePathUtil.list(reverted.config.trainingPath()));
        assertEquals(2, service.finalScope(reverted.id, true).eligible());
        assertNull(service.active());
    }

    @Test void manualChangesSurviveBulkEditsAndPostQualificationUndo() throws Exception {
        var draft = draft(false, false, null);
        var custom = service.reviseDataset(draft.id, new DatasetSelection(List.of(inconclusive), List.of(easy),
                Map.of(retained, "Outside study", zipped, "screened")));
        var preview = service.finalScope(custom.id, true);
        assertEquals("CUSTOM", preview.mode());
        assertEquals(1, preview.added());
        assertEquals(0, preview.overlap());
        var full = service.applyFinalScope(custom.id, true, preview.digest());
        assertEquals(List.of(easy, zipped), InstancePathUtil.list(full.config.comparisonPath()));
        // Simulate a pinned local draft without running any build, generation or measurement.
        full.baselineCommit = "fixed";
        AutoLlmFileUtil.write(store.directory(full.id).resolve("control/canonical-hashes.json"), Map.of());
        store.save(full);
        var proposal = service.proposal(full.id).details();
        assertEquals(new AutoLlmFinalScope.Counts(4, 2, 2, 1, 2, "CUSTOM"),
                AutoLlmFinalScope.counts(proposal.screening(), proposal.testing()));
        assertTrue(AutoLlmFileUtil.JSON.writeValueAsString(proposal.screening()).contains("finalScope"));
        var undo = service.finalScope(full.id, false);
        var reverted = service.applyFinalScope(full.id, false, undo.digest());
        assertEquals(List.of(easy), InstancePathUtil.list(reverted.config.comparisonPath()));
        assertEquals(Map.of(retained, "Outside study", zipped, "screened"),
                AutoLlmFinalScope.saved(store.directory(reverted.id)).excluded());
    }

    @Test void previouslyRestoredCaseRemovedManuallyIsNotAddedAgain() throws Exception {
        var draft = draft(false, false, null);
        var expanded = service.applyFinalScope(draft.id, true, service.finalScope(draft.id, true).digest());
        var custom = service.reviseDataset(expanded.id, new DatasetSelection(List.of(inconclusive),
                List.of(inconclusive, retained, zipped), Map.of(easy, "screened")));
        assertEquals(0, service.finalScope(custom.id, true).eligible());
        var undo = service.finalScope(custom.id, false);
        assertEquals(1, undo.removed());
        var reverted = service.applyFinalScope(custom.id, false, undo.digest());
        assertEquals(1, service.finalScope(reverted.id, true).eligible());
    }

    @Test void aBudgetEditInvalidatesThePreviewAndAReplacementPreservesUndoHistory() throws Exception {
        var draft = draft(false, false, null);
        var before = service.finalScope(draft.id, true);
        var edited = service.editDraft(draft.id, draft.config.withTrials(12));
        assertEquals(draft.id, edited.id);
        assertThrows(IllegalArgumentException.class, () -> service.applyFinalScope(edited.id, true, before.digest()));
        var preview = service.finalScope(edited.id, true);
        assertEquals(720, preview.deltaPairs());
        var full = service.applyFinalScope(edited.id, true, preview.digest());
        var c = full.config;
        var config = new AutoLlmConfig(c.project(), c.workspace(), c.trials(), c.seed(), c.maxParameters(), c.sotaFile(),
                c.initialConfigurationsFile(), c.trainingPath(), c.comparisonPath(), c.generation(), c.preparation(),
                c.tuning(), new AutoLlmConfig.Comparison(5, 12000L), c.execution());
        var revised = service.editDraft(full.id, config);
        assertNotEquals(full.id, revised.id);
        var undo = service.finalScope(revised.id, false);
        assertEquals(2, undo.restorable());
        assertEquals(-120, undo.deltaPairs());
        assertEquals(-240, undo.deltaSolverRuns());
    }

    @Test void changedPayloadOrLostEvidenceCannotBeApplied() throws Exception {
        var draft = draft(false, false, null);
        var preview = service.finalScope(draft.id, true);
        Files.writeString(Path.of(easy), "different");
        assertFalse(service.finalScope(draft.id, true).available());
        assertThrows(IllegalStateException.class, () -> service.applyFinalScope(draft.id, true, preview.digest()));
        Files.writeString(Path.of(easy), "easy");
        Files.delete(source.resolve("data/archive.zip"));
        assertFalse(service.finalScope(draft.id, true).available());
        assertEquals(2, InstancePathUtil.list(draft.config.comparisonPath()).size());
    }

    @Test void suppliedAndPublishedSelectionsArePreservedWithoutScreening() throws Exception {
        var draft = draft(false, false, null);
        var raw = service.create(draft.config.withPaths(retained, easy));
        var preview = service.finalScope(raw.id, true);
        assertFalse(preview.available());
        assertEquals("UNKNOWN", preview.mode());
        assertNull(preview.trivial());
        var library = new AutoLlmDatasetLibrary(draft.config);
        var published = library.publish("original", library.preview("original").digest());
        var saved = service.create(draft.config.withPaths(published.trainingPath(), published.comparisonPath()));
        assertFalse(service.finalScope(saved.id, true).available());
        assertEquals(2, InstancePathUtil.list(saved.config.comparisonPath()).size());
    }

    @Test void noTrivialCasesLeavesTheExistingReviewIntact() throws Exception {
        var draft = draft(false, true, null);
        var preview = service.finalScope(draft.id, true);
        assertFalse(preview.available());
        assertEquals(0, preview.trivial());
        assertEquals(draft.id, service.applyFinalScope(draft.id, true, preview.digest()).id);
    }

    @Test void rowEditorNoOpDoesNotSupersedeTheOriginalScreening() throws Exception {
        var draft = draft(false, false, null);
        var preview = service.finalScope(draft.id, true);
        var same = service.reviseDataset(draft.id, new DatasetSelection(List.of(inconclusive),
                List.of(inconclusive, retained), Map.of(easy, "screened", zipped, "screened")));
        assertEquals(draft.id, same.id);
        assertEquals(preview.digest(), service.finalScope(draft.id, true).digest());
        var edited = service.applyFinalScope(draft.id, true, preview.digest());
        var current = new DatasetSelection(List.of(inconclusive), List.of(inconclusive, retained, zipped, easy), Map.of());
        assertEquals(edited.id, service.reviseDataset(edited.id, current).id);
        assertEquals(2, service.finalScope(edited.id, false).restorable());
    }

    @Test void allTrivialAndChangedClassificationsAreNotEligible() throws Exception {
        var draft = draft(false, false, null);
        Path file = source.resolve("proposal/proposal.json");
        var original = AutoLlmFileUtil.read(file, ScreeningData.Proposal.class);
        var decisions = new ArrayList<ScreeningData.Decision>();
        for (var entry : original.instances()) {
            decisions.add(new ScreeningData.Decision(entry.instance(), "TRIVIAL", null, null, 0, 0, 0, "screened"));
        }
        AutoLlmFileUtil.write(file, new ScreeningData.Proposal(original.fingerprint(), original.state(), decisions,
                original.files(), 1, 2, null));
        var changed = service.finalScope(draft.id, true);
        assertFalse(changed.available());
        assertTrue(changed.reason().contains("recorded origin"));
        var all = service.create(draft.config);
        var preview = service.finalScope(all.id, true);
        assertFalse(preview.available());
        assertTrue(preview.reason().contains("All cases are trivial"));
    }

    @Test void failedSplitAndEmptyTrainingDisableScopeChanges() throws Exception {
        var draft = draft(false, false, "No retained instances");
        var preview = service.finalScope(draft.id, true);
        assertFalse(preview.available());
        assertTrue(preview.reason().contains("split"));
        Files.writeString(Path.of(draft.config.trainingPath()), "");
        assertEquals(0, service.finalScope(draft.id, true).training());
        assertFalse(service.finalScope(draft.id, true).available());
    }
}
