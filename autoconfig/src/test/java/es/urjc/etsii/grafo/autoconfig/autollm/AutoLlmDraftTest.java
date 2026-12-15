package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutoLlmDraftTest {
    @TempDir Path temp;
    @Test void configurationEditsRetainScreeningAndRequireExplicitDatasetEdits() throws Exception {
        Files.createDirectory(temp.resolve(".git"));
        Path instance = temp.resolve("instance.txt"), sota = temp.resolve("sota.json");
        Files.writeString(instance, "input"); Files.writeString(sota, "{\"$component\":\"Dummy\"}");
        var configuration = new AutoLlmConfig(new AutoLlmConfig.Project(temp.toString(), "fixed", List.of("build"), null, null),
                temp.resolve("campaigns").toString(), 1, null, null, sota.toString(), null, instance.toString(), instance.toString(), null, null, null, null, null);
        var store = new AutoLlmCampaignStore(configuration);
        var service = new AutoLlmCampaignService(configuration, store, mock(AutoLlmProcessRunner.class), mock(GenerationTaskRunner.class), mock(AutoLlmReportService.class), new InstanceConfiguration());
        try {
            var draft = service.create(configuration);
            Path screeningWorkspace = temp.resolve("other-workspace");
            Path screening = screeningWorkspace.resolve("screenings/fixture");
            var owners = new es.urjc.etsii.grafo.autoconfig.autollm.execution.OwnershipManifest(screeningWorkspace);
            owners.directory(screening, "screening", "fixture");
            draft.screeningPath = screening.toString(); store.save(draft);
            Path root = store.directory(draft.id);
            AutoLlmFileUtil.write(root.resolve("control/input-aliases.json"), Map.of("original", instance.toString()));
            AutoLlmFileUtil.write(root.resolve("control/dataset-decisions.json"), Map.of("excluded", Map.of()));
            AutoLlmFileUtil.write(root.resolve("control/original-pool.json"), List.of(instance.toString()));
            var c = draft.config;
            var revised = new AutoLlmConfig(c.project(), c.workspace(), c.trials(), c.seed(), c.maxParameters(), c.sotaFile(), c.initialConfigurationsFile(),
                    c.trainingPath(), c.comparisonPath(), c.generation(), new AutoLlmConfig.Preparation(null, null, null, 3, null, null, null, null), c.tuning(), c.comparison(), c.execution());
            var replacement = service.editDraft(draft.id, revised);
            assertNotEquals(draft.id, replacement.id); assertEquals(draft.screeningPath, replacement.screeningPath);
            for (String file : List.of("input-aliases.json", "dataset-decisions.json", "original-pool.json"))
                assertEquals(Files.readString(root.resolve("control/" + file)), Files.readString(store.directory(replacement.id).resolve("control/" + file)));
            assertThrows(IllegalStateException.class, () -> service.baselineCheck(draft.id, Set.of()));
            assertThrows(IllegalStateException.class, () -> service.approve(draft.id, "0".repeat(64)));
            assertThrows(IllegalStateException.class, () -> service.start(draft.id, false, Set.of(), null));
            assertTrue(assertThrows(IllegalStateException.class, () -> service.proposal(draft.id))
                    .getMessage().contains(replacement.id));
            Path owned = store.directory(replacement.id);
            assertTrue(Path.of(replacement.config.trainingPath()).startsWith(owned));
            assertTrue(Files.isRegularFile(owned.resolve("external-dependencies.json")));
            Path other = temp.resolve("other.txt"); Files.writeString(other, "other input");
            assertThrows(IllegalArgumentException.class, () -> service.editDraft(replacement.id, revised.withPaths(other.toString(), other.toString())));
            var cleanup = new AutoLlmCleanup(store);
            var plan = cleanup.plan(new AutoLlmCleanup.Selection("campaign", draft.id, null, false, false));
            assertEquals("SUCCEEDED", cleanup.apply(plan.digest(), true).status());
            assertFalse(Files.exists(root));
            assertTrue(Files.isRegularFile(Path.of(store.load(replacement.id).config.trainingPath())));
            assertTrue(Files.isDirectory(screening));
            assertNull(service.active());
        } finally { service.close(); }
    }
}
