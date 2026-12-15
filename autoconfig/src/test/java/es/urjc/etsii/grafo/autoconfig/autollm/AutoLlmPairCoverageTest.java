package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.algorithms.FMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AutoLlmPairCoverageTest {
    @TempDir Path root;
    AutoLlmCampaign campaign;
    AutoLlmCampaign.Trial trial;
    Path journal;

    @BeforeEach
    void prepare() throws Exception {
        campaign = AutoLlmReportFixture.campaign(root);
        trial = campaign.trials.getFirst();
        journal = root.resolve(trial.latestDirectory(AutoLlmCampaign.Stage.COMPARISON) + "/execution/events.jsonl");
        Files.createDirectories(root.resolve("data"));
        Files.copy(root.resolve(trial.directory + "/data/comparison-manifest.json"), root.resolve("data/comparison-manifest.json"));
        AutoLlmFileUtil.write(root.resolve("data/training-manifest.json"), Map.of("/gone/a", Map.of()));
    }

    private void screening(String second) {
        var decisions = List.of(Map.of("instance", "/gone/a", "classification", "INCONCLUSIVE"),
                Map.of("instance", "/gone/b", "classification", second),
                Map.of("instance", "/gone/excluded", "classification", "TRIVIAL"));
        var snapshot = Map.of("screening", Map.of("screening", Map.of("decisions", decisions)));
        campaign.approvedProposal = AutoLlmFileUtil.canonicalHash(snapshot);
        AutoLlmFileUtil.write(root.resolve("control/proposals/" + campaign.approvedProposal + ".json"), snapshot);
    }

    private AutoLlmPortableReport.Snapshot report() {
        var selection = new AutoLlmPortableReport.Selection("cost", FMode.MINIMIZE);
        return AutoLlmPortableReport.build(campaign, root, selection, Instant.now());
    }

    @Test void compactHttpResponseAndPortableExportsUseTheSameCoverage() throws Exception {
        screening("TRIVIAL");
        var store = mock(AutoLlmCampaignStore.class);
        when(store.load(campaign.id)).thenReturn(campaign);
        when(store.directory(campaign.id)).thenReturn(root);
        var controller = new AutoLlmController(null, store, null, null);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var url = "/api/autollm/campaigns/" + campaign.id + "/comparison";
        var response = mvc.perform(get(url).param("objective", "cost").param("includeInstances", "false").param("ranking", "COMMON_SOTA"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.trials[0].instances").doesNotExist())
                .andExpect(jsonPath("$.trials[0].instanceCount").value(2))
                .andExpect(jsonPath("$.ranking[0].trial").value(1))
                .andExpect(jsonPath("$.coverage.totals[0].valid").value(4))
                .andExpect(jsonPath("$.coverage.totals[0].invalid").value(4))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(get(url).param("objective", "cost"))
                .andExpect(jsonPath("$.trials[0].instances.length()").value(2));
        var request = AutoLlmHtmlReports.queued(campaign, root, null);
        assertEquals("SUCCEEDED", AutoLlmHtmlReports.generate(campaign, root, request, null).state());
        var saved = AutoLlmFileUtil.JSON.readTree(Files.readString(root.resolve("reports/pair-coverage.json")));
        assertEquals(AutoLlmFileUtil.JSON.readTree(response).get("coverage"), saved);
    }

    @Test void publishedSelectionUsesOnlyUnambiguousFrozenScreeningHashes() {
        var decisions = List.of(Map.of("instance", "/worker/x", "classification", "RETAINED"),
                Map.of("instance", "/worker/y", "classification", "TRIVIAL"));
        var inputs = new ArrayList<>(List.of(Map.of("path", "/worker/x", "sha256", "a"),
                Map.of("path", "/worker/y", "sha256", "b")));
        var history = Map.of("manifest.json", Map.of("fingerprint", "saved", "inputs", inputs),
                "proposal.json", Map.of("fingerprint", "saved", "instances", decisions));
        var origin = Map.of("library", Map.of("selectionId", "old", "historical", Map.of("screening", history)));
        var snapshot = Map.of("canonical", Map.of("/gone/a", "a", "/gone/b", "b"), "datasetOrigin", origin);
        campaign.approvedProposal = AutoLlmFileUtil.canonicalHash(snapshot);
        AutoLlmFileUtil.write(root.resolve("control/proposals/" + campaign.approvedProposal + ".json"), snapshot);
        var totals = report().coverage().totals();
        assertEquals(80., totals.get(1).proposalMean());
        assertEquals(100., totals.get(2).proposalMean());
        inputs.add(Map.of("path", "/worker/y", "sha256", "a"));
        campaign.approvedProposal = AutoLlmFileUtil.canonicalHash(snapshot);
        AutoLlmFileUtil.write(root.resolve("control/proposals/" + campaign.approvedProposal + ".json"), snapshot);
        assertNull(report().coverage().totals().get(1).scheduled());
    }

    @Test void editedScreeningEvidenceCannotInventSubsets() {
        screening("TRIVIAL");
        AutoLlmFileUtil.write(root.resolve("control/proposals/" + campaign.approvedProposal + ".json"),
                Map.of("screening", Map.of("decisions", List.of(Map.of("instance", "/gone/b", "classification", "RETAINED"),
                        Map.of("instance", "/gone/a", "classification", "RETAINED")))));
        var totals = report().coverage().totals();
        assertNull(totals.get(1).scheduled());
        assertNull(totals.get(2).scheduled());
        assertEquals(8, totals.getFirst().scheduled());
    }

    @Test void matchesOnlyMutuallyValidSeedsAcrossCompressedAndFailedTrials() throws Exception {
        screening("TRIVIAL");
        Files.delete(journal);
        // Ignore the unrelated scores of 400 and 500. For a the algorithms succeeded on opposite seeds.
        AutoLlmReportFixture.result(root, trial, "a", "SOTA", 0, "SUCCEEDED", 400);
        AutoLlmReportFixture.result(root, trial, "a", "IraceProposal", 1, "SUCCEEDED", 500);
        AutoLlmReportFixture.result(root, trial, "a", "SOTA", 1, "FAILED", 0);
        AutoLlmReportFixture.result(root, trial, "a", "IraceProposal", 0, "FAILED", 0);
        AutoLlmReportFixture.result(root, trial, "b", "IraceProposal", 1, "SUCCEEDED", 60);
        AutoLlmReportFixture.result(root, trial, "b", "SOTA", 1, "SUCCEEDED", 80);
        AutoLlmReportFixture.result(root, trial, "b", "SOTA", 0, "SUCCEEDED", 900);
        AutoLlmEvidenceFiles.compact(journal);

        var snapshot = report();
        assertEquals(0, snapshot.includedTrials());
        var coverage = snapshot.coverage();
        assertEquals(new AutoLlmPairCoverage.Row("All final", 8L, 7L, 1L, 6L, 1L, 80., 60.), coverage.totals().getFirst());
        assertEquals(new AutoLlmPairCoverage.Row("Retained", 4L, 4L, 0L, 4L, 0L, null, null), coverage.totals().get(1));
        assertEquals(new AutoLlmPairCoverage.Row("Trivial", 4L, 3L, 1L, 2L, 1L, 80., 60.), coverage.totals().get(2));
        assertEquals(new AutoLlmPairCoverage.Row("Outside training", 4L, 3L, 1L, 2L, 1L, 80., 60.), coverage.totals().getLast());
        assertEquals(4, coverage.byTrial().get(2).getFirst().invalid());
        String html = AutoLlmReportHtml.render(snapshot);
        assertTrue(html.contains("Mutually valid"));
        assertTrue(html.contains("<td>All final</td><td>8</td><td>7</td><td>1</td><td>6</td><td>1</td><td>80.000</td><td>60.000</td>"));

        var store = mock(AutoLlmCampaignStore.class);
        when(store.load(campaign.id)).thenReturn(campaign);
        when(store.directory(campaign.id)).thenReturn(root);
        var controller = new AutoLlmController(null, store, null, null);
        var response = (Map<?,?>) controller.compare(campaign.id, "cost", FMode.MINIMIZE, AutoLlmComparisonReport.Ranking.COMMON_SOTA, Set.of(1), true);
        var selected = (AutoLlmPairCoverage.Report) response.get("coverage");
        assertEquals(Set.of(1), selected.byTrial().keySet());
        assertEquals(coverage.byTrial().get(1), selected.totals());
        assertEquals(List.of(), response.get("ranking"));
    }

    @Test void distinguishesUnclassifiedFromNoTrivialCasesAndCountsPendingWork() throws Exception {
        var pending = new AutoLlmCampaign.Trial();
        pending.number = 3;
        campaign.trials.add(pending);
        var totals = report().coverage().totals();
        assertEquals(new AutoLlmPairCoverage.Row("All final", 12L, 8L, 4L, 4L, 4L, 100., 90.), totals.getFirst());
        assertNull(totals.get(1).scheduled());
        assertNull(totals.get(2).valid());
        assertEquals(6, totals.getLast().scheduled());
        screening("RETAINED");
        Files.delete(root.resolve("data/training-manifest.json"));
        var classified = report().coverage();
        assertEquals(4, classified.byTrial().get(3).getFirst().missing());
        assertEquals(12, classified.totals().get(1).scheduled());
        assertEquals(new AutoLlmPairCoverage.Row("Trivial", 0L, 0L, 0L, 0L, 0L, null, null), classified.totals().get(2));
        assertNull(classified.totals().getLast().scheduled());
    }

    @Test void rejectsEqualSampleSizesWithWrongSeedsOrRepeatedSlots() throws Exception {
        var lines = Files.readAllLines(journal);
        var proposal = AutoLlmFileUtil.parseObject(lines.get(2));
        proposal.put("seed", 1000);
        lines.set(2, AutoLlmFileUtil.JSON.writeValueAsString(proposal));
        Files.write(journal, lines);
        var wrongSeed = report();
        assertEquals(0, wrongSeed.includedTrials());
        assertEquals(1, wrongSeed.coverage().totals().getFirst().missing());
        assertTrue(wrongSeed.trials().getFirst().exclusion().contains("seed"));
        lines.set(2, lines.get(3));
        Files.write(journal, lines);
        var duplicate = report();
        assertEquals(0, duplicate.includedTrials());
        assertEquals(new AutoLlmPairCoverage.Row("All final", 4L, 3L, 2L, 1L, 1L, 100., 100.),
                duplicate.coverage().byTrial().get(1).getFirst());
    }

    @Test void selectedObjectiveDeterminesValidityAndIgnoresUnmeasuredEvents() throws Exception {
        var lines = Files.readAllLines(journal);
        var event = AutoLlmFileUtil.parseObject(lines.getFirst());
        event.put("objectives", Map.of("quality", 100));
        lines.set(0, AutoLlmFileUtil.JSON.writeValueAsString(event));
        event.put("measured", false);
        lines.add(AutoLlmFileUtil.JSON.writeValueAsString(event));
        Files.write(journal, lines);
        var cost = report();
        assertEquals(0, cost.includedTrials());
        assertEquals(3, cost.coverage().totals().getFirst().valid());
        var quality = AutoLlmPortableReport.build(campaign, root, new AutoLlmPortableReport.Selection("quality", FMode.MAXIMIZE), Instant.now());
        assertEquals(1, quality.includedTrials());
        assertEquals(4, quality.coverage().totals().getFirst().valid());
    }
}
