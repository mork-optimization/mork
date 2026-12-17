package es.urjc.etsii.grafo.autoconfig.autollm;

import es.urjc.etsii.grafo.config.InstanceConfiguration;
import es.urjc.etsii.grafo.autoconfig.autollm.execution.ExecutionTargetException;
import org.junit.jupiter.api.Test;
import es.urjc.etsii.grafo.monitoring.MonitorModeState;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the real serialized coordinator with deterministic, barrier-controlled target runners. */
class AutoLlmPoolTest {
    @TempDir Path temp;
    @FunctionalInterface interface Execution { void run(AutoLlmExecutionContext model, BooleanSupplier stop) throws Exception; }
    private final Map<String, Execution> executions = new ConcurrentHashMap<>();
    private final Map<String, String> endpoints = new ConcurrentHashMap<>();
    private final Map<String, Map<String,String>> searchSpaces = new ConcurrentHashMap<>();
    private Execution reconciliation = (model, stop) -> {};
    private Execution collection = (model, stop) -> {};
    private Execution preparation = (model, stop) -> {
        model.trial.nextStage = AutoLlmCampaign.Stage.PREPARATION;
        model.trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET;
    };
    private final java.util.concurrent.atomic.AtomicInteger localPreparations = new java.util.concurrent.atomic.AtomicInteger();
    private AutoLlmCampaignStore store;
    private AutoLlmCampaign campaign;
    private AutoLlmCampaignService service;
    private AutoLlmConfig.Server server(String id) { return new AutoLlmConfig.Server(id, id, "/work", "java", Map.of(), null, 2, null); }
    private void setup(int trials, String... ids) throws Exception {
        Path input = temp.resolve("input.txt"); Files.writeString(input, "same payload");
        Path runner = temp.resolve("runner.jar"); Files.writeString(runner, "fixture");
        var definitions = new ArrayList<AutoLlmConfig.Server>(); for (String id : ids) definitions.add(server(id));
        var config = new AutoLlmConfig(null, temp.toString(), trials, null, null, null, null, input.toString(), input.toString(), new AutoLlmConfig.Generation(null, null, null, null, "fixture-model", null, null, false), null, null, null,
                new AutoLlmConfig.Execution(2, null, null, null, null, null, null, null, null, AutoLlmConfig.Target.SSH, new AutoLlmConfig.Ssh(ids[0], runner.toString(), definitions, null)));
        store = spy(new AutoLlmCampaignStore(config)); campaign = new AutoLlmCampaign(); campaign.id = UUID.randomUUID().toString(); campaign.createdAt = "2026-10-22"; campaign.config = config; campaign.baselineCommit = "fixed";
        for (String id : ids) { var t = new AutoLlmCampaign.TargetState(); t.definition = server(id); t.directory = "targets/" + id; t.revision = ++campaign.poolRevision; t.baselineReady = true; t.resolvedConfig = config.forServer(t.definition); campaign.targets.put(id, t); }
        for (int i = 1; i <= trials; i++) { var trial = new AutoLlmCampaign.Trial(); trial.number = i; trial.directory = "trials/%03d".formatted(i); trial.nextStage = AutoLlmCampaign.Stage.PREPARATION; trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET; trial.tuningSeed = 100L + i; campaign.trials.add(trial); }
        var fingerprint = store.directory(campaign.id).resolve("control/baseline-fingerprint.json");
        var order = AutoLlmPoolUtil.inputIdentities(input.toString());
        AutoLlmFileUtil.write(fingerprint, Map.of("trainingOrder", order, "comparisonOrder", order,
                "baseline/components.json", List.of("Original"), "baseline-preflight/check/execution/search-space.json", Map.of(),
                "dependencies", Map.of(), "comparisonLimits", List.of(100L)));
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/canonical-hashes.json"),
                Map.of("control/baseline-fingerprint.json", AutoLlmFileUtil.hash(fingerprint)));
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/instance-paths.json"), Map.of());
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/input-aliases.json"), Map.of());
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/sota.json"), Map.of());
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/seeds.json"), List.of()); store.save(campaign);
        campaign.localPreparation.directory = "preparation"; campaign.localPreparation.baselineReady = true; campaign.localPreparation.resolvedConfig = config.localPreparation();
        var qualified = new ArrayList<>(campaign.targets.values()); qualified.add(campaign.localPreparation);
        for (var target : qualified) {
            Path root = store.directory(campaign.id).resolve(target.directory);
            Files.createDirectories(root.resolve("control"));
            Files.copy(store.directory(campaign.id).resolve("control/sota.json"), root.resolve("control/sota.json"));
            Files.copy(store.directory(campaign.id).resolve("control/seeds.json"), root.resolve("control/seeds.json"));
            AutoLlmFileUtil.write(root.resolve("control/comparison-time-limits.json"), Map.of(input.toString(), 100L));
            AutoLlmFileUtil.write(root.resolve("baseline/components.json"), List.of("Original"));
            AutoLlmFileUtil.write(root.resolve("baseline-preflight/check/execution/check.json"), Map.of("parameters", 1));
            Path artifact = root.resolve("baseline/source").resolve(config.project().artifact()); Files.createDirectories(artifact.getParent()); Files.writeString(artifact, "fixture");
        }
        store.save(campaign);
        service = new AutoLlmCampaignService(config, store, new AutoLlmProcessRunner(), mock(GenerationTaskRunner.class), mock(AutoLlmReportService.class), new InstanceConfiguration()) {
            @Override protected AutoLlmTrialRunner runner(AutoLlmExecutionContext model, Path root, AutoLlmTrialRunner.Listener listener, BooleanSupplier stop, Semaphore sessions) {
                String id = model.trial == null ? root.getFileName().toString() : model.trial.targetId; var runner = mock(AutoLlmTrialRunner.class);
                when(runner.snapshot()).thenAnswer(_ -> model.snapshot());
                when(runner.awaitShutdown(anyLong())).thenReturn(true);
                when(runner.endpoint()).thenAnswer(_ -> endpoints.getOrDefault(id, id));
                doAnswer(_ -> {
                    AutoLlmFileUtil.write(root.resolve("baseline/components.json"), List.of("Original"));
                    AutoLlmFileUtil.write(root.resolve("control/comparison-time-limits.json"), Map.of(input.toString(), 100L));
                    Path jar = root.resolve("baseline/source").resolve(config.project().artifact()); Files.createDirectories(jar.getParent()); Files.writeString(jar, "fixture");
                    AutoLlmFileUtil.write(root.resolve("baseline/dependencies.json"), Map.of());
                    AutoLlmFileUtil.write(root.resolve("baseline-preflight/check/execution/search-space.json"), searchSpaces.getOrDefault(id, Map.of()));
                    AutoLlmFileUtil.write(root.resolve("baseline-preflight/check/execution/check.json"), Map.of("parameters", 1)); return null;
                }).when(runner).prepare(anyBoolean());
                doAnswer(_ -> {
                    model.trial.status = AutoLlmCampaign.TrialStatus.TUNING; listener.state(model.snapshot());
                    executions.get(id).run(model, stop); return null;
                }).when(runner).execute();
                doAnswer(_ -> { localPreparations.incrementAndGet(); preparation.run(model, stop); return null; }).when(runner).prepareTrialLocally();
                doAnswer(_ -> { reconciliation.run(model, stop); return null; }).when(runner).reconcilePreparation();
                doAnswer(_ -> { collection.run(model, stop); return null; }).when(runner).cancelOutstanding();
                return runner;
            }
        };
        campaign.reviewedTargets.addAll(campaign.targets.keySet()); campaign.approvedTargets.addAll(campaign.targets.keySet()); store.save(campaign);
        campaign.approvedProposal = service.proposal(campaign.id).details().digest(); store.save(campaign);
    }
    private MockMvc controller() {
        var mode = mock(MonitorModeState.class);
        when(mode.mode()).thenReturn(MonitorModeState.Mode.AUTOLLM);
        return MockMvcBuilders.standaloneSetup(new AutoLlmController(service, store, mode, new MockEnvironment())).build();
    }

    @Test void reviewPreservesSubsetAndOnlyApprovesTheDisplayedRevision() throws Exception {
        setup(10, "a", "b", "c");
        try {
            var mvc = controller();
            String path = "/api/autollm/campaigns/" + campaign.id;
            String prior = campaign.approvedProposal;
            var result = mvc.perform(post(path + "/proposal?view=review&previousId=" + campaign.id + "&previousDigest=" + prior)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"targets\":[\"a\",\"b\"]}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(true))
                    .andExpect(jsonPath("$.capacity").value(2)).andExpect(jsonPath("$.queued").value(8))
                    .andExpect(jsonPath("$.targets.c.selected").value(false)).andReturn().getResponse();
            var compact = AutoLlmFileUtil.JSON.readTree(result.getContentAsByteArray());
            String digest = compact.path("digest").asString();
            assertNotEquals(prior, digest);
            assertTrue(compact.path("changes").toString().contains("Hosts"));
            assertTrue(compact.path("text").asString().contains(digest));
            assertTrue(compact.path("text").asString().contains("fixture-model"));
            mvc.perform(get(path + "/proposal?digest=" + prior)).andExpect(status().isConflict());
            mvc.perform(get(path + "/proposal?digest=" + digest + "&previousId=" + campaign.id + "&previousDigest=" + prior))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.digest").value(digest))
                    .andExpect(jsonPath("$.differences[0].path").value("targets.c.selected"))
                    .andExpect(jsonPath("$.comparisonLimits").isMap());
            mvc.perform(post(path + "/proposal?view=review").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"targets\":[]}")).andExpect(status().isBadRequest());
            assertEquals(Set.of("a", "b"), service.baselineCheck(campaign.id, Set.of()).targets().keySet());
            assertEquals(digest, service.proposal(campaign.id).details().digest());
            mvc.perform(post(path + "/approve").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"digest\":\"" + digest + "\"}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.accepted").value(true)).andExpect(jsonPath("$.digest").value(digest));
            assertEquals(Set.of("a", "b"), store.load(campaign.id).approvedTargets);
            mvc.perform(post(path + "/start").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"digest\":\"" + prior + "\"}")).andExpect(status().isConflict());
            assertNull(service.active());
        } finally { service.close(); }
    }

    @Test void missingParameterEvidenceStopsApprovalUntilRequalified() throws Exception {
        setup(10, "a", "b");
        try {
            Files.delete(store.directory(campaign.id).resolve("targets/b/baseline-preflight/check/execution/check.json"));
            var review = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, service.proposal(campaign.id), null, null, true);
            assertFalse(review.ready());
            assertFalse(review.targets().get("b").ready());
            assertEquals(1, review.capacity());
            assertTrue(review.blockers().getFirst().contains("Missing baseline parameter count"));
            assertThrows(IllegalStateException.class, () -> service.approve(campaign.id, review.digest()));
            assertTrue(service.baselineCheck(campaign.id, Set.of()).ready());
            var refreshed = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, service.proposal(campaign.id), null, null, true);
            assertTrue(refreshed.ready(), refreshed.blockers().toString());
            assertEquals(2, refreshed.capacity());
        } finally { service.close(); }
    }

    @Test void missingOrChangedFrozenLimitBlocksTheReviewAndLaunchEvenAfterApproval() throws Exception {
        setup(10, "a", "b");
        try {
            var reviewed = service.proposal(campaign.id);
            String digest = reviewed.details().digest();
            assertEquals(1, reviewed.checks().limits().size());
            service.approve(campaign.id, digest);
            var file = store.directory(campaign.id).resolve("targets/b/control/comparison-time-limits.json");
            AutoLlmFileUtil.write(file, Map.of(campaign.config.comparisonPath(), 200));
            var changed = service.proposal(campaign.id);
            assertTrue(changed.checks().limits().isEmpty());
            assertTrue(changed.checks().blockers().getFirst().contains("Requalify b"));
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, false, Set.of(), digest));
            assertTrue(service.baselineCheck(campaign.id, Set.of()).ready());
            var repaired = service.proposal(campaign.id);
            assertEquals(reviewed.checks().limits(), repaired.checks().limits());
            Files.delete(file);
            assertThrows(IllegalStateException.class, () -> service.approve(campaign.id, repaired.details().digest()));
            assertTrue(service.selectProposal(campaign.id, Set.of("a")).checks().blockers().isEmpty());
            assertNull(service.active());
        } finally { service.close(); }
    }

    @Test void staleApprovalReturnsABoundedPreviewWithNoPromptOrLargeArrays() throws Exception {
        setup(1, "a");
        try {
            var old = new ArrayList<String>();
            for (int i = 0; i < 5000; i++) old.add("previous-case-" + i);
            var evidence = Map.of("training", old, "prompt", "private prompt", "removed", old);
            String digest = AutoLlmFileUtil.canonicalHash(evidence);
            AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/proposals/" + digest + ".json"), evidence);
            var response = controller().perform(post("/api/autollm/campaigns/" + campaign.id + "/approve")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"digest\":\"" + digest + "\"}"))
                    .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROPOSAL_CHANGED"))
                    .andExpect(jsonPath("$.differencesTruncated").value(true)).andReturn().getResponse();
            assertTrue(response.getContentAsByteArray().length < 16_384);
            assertFalse(response.getContentAsString().contains("private prompt"));
            assertFalse(response.getContentAsString().contains("previous-case-4999"));
            assertEquals(campaign.approvedProposal, store.load(campaign.id).approvedProposal);
        } finally { service.close(); }
    }

    @Test void expandedFinalPoolChangesWorkloadWithoutChangingTrainingOrTuning() throws Exception {
        setup(10, "a", "b");
        try {
            var fixture = service.proposal(campaign.id).details();
            var settings = AutoLlmFileUtil.JSON.valueToTree(fixture.configuration());
            ((tools.jackson.databind.node.ObjectNode) settings.path("comparison")).put("timeLimitMillis", 10_000);
            var config = AutoLlmFileUtil.JSON.treeToValue(settings, AutoLlmConfig.class);
            var decisions = new ArrayList<Object>();
            var pool = new ArrayList<String>();
            for (int i = 0; i < 543; i++) {
                String name = "fixture-input-" + i;
                pool.add(name);
                decisions.add(Map.of("instance", name, "classification", i < 448 ? "RETAINED" : "TRIVIAL"));
            }
            campaign.screeningPath = "fixture";
            var training = pool.subList(0, 68);
            Path directory = store.directory(campaign.id).resolve("control/proposals");
            String previous = null;
            for (int count : List.of(448, 543)) {
                boolean expanded = count == 543;
                var testing = pool.subList(0, count);
                var limits = new LinkedHashMap<String, Long>();
                for (String instance : testing) limits.put(instance, 10_000L);
                String digest = (expanded ? "b" : "a").repeat(64);
                var proposal = new AutoLlmCampaignService.Proposal(digest, config, training, testing,
                        Map.of("decisions", decisions), Map.of(), training.size(), fixture.targets(), null, fixture.storage(), fixture.generation());
                AutoLlmFileUtil.write(directory.resolve(digest + ".json"),
                        Map.of("configuration", config, "training", training, "testing", testing));
                var snapshot = new AutoLlmCampaignService.Review(campaign, proposal,
                        new AutoLlmApprovalReview.Checks(List.of(), limits, 5, Set.of()));
                var review = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, snapshot, campaign.id, previous, true);
                assertEquals(100_000, review.totalEvaluations());
                assertEquals(60_000, review.tuningMillisPerEvaluation());
                assertEquals(68, review.dataset().training());
                assertEquals(68, review.dataset().overlap());
                assertEquals(expanded ? 475 : 380, review.dataset().outsideTraining());
                assertEquals(expanded ? 95 : 0, review.dataset().includedTrivial());
                assertEquals(expanded ? 162_900 : 134_400, review.pairs());
                assertEquals(expanded ? 325_800 : 268_800, review.solverRuns());
                assertEquals(review.solverRuns() / 360.0, review.comparisonHours(), 1e-8);
                assertTrue(review.text().contains("skip 10 s, score 50 s"));
                assertTrue(review.text().contains("10 s per solver"));
                assertFalse(AutoLlmFileUtil.JSON.writeValueAsString(review).contains("fixture-input-"));
                if (expanded) {
                    assertTrue(review.changes().contains("+28,500 pairs, +57,000 final solver runs"));
                    assertTrue(review.changes().contains("Final 448 → 543 (95 added, 0 removed)"));
                }
                previous = digest;
            }
            assertThrows(ArithmeticException.class, () -> AutoLlmSummaryUtil.workload(config, Integer.MAX_VALUE, Integer.MAX_VALUE, List.of()));
        } finally { service.close(); }
    }

    @Test void activeAmendmentOnlyAllocatesOnApprovalAndDispatchesWithoutAnotherStart() throws Exception {
        setup(1, "a");
        var running = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        executions.put("a", (model, stop) -> {
            running.countDown();
            assertTrue(release.await(15, TimeUnit.SECONDS));
            model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        try {
            var mvc = controller();
            String path = "/api/autollm/campaigns/" + campaign.id;
            service.start(campaign.id, false, Set.of("a"), campaign.approvedProposal);
            assertTrue(running.await(5, TimeUnit.SECONDS));
            var response = mvc.perform(post(path + "/amend-trials?view=review")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"trials\":3}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.amendment").value(true))
                    .andExpect(jsonPath("$.trials").value(3)).andExpect(jsonPath("$.previousTrials").value(1))
                    .andExpect(jsonPath("$.totalEvaluations").value(30_000)).andReturn().getResponse();
            assertEquals(1, store.load(campaign.id).trials.size());
            String digest = AutoLlmFileUtil.JSON.readTree(response.getContentAsByteArray()).path("digest").asString();
            assertThrows(AutoLlmNormalization.ApprovalMismatch.class, () -> service.approve(campaign.id, campaign.approvedProposal));
            mvc.perform(post(path + "/approve").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"digest\":\"" + digest + "\"}")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.digest").value(digest)).andExpect(jsonPath("$.accepted").value(true));
            var accepted = store.load(campaign.id);
            assertEquals(3, accepted.trials.size());
            assertNull(accepted.proposedTrials);
            assertEquals(digest, accepted.approvedProposal);
            release.countDown();
            await(() -> service.active() == null);
            for (var trial : store.load(campaign.id).trials) assertEquals(AutoLlmCampaign.TrialStatus.SUCCEEDED, trial.status);
        } finally { release.countDown(); service.close(); }
    }

    @Test void comparisonWithEarlierReviewReportsWorkloadChangesAndMissingEvidence() throws Exception {
        setup(2, "a");
        try {
            String prior = campaign.approvedProposal;
            campaign.proposedTrials = 10;
            store.save(campaign);
            var amendment = service.proposal(campaign.id);
            var review = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, amendment, campaign.id, prior, true);
            assertEquals(2, review.previousTrials());
            assertEquals(10, review.trials());
            assertEquals(10, review.remainingTrials());
            assertTrue(review.changes().contains("trials 2 → 10"), review.changes().toString());
            assertTrue(review.changes().contains("+240 pairs, +480 final solver runs"));
            var unknown = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, amendment, campaign.id, "0".repeat(64), true);
            assertEquals(AutoLlmApprovalReview.WarningCode.PREVIOUS_REVIEW_UNAVAILABLE, unknown.warningCodes().getFirst());
            assertTrue(unknown.warnings().getFirst().contains("Previous review unavailable"));
            assertEquals(2, store.load(campaign.id).trials.size());
        } finally { service.close(); }
    }

    @Test void compactReviewUsesProposedTrialsAndNeverExpandsTheSelectionOnRead() throws Exception {
        setup(2, "a", "b");
        try {
            campaign.proposedTrials = 10;
            campaign.reviewedTargets.remove("b");
            store.save(campaign);
            var response = controller().perform(get("/api/autollm/campaigns/" + campaign.id + "/proposal?view=review")).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            var review = AutoLlmFileUtil.JSON.readTree(response.getContentAsByteArray());
            assertEquals(10, review.path("trials").asInt(-1));
            assertEquals(100_000, review.path("totalEvaluations").asInt());
            assertEquals(300, review.path("pairs").asInt());
            assertEquals(600, review.path("solverRuns").asInt());
            assertFalse(review.has("configuration"));
            assertFalse(review.has("testing"));
            assertEquals(Set.of("a"), store.load(campaign.id).reviewedTargets);
        } finally { service.close(); }
    }
    @Test void disjointDatasetsCanBeApprovedAndMembershipChangesInvalidateTheDigest() throws Exception {
        setup(1, "a");
        try {
            Path test = temp.resolve("comparison.txt"); Files.writeString(test, "comparison input");
            campaign.config = campaign.config.withPaths(campaign.config.trainingPath(), test.toString());
            var target = campaign.targets.get("a");
            target.resolvedConfig = campaign.config.forServer(target.definition);
            AutoLlmFileUtil.write(store.directory(campaign.id).resolve(target.directory).resolve("control/comparison-time-limits.json"), Map.of(test.toString(), 100L));
            store.save(campaign);
            var proposal = service.proposal(campaign.id).details(); assertEquals(0, proposal.overlap());
            service.approve(campaign.id, proposal.digest());
            var changed = store.load(campaign.id); changed.config = changed.config.withPaths(test.toString(), test.toString()); store.save(changed);
            assertNotEquals(proposal.digest(), service.proposal(campaign.id).details().digest());
            assertThrows(IllegalStateException.class, () -> service.approve(campaign.id, proposal.digest()));
        } finally { service.close(); }
    }
    private void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(condition.getAsBoolean(), () -> AutoLlmFileUtil.JSON.writeValueAsString(store.load(campaign.id)));
    }
    private AutoLlmCampaign.Assignment savedAssignment(int number, String target) {
        var trial = campaign.trials.get(number - 1); trial.targetId = target;
        var assignment = new AutoLlmCampaign.Assignment(); assignment.id = UUID.randomUUID().toString(); assignment.targetId = target;
        assignment.config = campaign.targets.get(target).resolvedConfig;
        assignment.directory = trial.directory + "/assignments/" + assignment.id;
        trial.assignments.add(assignment); trial.activeAssignmentId = assignment.id;
        trial.status = AutoLlmCampaign.TrialStatus.INTERRUPTED;
        return assignment;
    }
    @Test void unknownLocalSubmissionBlocksDispatchAndCanBeAuditedWhileCampaignIsStopped() throws Exception {
        setup(1, "a");
        var trial = campaign.trials.getFirst(); trial.nextStage = AutoLlmCampaign.Stage.GENERATION;
        Path root = store.directory(campaign.id).resolve(trial.directory);
        Path output = root.resolve("metadata/0123456789abcdef0123456789abcdef/build");
        var owner = new es.urjc.etsii.grafo.autoconfig.autollm.execution.ExecutionOwner(8, campaign.id, null,
                root.toString(), root.toString(), campaign.config.localPreparation(), "controller", "controller");
        AutoLlmFileUtil.write(output.resolve("local-job.json"), new es.urjc.etsii.grafo.autoconfig.autollm.execution.AutoLlmExecutionService.LocalJob("job", owner, List.of("fixture"), root.resolve("source").toString()));
        AutoLlmFileUtil.write(output.resolve("process-intent.json"), Map.of("submission", "submission"));
        AutoLlmFileUtil.write(output.resolve("owner.json"), Map.of("pid", Long.MAX_VALUE, "executionTarget", "LOCAL"));
        campaign.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED; store.save(campaign);
        try {
            service.start(campaign.id, true, Set.of(), null); await(() -> service.active() == null);
            assertEquals(0, localPreparations.get());
            assertEquals(AutoLlmCampaign.TrialStatus.BLOCKED, store.load(campaign.id).trials.getFirst().status);
            assertTrue(service.recovery(campaign.id).trials().get(1).reconcileLocal().allowed());
            var request = new AutoLlmLocalRecovery.Confirmation("submission", true, "Inspected owned processes and host inventory");
            var receipt = service.reconcileLocal(campaign.id, 1, "job", request);
            assertEquals(receipt, service.reconcileLocal(campaign.id, 1, "job", request));
            assertFalse(AutoLlmCampaignStore.hasUncollectedJobs(root));
            assertEquals(0, localPreparations.get()); assertNull(service.active());
        } finally { service.close(); }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void reconnectsTuningBeforeEarlierPreparationAndRevalidatesOnFreeHost(boolean outstanding) throws Exception {
        setup(2, "a", "b");
        var prep = savedAssignment(1, "a"); var tuning = savedAssignment(2, "a");
        campaign.trials.get(1).nextStage = AutoLlmCampaign.Stage.TUNING;
        // Simulate a crash after the durable pin but before the campaign checkpoint.
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve(tuning.directory).resolve("control/assignment-pinned.json"), Map.of("assignmentId", tuning.id));
        var local = new AutoLlmCampaign.StageOutput("trials/001/attempts/002-local-preparation", null);
        campaign.trials.getFirst().outputs.put(AutoLlmCampaign.Stage.LOCAL_PREPARATION, local);
        Path job = store.directory(campaign.id).resolve(prep.directory).resolve("attempts/003-preparation/build/remote-job.json");
        if (outstanding) AutoLlmFileUtil.write(job, Map.of("id", "queued"));
        var joined = new CountDownLatch(1); var release = new CountDownLatch(1); var migrated = new CountDownLatch(1);
        executions.put("a", (model, stop) -> {
            assertEquals(2, model.trial.number); assertEquals(tuning.id, model.trial.activeAssignmentId);
            assertTrue(model.trial.assignment().pinned); joined.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS));
            model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        reconciliation = (model, stop) -> {
            assertTrue(joined.await(5, TimeUnit.SECONDS)); assertEquals(prep.id, model.trial.activeAssignmentId);
            AutoLlmFileUtil.write(job.resolveSibling("collection-completed.json"), Map.of("jobId", "queued"));
        };
        executions.put("b", (model, stop) -> {
            assertEquals(1, model.trial.number); assertNotEquals(prep.id, model.trial.activeAssignmentId);
            assertEquals(AutoLlmCampaign.Stage.PREPARATION, model.trial.nextStage);
            assertEquals(local, model.trial.outputs.get(AutoLlmCampaign.Stage.LOCAL_PREPARATION));
            assertEquals(101, model.trial.tuningSeed); assertTrue(model.trial.assignments.getFirst().released);
            migrated.countDown(); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        campaign.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED; store.save(campaign);
        try {
            service.start(campaign.id, true, Set.of(), null);
            assertTrue(joined.await(10, TimeUnit.SECONDS)); assertTrue(migrated.await(10, TimeUnit.SECONDS));
            release.countDown(); await(() -> service.active() == null);
            assertEquals(2, store.load(campaign.id).trials.getFirst().assignments.size());
        } finally { release.countDown(); service.close(); }
    }
    @Test void unresolvedPreparationKeepsItsIdentityAndDoesNotBlockOtherFreeHosts() throws Exception {
        setup(2, "a", "b");
        var assignment = savedAssignment(1, "a");
        campaign.targets.get("a").draining = true;
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve(assignment.directory).resolve("build/remote-job.json"), Map.of("id", "offline"));
        var reconciling = new CountDownLatch(1); var finish = new CountDownLatch(1); var independent = new CountDownLatch(1);
        reconciliation = (model, stop) -> { reconciling.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); throw new ExecutionTargetException("Offline; ownership unknown"); };
        executions.put("a", (model, stop) -> fail("Drained server must not receive new work"));
        executions.put("b", (model, stop) -> { assertEquals(2, model.trial.number); independent.countDown(); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        campaign.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED; store.save(campaign);
        try {
            service.start(campaign.id, true, Set.of(), null); assertTrue(reconciling.await(10, TimeUnit.SECONDS)); assertTrue(independent.await(10, TimeUnit.SECONDS));
            finish.countDown(); await(() -> service.active() == null);
            var trial = store.load(campaign.id).trials.getFirst();
            assertEquals(assignment.id, trial.activeAssignmentId); assertFalse(trial.assignment().released);
            assertTrue(trial.assignment().releasePending); assertEquals(AutoLlmCampaign.TrialStatus.BLOCKED, trial.status);
        } finally { finish.countDown(); service.close(); }
    }
    @ParameterizedTest @ValueSource(ints = {16, 32})
    void repairedTrialGetsIndependentAssignmentIdentityAndPreservesSeeds(int secondWorkers) throws Exception {
        setup(1, "a", "b");
        for (String id : List.of("a", "b")) {
            var target = campaign.targets.get(id);
            int workers = id.equals("a") ? 16 : secondWorkers;
            target.definition = new AutoLlmConfig.Server(id, id, "/work", "java", Map.of(), null, workers, null);
            target.resolvedConfig = campaign.config.forServer(target.definition);
            target.host = new es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadProtocol.Host(
                    es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadProtocol.VERSION,
                    Map.of("hostname", id, "cpu", "same-hardware"), workers, workers, 1, 1, 1, List.of());
        }
        campaign.approvedProposal = null; store.save(campaign);
        campaign.approvedProposal = service.proposal(campaign.id).details().digest(); store.save(campaign);
        var first = new CountDownLatch(1); var release = new CountDownLatch(1);
        var directories = new CopyOnWriteArrayList<String>();
        executions.put("a", (model, stop) -> {
            directories.add(model.trial.executionDirectory()); first.countDown(); assertTrue(release.await(10, TimeUnit.SECONDS));
            model.trial.nextStage = AutoLlmCampaign.Stage.GENERATION;
            model.trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET;
        });
        executions.put("b", (model, stop) -> {
            directories.add(model.trial.executionDirectory());
            var saved = AutoLlmFileUtil.read(store.directory(campaign.id).resolve(model.trial.executionDirectory()).resolve("execution-target.json"),
                    es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadProtocol.Host.class);
            assertEquals("b", saved.identity().get("hostname")); assertEquals(secondWorkers, saved.effectiveWorkers());
            assertEquals(secondWorkers, model.config.execution().workers());
            assertEquals(101, model.trial.tuningSeed);
            model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(first.await(10, TimeUnit.SECONDS));
            service.drainTarget(campaign.id, "a", false); release.countDown(); await(() -> service.active() == null);
            var result = store.load(campaign.id).trials.getFirst();
            assertEquals(AutoLlmCampaign.TrialStatus.SUCCEEDED, result.status);
            assertEquals(2, result.assignments.size()); assertTrue(result.assignments.getFirst().released);
            assertNotEquals(directories.get(0), directories.get(1));
            assertEquals("a", result.assignments.getFirst().host.identity().get("hostname"));
            assertEquals("b", result.assignment().host.identity().get("hostname"));
        } finally { release.countDown(); service.close(); }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cannotReleaseAnAssignmentWithUncollectedJobsOrTuningPin(boolean pinned) throws Exception {
        setup(1, "a", "b");
        executions.put("a", (model, stop) -> {
            model.trial.assignment().pinned = pinned;
            if (!pinned) AutoLlmFileUtil.write(store.directory(campaign.id).resolve(model.trial.executionDirectory()).resolve("attempts/pilot/remote-job.json"), Map.of("id", "pending"));
            model.trial.nextStage = AutoLlmCampaign.Stage.GENERATION;
            model.trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET;
        });
        executions.put("b", (model, stop) -> fail("Cannot reassign before collection or after tuning"));
        try {
            service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            var result = store.load(campaign.id).trials.getFirst();
            assertEquals("a", result.targetId); assertEquals(1, result.assignments.size());
            assertFalse(result.assignment().released); assertEquals(0, localPreparations.get());
            assertEquals(AutoLlmCampaign.CampaignStatus.NEEDS_ATTENTION, store.load(campaign.id).status);
        } finally { service.close(); }
    }
    @Test void preparesLocallyWhileWorkerIsBusyWithoutLaunchingTheTrialTwice() throws Exception {
        setup(2, "a");
        campaign.trials.get(1).nextStage = AutoLlmCampaign.Stage.GENERATION;
        campaign.trials.get(1).status = AutoLlmCampaign.TrialStatus.PENDING; store.save(campaign);
        var remoteEntered = new CountDownLatch(1); var finishRemote = new CountDownLatch(1);
        var localEntered = new CountDownLatch(1); var finishLocal = new CountDownLatch(1);
        preparation = (model, stop) -> {
            localEntered.countDown(); assertTrue(finishLocal.await(10, TimeUnit.SECONDS));
            model.trial.nextStage = AutoLlmCampaign.Stage.PREPARATION; model.trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET;
        };
        executions.put("a", (model, stop) -> {
            if (model.trial.number == 1) { remoteEntered.countDown(); assertTrue(finishRemote.await(10, TimeUnit.SECONDS)); }
            model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(remoteEntered.await(10, TimeUnit.SECONDS)); assertTrue(localEntered.await(10, TimeUnit.SECONDS));
            service.drainTarget(campaign.id, "a", false);
            assertEquals(1, localPreparations.get());
            assertNull(store.load(campaign.id).trials.get(1).targetId);
            finishLocal.countDown(); await(() -> store.load(campaign.id).trials.get(1).status == AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET);
            assertEquals("trials/002", store.load(campaign.id).trials.get(1).directory);
            finishRemote.countDown(); await(() -> store.load(campaign.id).status == AutoLlmCampaign.CampaignStatus.WAITING_FOR_TARGETS);
            service.resumeTarget(campaign.id, "a"); await(() -> service.active() == null);
            assertEquals("SUCCEEDED", store.load(campaign.id).status.name()); assertEquals(1, localPreparations.get());
        } finally { finishRemote.countDown(); finishLocal.countDown(); service.close(); }
    }
    @Test void campaignApprovalIsRequiredAndRejectsAStaleRevision() throws Exception {
        setup(1, "a"); campaign.approvedProposal = null; campaign.approvedTargets.clear(); store.save(campaign);
        try {
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, false, Set.of(), null));
            assertNull(service.active());
            assertThrows(IllegalStateException.class, () -> service.approve(campaign.id, "stale"));
            var proposal = service.proposal(campaign.id).details();
            service.approve(campaign.id, proposal.digest());
            assertEquals(proposal.digest(), service.proposal(campaign.id).details().approvedDigest());
            service.selectProposal(campaign.id, Set.of("a"));
            assertEquals(proposal.digest(), service.proposal(campaign.id).details().digest());
            executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
            service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            assertEquals("SUCCEEDED", store.load(campaign.id).status.name());
        } finally { service.close(); }
    }
    @Test void approvalRequiresAnExplicitModelAndReviewsModelAndReasoningChanges() throws Exception {
        setup(1, "a");
        try {
            var config = AutoLlmFileUtil.JSON.valueToTree(campaign.config);
            var codex = (tools.jackson.databind.node.ObjectNode) config.path("generation");
            codex.putNull("model"); campaign.config = AutoLlmFileUtil.JSON.treeToValue(config, AutoLlmConfig.class); store.save(campaign);
            var implicit = service.proposal(campaign.id).details();
            assertFalse(implicit.generation().ready()); assertNull(implicit.generation().model());
            assertTrue(implicit.generation().approvalLine().contains("NOT SELECTED"));
            assertTrue(assertThrows(IllegalStateException.class, () -> service.approve(campaign.id, implicit.digest())).getMessage().contains("generation.model"));
            campaign.approvedProposal = implicit.digest(); store.save(campaign);
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, false, Set.of(), null));
            codex.put("model", "chosen-model"); campaign.config = AutoLlmFileUtil.JSON.treeToValue(config, AutoLlmConfig.class); store.save(campaign);
            var explicit = service.proposal(campaign.id).details();
            assertTrue(explicit.generation().ready()); assertEquals("chosen-model", explicit.generation().model());
            assertTrue(explicit.generation().approvalLine().contains("reasoning effort agent default (not pinned)"));
            service.approve(campaign.id, explicit.digest());
            codex.put("model", "different-model"); codex.put("reasoningEffort", "high");
            campaign.config = AutoLlmFileUtil.JSON.treeToValue(config, AutoLlmConfig.class); store.save(campaign);
            var changed = service.proposal(campaign.id).details();
            assertEquals("high", changed.generation().reasoningEffort()); assertTrue(changed.generation().approvalLine().contains("high (campaign setting)"));
            var failure = assertThrows(AutoLlmNormalization.ApprovalMismatch.class, () -> service.approve(campaign.id, explicit.digest()));
            var paths = new HashSet<String>(); for (var difference : failure.differences) paths.add(difference.path());
            assertEquals(Set.of("configuration.generation.model", "configuration.generation.reasoningEffort"), paths);
        } finally { service.close(); }
    }
    @Test void stockControlNeedsItsOwnApprovalAndNoModel() throws Exception {
        setup(1, "a");
        try {
            var config = AutoLlmFileUtil.JSON.valueToTree(campaign.config);
            var generation = (tools.jackson.databind.node.ObjectNode) config.path("generation");
            assertFalse(generation.required("stockControl").booleanValue());
            generation.put("stockControl", true);
            campaign.config = AutoLlmFileUtil.JSON.treeToValue(config, AutoLlmConfig.class);
            store.save(campaign);
            assertThrows(AutoLlmNormalization.ApprovalMismatch.class, () -> service.approve(campaign.id, campaign.approvedProposal));
            generation.putNull("model");
            campaign.config = AutoLlmFileUtil.JSON.treeToValue(config, AutoLlmConfig.class);
            store.save(campaign);
            var review = (AutoLlmApprovalReview) AutoLlmApprovalReview.view(store, service.proposal(campaign.id), null, null, true);
            assertTrue(review.ready(), review.text());
            assertTrue(review.generation().stockControl());
            assertEquals(0, review.maxConcurrentSessions());
            assertEquals(0, review.maxRepairs());
            assertTrue(review.text().contains("Stock control"));
            assertFalse(review.text().contains("MODEL REQUIRED"));
            service.approve(campaign.id, review.digest());
        } finally { service.close(); }
    }
    @Test void approvalReportsExactBudgetSeedDatasetAndWorkerChanges() throws Exception {
        setup(1, "a", "b");
        try {
            String digest = service.proposal(campaign.id).details().digest();
            var unknown = assertThrows(AutoLlmNormalization.ApprovalMismatch.class, () -> service.approve(campaign.id, "0".repeat(64)));
            assertEquals("UNKNOWN_PROPOSAL_DIGEST", unknown.code); assertTrue(unknown.differences.isEmpty());
            var changed = AutoLlmFileUtil.JSON.valueToTree(campaign.config);
            ((tools.jackson.databind.node.ObjectNode) changed.path("tuning")).put("evaluations", 42);
            campaign.config = AutoLlmFileUtil.JSON.treeToValue(changed, AutoLlmConfig.class);
            campaign.reviewedTargets.remove("b"); store.save(campaign);
            AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/seeds.json"), List.of(Map.of("seed", 17)));
            Path input = temp.resolve("new-input.txt"); Files.writeString(input, "second identity");
            campaign.config = campaign.config.withPaths(input.toString(), input.toString()); store.save(campaign);
            var failure = assertThrows(AutoLlmNormalization.ApprovalMismatch.class, () -> service.approve(campaign.id, digest));
            assertEquals("PROPOSAL_CHANGED", failure.code);
            var paths = new HashSet<String>(); for (var difference : failure.differences) paths.add(difference.path());
            assertTrue(paths.containsAll(Set.of("configuration.tuning.evaluations", "seeds[0]", "training[0]", "testing[0]", "targets.b.selected")), paths.toString());
            assertTrue(Files.isRegularFile(store.directory(campaign.id).resolve("control/proposals/" + digest + ".json")));
        } finally { service.close(); }
    }
    @Test void pendingCancellationCannotBeResumedWhenRecoveryReportsItUnavailable() throws Exception {
        setup(1, "a"); campaign.status = AutoLlmCampaign.CampaignStatus.CANCELLATION_PENDING; store.save(campaign);
        try {
            assertFalse(service.recovery(campaign.id).resumeCampaign().allowed());
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, true, Set.of(), null));
            assertNull(service.active()); assertEquals(AutoLlmCampaign.CampaignStatus.CANCELLATION_PENDING, store.load(campaign.id).status);
        } finally { service.close(); }
    }
    @Test void waitingRemoteCampaignCanResumeWhenRecoveryReportsItAvailable() throws Exception {
        setup(1, "a"); campaign.status = AutoLlmCampaign.CampaignStatus.WAITING_FOR_REMOTE; store.save(campaign);
        executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
        try {
            assertTrue(service.recovery(campaign.id).resumeCampaign().allowed());
            service.start(campaign.id, true, Set.of(), null); await(() -> service.active() == null);
            assertEquals(AutoLlmCampaign.CampaignStatus.SUCCEEDED, store.load(campaign.id).status);
        } finally { service.close(); }
    }
    @Test void reservationFailureDoesNotPublishActiveOrLeakTheWorkspaceLock() throws Exception {
        setup(1, "a");
        try {
            doThrow(new java.io.UncheckedIOException(new java.io.IOException("Reservation write failed"))).when(store).reserve(campaign.id);
            assertThrows(java.io.UncheckedIOException.class, () -> service.start(campaign.id, false, Set.of(), null));
            assertNull(service.active()); assertEquals("DRAFT", store.load(campaign.id).status.name());
            try (var lease = store.lock()) { assertTrue(lease.lock().isValid()); }
            doCallRealMethod().when(store).reserve(campaign.id);
            executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
            service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            assertEquals("SUCCEEDED", store.load(campaign.id).status.name());
        } finally { service.close(); }
    }
    @Test void approvingStoppedAmendmentPersistsSeedsWithoutDispatching() throws Exception {
        setup(1, "a");
        try {
            var stopped = store.load(campaign.id);
            stopped.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED;
            stopped.proposedTrials = 3;
            store.save(stopped);
            var review = service.proposal(stopped.id).details();
            service.approve(stopped.id, review.digest());
            var approved = store.load(stopped.id);
            assertNull(service.active());
            assertEquals(stopped.status, approved.status);
            assertNull(approved.proposedTrials);
            assertEquals(3, approved.trials.size());
            assertEquals(review.digest(), service.proposal(stopped.id).details().digest());
        } finally { service.close(); }
    }
    @Test void qualificationFailureIsSeparateFromParameterLimitsAndSubsetMustBeExplicit() throws Exception {
        setup(1, "a", "b"); endpoints.put("a", "same"); endpoints.put("b", "same");
        for (var t : campaign.targets.values()) {
            t.baselineReady = false;
            Files.delete(store.directory(campaign.id).resolve(t.directory).resolve("baseline-preflight/check/execution/check.json"));
        }
        store.save(campaign);
        try {
            var result = service.baselineCheck(campaign.id, Set.of());
            assertFalse(result.ready()); assertEquals(1, result.failedTargets().size());
            assertEquals(1, result.qualifiedTargets().size());
            var failure = result.targets().get(result.failedTargets().getFirst());
            assertNull(failure.parameters());
            assertTrue(failure.problem().message().contains("Duplicate resolved SSH endpoint"));
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, false, Set.of(), null));
            assertNull(service.active());
            String healthy = result.qualifiedTargets().getFirst();
            executions.put(healthy, (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
            service.selectProposal(campaign.id, Set.of(healthy)); service.approve(campaign.id, service.proposal(campaign.id).details().digest()); service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            var saved = store.load(campaign.id);
            assertEquals(healthy, saved.trials.getFirst().targetId);
            assertTrue(saved.targets.get(result.failedTargets().getFirst()).draining);
        } finally { service.close(); }
    }
    @Test void qualificationChecksOnlySelectedUnreadyWorkersAgainstTheController() throws Exception {
        setup(1, "a", "b");
        campaign.localPreparation.baselineReady = false;
        for (var target : campaign.targets.values()) target.baselineReady = false;
        store.save(campaign);
        try {
            var subset = service.baselineCheck(campaign.id, Set.of("a"));
            assertTrue(subset.ready());
            assertEquals(Set.of("a"), subset.targets().keySet());
            assertFalse(store.load(campaign.id).targets.get("b").baselineReady);
            searchSpaces.put("a", Map.of("unexpected", "rebuild"));
            searchSpaces.put("b", Map.of("different", "search space"));
            var expanded = service.baselineCheck(campaign.id, Set.of("a", "b"));
            assertEquals(List.of("a"), expanded.qualifiedTargets());
            assertEquals(List.of("b"), expanded.failedTargets());
            assertTrue(expanded.targets().get("b").problem().message().contains("differ from the qualified pool"));
            searchSpaces.remove("b");
            assertTrue(service.baselineCheck(campaign.id, Set.of("b")).ready());
        } finally { service.close(); }
    }
    @Test void remoteStatusIsCopiedOnPublicationAndRetainsNullFields() {
        var context = new AutoLlmExecutionContext("id", "targets/a", temp, "prompt");
        var status = new LinkedHashMap<String,Object>();
        status.put("status", "RUNNING");
        status.put("failure", null);
        context.setRemote(status);
        status.clear();

        var snapshot = context.snapshot();
        assertEquals("RUNNING", snapshot.remote().get("status"));
        assertTrue(snapshot.remote().containsKey("failure"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.remote().clear());
        context.setRemote(null);
        assertNull(context.snapshot().remote());
        assertEquals("RUNNING", snapshot.remote().get("status"));
    }

    @Test void nestedTargetRootsKeepTheServerWorkspaceLeaseAndIsolateTrialPaths() throws Exception {
        var namespace = Path.of("/work/campaigns/id/targets/a");
        assertEquals(Path.of("/work"), es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadPathUtil.workspace(namespace));
        assertEquals(Path.of("/work"), es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadPathUtil.workspace(Path.of("/work/campaigns/screening")));
        var context = new AutoLlmExecutionContext("id", "targets/a", temp, "prompt");
        context.trial = new AutoLlmCampaign.Trial();
        var attempt = new AutoLlmCampaign.Attempt(); attempt.directory = "targets/a/trials/001/attempts/001-generation";
        context.trial.attempts.add(attempt);
        var snapshot = context.snapshot();
        assertEquals(attempt.directory, snapshot.trial().attempts.getFirst().directory);
        assertEquals(temp.resolve(attempt.directory), context.path(attempt.directory));
        attempt.status = AutoLlmCampaign.AttemptStatus.SUCCEEDED;
        assertEquals("RUNNING", snapshot.trial().attempts.getFirst().status.name());

    }
    @Test void runsTwoTrialsConcurrentlyAndIsolatesOneTargetsFailure() throws Exception {
        setup(3, "a", "b"); var entered = new CountDownLatch(2); var finish = new CountDownLatch(1);
        executions.put("a", (model, stop) -> { entered.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); if (model.trial.number == 1) throw new IllegalStateException("Unattributed build failure"); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        executions.put("b", (model, stop) -> { entered.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(entered.await(10, TimeUnit.SECONDS), "Both targets must enter before either finishes");
            var active = store.load(campaign.id); assertEquals("a", active.trials.get(0).targetId); assertEquals("b", active.trials.get(1).targetId);
            finish.countDown(); await(() -> service.active() == null);
            var result = store.load(campaign.id); assertEquals("NEEDS_ATTENTION", result.status.name()); assertEquals("BLOCKED", result.trials.get(0).status.name());
            assertEquals("SUCCEEDED", result.trials.get(2).status.name()); assertTrue(Set.of("a", "b").contains(result.trials.get(2).targetId)); assertEquals(103, result.trials.get(2).tuningSeed);
            assertEquals("READY", result.targets.get("a").status.name()); assertEquals("HEALTHY", result.targets.get("a").getHealth()); assertEquals(0, result.trials.get(0).repairTurns);
        } finally { finish.countDown(); service.close(); }
    }
    @Test void enrollsWhileBusyAndDrainsWithoutMovingTheAssignedTrial() throws Exception {
        setup(3, "a"); var entered = new CountDownLatch(1); var finish = new CountDownLatch(1);
        executions.put("a", (model, stop) -> { entered.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        executions.put("b", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(entered.await(10, TimeUnit.SECONDS)); service.drainTarget(campaign.id, "a", false);
            assertThrows(IllegalStateException.class, () -> service.drainTarget(campaign.id, "a", true));
            service.addTarget(campaign.id, "b", server("b")); await(() -> store.load(campaign.id).targets.get("b").baselineReady); service.approve(campaign.id, service.proposal(campaign.id).details().digest()); service.addTarget(campaign.id, "b", server("b")); await(() -> store.load(campaign.id).targets.get("b").baselineReady); service.approve(campaign.id, service.proposal(campaign.id).details().digest());
            await(() -> store.load(campaign.id).trials.get(2).status == AutoLlmCampaign.TrialStatus.SUCCEEDED);
            var busy = store.load(campaign.id); assertEquals("a", busy.trials.get(0).targetId); assertEquals("b", busy.trials.get(1).targetId); assertTrue(busy.targets.get("a").draining);
            finish.countDown(); await(() -> service.active() == null); assertEquals("SUCCEEDED", store.load(campaign.id).status.name());
            assertEquals(2, store.load(campaign.id).targets.size()); service.drainTarget(campaign.id, "a", true);
            assertThrows(IllegalArgumentException.class, () -> service.addTarget(campaign.id, "b", server("a")));
        } finally { finish.countDown(); service.close(); }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void operatorCanFailAReconciledBlockedTrialAndReleaseItsTarget(boolean drained) throws Exception {
        setup(3, "a", "b"); var finish = new CountDownLatch(1); var nextTrial = new CountDownLatch(1); var entered = new CountDownLatch(1); var allowFailure = new CountDownLatch(1);
        var problem = new AutoLlmFailureUtil.Failure(AutoLlmFailureUtil.Category.UNKNOWN, "IRACE_SAMPLING_FAILED",
                "IRACE exhausted model sampling", List.of("runner.R.stderr.log"), false, "Inspect the sampler");
        executions.put("a", (model, stop) -> {
            var trial = model.trial;
            if (trial.number == 1) { entered.countDown(); assertTrue(allowFailure.await(10, TimeUnit.SECONDS)); trial.status = AutoLlmCampaign.TrialStatus.BLOCKED; trial.problem = problem; trial.failure = "Original R failure"; return; }
            nextTrial.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        executions.put("b", (model, stop) -> { assertTrue(finish.await(10, TimeUnit.SECONDS)); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        try {
            service.start(campaign.id, false, Set.of(), null);
            assertTrue(entered.await(10, TimeUnit.SECONDS)); if (drained) service.drainTarget(campaign.id, "a", false); allowFailure.countDown();
            await(() -> store.load(campaign.id).trials.getFirst().status == AutoLlmCampaign.TrialStatus.BLOCKED);
            assertThrows(IllegalArgumentException.class, () -> service.failTrial(campaign.id, 1, " "));
            assertThrows(IllegalStateException.class, () -> service.failTrial(campaign.id, 2, "Running trial"));
            Path evidence = store.directory(campaign.id).resolve(store.load(campaign.id).trials.getFirst().executionDirectory()).resolve("error.log");
            Files.createDirectories(evidence.getParent()); Files.writeString(evidence, "Original evidence");
            Path remote = evidence.getParent().resolve("remote-job.json"); Files.writeString(remote, "{}");
            assertThrows(IllegalStateException.class, () -> service.failTrial(campaign.id, 1, "Sampling exhausted"));
            assertEquals("BLOCKED", store.load(campaign.id).trials.getFirst().status.name());
            Files.delete(remote);
            if (drained) service.drainTarget(campaign.id, "a", false);
            service.failTrial(campaign.id, 1, "Sampling exhausted");
            if (drained) {
                var waiting = store.load(campaign.id);
                assertTrue(waiting.targets.get("a").draining); assertEquals("DRAINING", waiting.targets.get("a").status.name());
                assertEquals("WAITING_FOR_TARGET", waiting.trials.get(2).status.name());
                service.resumeTarget(campaign.id, "a");
            }
            assertTrue(nextTrial.await(10, TimeUnit.SECONDS));
            service.failTrial(campaign.id, 1, "Repeated request");
            var saved = store.load(campaign.id); var failed = saved.trials.getFirst();
            assertEquals("FAILED", failed.status.name()); assertEquals(problem, failed.problem); assertEquals("Original R failure", failed.failure);
            assertEquals(101L, failed.tuningSeed); assertEquals(0, failed.repairTurns);
            assertEquals("Original evidence", Files.readString(evidence));
            assertEquals("a", saved.trials.get(2).targetId); assertEquals(3, saved.targets.get("a").assignedTrial);
            String events = Files.readString(store.directory(campaign.id).resolve("campaign-events.jsonl"));
            int dispositionEvents = 0;
            for (String line : events.split("\n")) if (line.contains("trial-failed-by-operator")) dispositionEvents++;
            assertEquals(1, dispositionEvents);
            assertTrue(events.contains("Sampling exhausted"));
            finish.countDown(); await(() -> service.active() == null);
            assertEquals("COMPLETED_WITH_FAILURES", store.load(campaign.id).status.name());
            assertEquals("FAILED", service.failTrial(campaign.id, 1, "Repeated after completion").trials.getFirst().status.name());
        } finally { allowFailure.countDown(); finish.countDown(); service.close(); }
    }
    @Test void duplicateResolvedEndpointCannotStartASecondWorkload() throws Exception {
        setup(1, "a"); var entered = new CountDownLatch(1); var finish = new CountDownLatch(1);
        campaign.targets.get("a").endpoint = "127.0.0.1:22"; store.save(campaign); endpoints.put("b", "127.0.0.1:22");
        executions.put("a", (model, stop) -> { entered.countDown(); finish.await(10, TimeUnit.SECONDS); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(entered.await(10, TimeUnit.SECONDS)); service.addTarget(campaign.id, "b", server("b"));
            await(() -> store.load(campaign.id).targets.get("b").status == AutoLlmCampaign.TargetStatus.NEEDS_ATTENTION);
            assertTrue(store.load(campaign.id).targets.get("b").problem.message().contains("Duplicate"));
        } finally { finish.countDown(); service.close(); }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void resumesOnlyTheChosenTrialOrRequalifiesItsServerWhileOtherWorkContinues(boolean requalify) throws Exception {
        setup(2, "a", "b"); var finish = new CountDownLatch(1); var resumed = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        executions.put("a", (model, stop) -> {
            var trial = model.trial;
            if (calls.getAndIncrement() == 0) { trial.status = AutoLlmCampaign.TrialStatus.BLOCKED; trial.failure = "original"; return; }
            assertEquals(1, trial.number); assertEquals(101L, trial.tuningSeed);
            resumed.countDown(); assertTrue(finish.await(10, TimeUnit.SECONDS)); trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED;
        });
        executions.put("b", (model, stop) -> { assertTrue(finish.await(10, TimeUnit.SECONDS)); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        try {
            service.start(campaign.id, false, Set.of(), null);
            await(() -> store.load(campaign.id).trials.getFirst().status == AutoLlmCampaign.TrialStatus.BLOCKED);
            assertTrue(service.recovery(campaign.id).trials().get(1).resume().allowed());
            assertFalse(service.recovery(campaign.id).trials().get(2).resume().allowed());
            if (requalify) service.requalifyTarget(campaign.id, "a"); else service.resumeTrial(campaign.id, 1);
            assertTrue(resumed.await(10, TimeUnit.SECONDS));
            assertFalse(service.recovery(campaign.id).trials().get(1).resume().allowed());
            assertThrows(IllegalStateException.class, () -> service.resumeTrial(campaign.id, 1));
            assertThrows(IllegalStateException.class, () -> service.requalifyTarget(campaign.id, "b"));
            assertEquals("TUNING", store.load(campaign.id).trials.get(1).status.name());
            assertEquals(2, calls.get());
            finish.countDown(); await(() -> service.active() == null);
            assertEquals("SUCCEEDED", store.load(campaign.id).status.name());
            assertTrue(Files.readString(store.directory(campaign.id).resolve("campaign-events.jsonl")).contains(requalify ? "target-requalification-requested" : "trial-resumed-by-operator"));
        } finally { finish.countDown(); service.close(); }
    }
    @Test void failsAnInterruptedTrialBeforeResumingAStoppedCampaign() throws Exception {
        setup(2, "a");
        var trial = campaign.trials.getFirst(); trial.targetId = "a"; trial.directory = "targets/a/trials/001";
        trial.status = AutoLlmCampaign.TrialStatus.INTERRUPTED; trial.failure = "Saved R failure";
        campaign.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED; campaign.targets.get("a").draining = true; store.save(campaign);
        executions.put("a", (model, stop) -> { assertEquals(2, model.trial.number); model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED; });
        try {
            try (var lock = store.lock()) {
                assertThrows(IllegalStateException.class, () -> service.failTrial(campaign.id, 1, "Sampling exhausted"));
            }
            var failed = service.failTrial(campaign.id, 1, "Sampling exhausted");
            assertEquals("INTERRUPTED", failed.status.name()); assertEquals("FAILED", failed.trials.getFirst().status.name());
            assertEquals("Saved R failure", failed.trials.getFirst().failure); assertTrue(failed.targets.get("a").draining);
            assertNull(service.active());
            service.start(campaign.id, true, Set.of(), null); await(() -> store.load(campaign.id).status == AutoLlmCampaign.CampaignStatus.WAITING_FOR_TARGETS);
            service.resumeTarget(campaign.id, "a"); await(() -> service.active() == null);
            var result = store.load(campaign.id);
            assertEquals("FAILED", result.trials.getFirst().status.name()); assertEquals("SUCCEEDED", result.trials.get(1).status.name());
            assertEquals("COMPLETED_WITH_FAILURES", result.status.name());
        } finally { service.close(); }
    }
    @Test void cancellationReachesAllActiveTargetsBeforeReleasingOwnership() throws Exception {
        setup(2, "a", "b"); var entered = new CountDownLatch(2); var stopped = new CountDownLatch(2);
        Execution running = (model, stop) -> {
            entered.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!stop.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(stop.getAsBoolean()); model.trial.status = AutoLlmCampaign.TrialStatus.INTERRUPTED; stopped.countDown();
        };
        executions.put("a", running); executions.put("b", running);
        try {
            service.start(campaign.id, false, Set.of(), null); assertTrue(entered.await(10, TimeUnit.SECONDS)); service.cancel(campaign.id);
            assertTrue(stopped.await(10, TimeUnit.SECONDS)); await(() -> service.active() == null);
            assertEquals("CANCELLED", store.load(campaign.id).status.name());
            assertFalse(Files.exists(temp.resolve("operation-reservation.json")));
        } finally { service.close(); }
    }
    @ParameterizedTest @ValueSource(booleans = {false, true})
    void canonicalIntegrityFailureStopsDispatchAcrossThePool(boolean sharedInput) throws Exception {
        setup(2, "a"); Path frozen = sharedInput ? temp.resolve("input.txt") : store.directory(campaign.id).resolve("control/sota.json");
        AutoLlmFileUtil.write(store.directory(campaign.id).resolve("control/canonical-hashes.json"), Map.of(sharedInput ? frozen.toString() : "control/sota.json", AutoLlmFileUtil.hash(frozen)));
        var entered = new CountDownLatch(1);
        executions.put("a", (model, stop) -> {
            entered.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!stop.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
            assertTrue(stop.getAsBoolean()); model.trial.status = AutoLlmCampaign.TrialStatus.INTERRUPTED;
        });
        try {
            service.approve(campaign.id, service.proposal(campaign.id).details().digest());
            service.start(campaign.id, false, Set.of(), null); assertTrue(entered.await(10, TimeUnit.SECONDS)); Files.writeString(frozen, "changed");
            service.addTarget(campaign.id, "b", server("b")); await(() -> service.active() == null);
            var result = store.load(campaign.id); assertEquals("NEEDS_ATTENTION", result.status.name()); assertNotNull(result.problem); assertEquals(AutoLlmFailureUtil.Category.INTEGRITY, result.problem.category());
            assertNull(result.trials.get(1).targetId); assertEquals("REGISTERED", result.targets.get("b").status.name());
        } finally { service.close(); }
    }
    @Test void resumesPinnedTrialOnItsOriginalServerAndKeepsItsSeed() throws Exception {
        setup(1, "a", "b"); var trial = campaign.trials.getFirst(); trial.targetId = "a"; trial.directory = "targets/a/trials/001"; trial.status = AutoLlmCampaign.TrialStatus.INTERRUPTED;
        campaign.status = AutoLlmCampaign.CampaignStatus.INTERRUPTED; campaign.targets.get("a").draining = true; campaign.targets.get("a").assignedTrial = 1; store.save(campaign);
        executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
        executions.put("b", (model, stop) -> fail("Pinned trial migrated"));
        try {
            service.start(campaign.id, true, Set.of(), null); await(() -> store.load(campaign.id).status == AutoLlmCampaign.CampaignStatus.WAITING_FOR_TARGETS);
            assertNotNull(service.active()); assertNull(store.load(campaign.id).targets.get("a").assignedTrial); service.resumeTarget(campaign.id, "a"); await(() -> service.active() == null);
            var result = store.load(campaign.id).trials.getFirst(); assertEquals("a", result.targetId); assertEquals(101, result.tuningSeed); assertEquals("SUCCEEDED", result.status.name());
        } finally { service.close(); }
    }
    private Path leftoverJob() {
        var assignment = savedAssignment(1, "a"); assignment.released = true;
        var trial = campaign.trials.getFirst(); trial.activeAssignmentId = null; trial.targetId = null;
        trial.status = AutoLlmCampaign.TrialStatus.WAITING_FOR_TARGET;
        Path job = store.directory(campaign.id).resolve(assignment.directory).resolve("attempts/004-tuning");
        AutoLlmFileUtil.write(job.resolve("remote-job.json"), Map.of("id", "finished-after-disconnect"));
        return job;
    }
    @Test void completionCollectsJobsOfReleasedAssignmentsBeforeReleasingTheWorkspace() throws Exception {
        setup(1, "a"); Path job = leftoverJob(); store.save(campaign);
        collection = (model, stop) -> AutoLlmFileUtil.write(job.resolve("collection-completed.json"), Map.of());
        executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
        try {
            service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            assertEquals(AutoLlmCampaign.CampaignStatus.SUCCEEDED, store.load(campaign.id).status);
            assertFalse(Files.exists(temp.resolve("operation-reservation.json")));
        } finally { service.close(); }
    }
    @Test void completedCampaignResumesOnlyToCollectLeftoverJobsEvenWithoutAnAssignmentRecord() throws Exception {
        setup(1, "a"); Path job = leftoverJob();
        campaign.trials.getFirst().assignments.clear();
        campaign.trials.getFirst().status = AutoLlmCampaign.TrialStatus.FAILED;
        campaign.status = AutoLlmCampaign.CampaignStatus.COMPLETED_WITH_FAILURES; store.save(campaign);
        collection = (model, stop) -> AutoLlmFileUtil.write(job.resolve("collection-completed.json"), Map.of());
        executions.put("a", (model, stop) -> fail("Terminal trials must not run again"));
        try {
            service.start(campaign.id, true, Set.of(), null); await(() -> service.active() == null);
            var saved = store.load(campaign.id);
            assertEquals(AutoLlmCampaign.CampaignStatus.COMPLETED_WITH_FAILURES, saved.status);
            assertEquals(AutoLlmCampaign.TrialStatus.FAILED, saved.trials.getFirst().status);
            assertFalse(Files.exists(temp.resolve("operation-reservation.json")));
            assertThrows(IllegalStateException.class, () -> service.start(campaign.id, true, Set.of(), null));
        } finally { service.close(); }
    }
    @Test void uncollectableLeftoverJobsNeedAttentionInsteadOfCompletion() throws Exception {
        setup(1, "a"); leftoverJob(); store.save(campaign);
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        collection = (model, stop) -> { attempts.incrementAndGet(); throw new ExecutionTargetException("Offline"); };
        executions.put("a", (model, stop) -> model.trial.status = AutoLlmCampaign.TrialStatus.SUCCEEDED);
        try {
            service.start(campaign.id, false, Set.of(), null); await(() -> service.active() == null);
            assertEquals(AutoLlmCampaign.CampaignStatus.NEEDS_ATTENTION, store.load(campaign.id).status);
            assertEquals(1, attempts.get());
            assertTrue(Files.exists(temp.resolve("operation-reservation.json")));
        } finally { service.close(); }
    }
}
