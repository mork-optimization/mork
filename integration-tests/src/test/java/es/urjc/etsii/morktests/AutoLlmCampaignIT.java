package es.urjc.etsii.morktests;

import es.urjc.etsii.grafo.autoconfig.autollm.*;
import org.junit.jupiter.api.Test;
import es.urjc.etsii.grafo.autoconfig.screening.*;
import es.urjc.etsii.grafo.config.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.File;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class AutoLlmCampaignIT {
    @TempDir(cleanup = org.junit.jupiter.api.io.CleanupMode.ON_SUCCESS) Path temp;
    @Test void realMorkAndIraceCompleteCampaignThroughHttpApi() throws Exception { campaign(false); }
    @Test void approvedScreeningSelectionIsReusedWithANewBaselineThroughSsh() throws Exception { campaign(true); }
    private void campaign(boolean remote) throws Exception {
        Path repo = temp.resolve("baseline"); Files.createDirectories(repo.resolve("src/main/java"));
        Files.writeString(repo.resolve("src/main/java/Original.java"), "public class Original {}\n");
        Files.writeString(repo.resolve("instance.txt"), "integration instance\n");
        Files.writeString(repo.resolve("instance-second.txt"), "another integration instance\n");
        Files.writeString(repo.resolve("training.index"), repo.resolve("instance.txt") + "\n" + repo.resolve("instance-second.txt") + "\n");
        Files.writeString(repo.resolve("sota.json"), "{\"$component\":\"SimpleAlgorithm\",\"constructive\":{\"$component\":\"FasterInvertedConstructive\",\"sumThis\":-10.0},\"improver\":{\"$component\":\"IncrementImprover\"}}");
        git(repo, "init"); git(repo, "add", "."); git(repo, "-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-m", "baseline");
        String java = Path.of(System.getProperty("java.home"), "bin/java").toString();
        var classpath = new ArrayList<String>(); for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) classpath.add(Path.of(entry).toAbsolutePath().toString());
        String cp = String.join(File.pathSeparator, classpath);
        try (var ssh = remote ? new SshIntegrationUtil(temp.resolve("ssh")) : null;
             var second = remote ? new SshIntegrationUtil(temp.resolve("ssh-second")) : null) {
        Path codex = temp.resolve("codex-fixture");
        Files.writeString(codex, "#!/bin/sh\nexec '" + java.replace("'", "'\\''") + "' -cp '" + cp.replace("'", "'\\''") + "' " + AutoLlmFixture.class.getName() + " \"$@\"\n"); assertTrue(codex.toFile().setExecutable(true));
        Path workspace = temp.resolve("campaigns"), parentExecution = temp.resolve("parent/execution");
        var command = List.of(java, "-Dmork.execution.directory=" + parentExecution, "-cp", cp, "es.urjc.etsii.grafo.autoconfigtests.Main", "--autollm", "--server.port=0", "--server.address=0.0.0.0", "--whitelist=ACITestWhitelist", "--solver.benchmark=false", "--instances.preload=false", "--instances.path.default=" + repo.resolve("training.index"), "--autollm.workspace=" + workspace);
        var parentBuilder = new ProcessBuilder(command).directory(temp.toFile()).redirectErrorStream(true).redirectOutput(temp.resolve("parent.log").toFile());
        parentBuilder.environment().put("CODEX_HOME", temp.resolve("codex-home").toString());
        var parent = parentBuilder.start();
        try {
            // Includes screening, baseline replay, serial measurements through two aliases of one worker, and clean rebuild verification.
            long deadline = System.currentTimeMillis() + (remote ? 1_080_000 : 420_000);
            while (!Files.exists(parentExecution.resolve("readiness.json")) && parent.isAlive() && System.currentTimeMillis() < deadline) Thread.sleep(100);
            assertTrue(Files.exists(parentExecution.resolve("readiness.json")), () -> read(temp.resolve("parent.log")));
            int port = AutoLlmFileUtil.JSON.readTree(Files.readString(parentExecution.resolve("readiness.json"))).path("port").intValue();
            String base = "http://127.0.0.1:" + port + "/api/autollm";
            var client = HttpClient.newHttpClient();
            // The 32-worker fixture can oversubscribe a development host; allow its first objective before scoring.
            var settings = new AutoLlmConfig(new AutoLlmConfig.Project(repo.toString(), "HEAD", List.of(java, "-cp", cp, AutoLlmFixture.class.getName(), "build"), "target/project.jar", List.of("--whitelist=ACITestWhitelist", "--solver.benchmark=false")), workspace.toString(), remote ? 2 : 1, 1234L, 299,
                    "sota.json", null, "training.index", "training.index", new AutoLlmConfig.Generation(null, codex.toString(), null, null, "fixture-model", null, null, false), new AutoLlmConfig.Preparation(30_000L, 30_000L, 0, null, null, null, null, null), new AutoLlmConfig.Tuning(300, remote ? 1000L : 50L, remote ? 100L : 50L, false), new AutoLlmConfig.Comparison(2, 50L), new AutoLlmConfig.Execution(remote ? 32 : 1, 5000L, remote ? 600_000L : 30_000L, 30_000L, 30_000L, 30_000L, remote ? 300_000L : 30_000L, 180_000L, "256m", remote ? AutoLlmConfig.Target.SSH : AutoLlmConfig.Target.LOCAL, ssh == null ? null : ssh.ssh));
            if (remote) {
                var firstServer = ssh.ssh.screeningServer(); var next = second.ssh.screeningServer();
                var pool = new AutoLlmConfig.Ssh("server", ssh.ssh.runnerArtifact(), List.of(firstServer,
                        new AutoLlmConfig.Server("second", next.host(), next.workspace(), next.javaExecutable(), next.environment(), next.configFile(), 8, "256m")), null);
                settings = new AutoLlmConfig(settings.project(), settings.workspace(), settings.trials(), settings.seed(), settings.maxParameters(), settings.sotaFile(), settings.initialConfigurationsFile(), settings.trainingPath(), settings.comparisonPath(), settings.generation(), settings.preparation(), settings.tuning(), settings.comparison(),
                        new AutoLlmConfig.Execution(32, 5000L, 600_000L, 30_000L, 30_000L, 30_000L, 300_000L, 180_000L, "256m", AutoLlmConfig.Target.SSH, pool));
            }
            var capabilities = get(client, base + "/capabilities");
            assertEquals(8, capabilities.path("apiVersion").asInt()); assertEquals(AutoLlmCampaign.SCHEMA_VERSION, capabilities.path("checkpointVersion").asInt());
            assertTrue(Files.exists(workspace.resolve("session.json")));
            var probe = request(client, base + "/targets/probe", AutoLlmFileUtil.JSON.writeValueAsString(settings));
            assertEquals("RUNNING", probe.path("status").asString()); String probeId = probe.path("id").asString();
            do { Thread.sleep(100); probe = get(client, base + "/targets/probes/" + probeId); }
            while (probe.path("status").asString().equals("RUNNING") && System.currentTimeMillis() < deadline);
            assertEquals("SUCCEEDED", probe.path("status").asString(), probe.toString());
            assertTrue(Files.exists(workspace.resolve("target-probes/" + probeId + "/probe.json")));
            // Explicit disjoint datasets qualify directly on both execution targets, before any screening exists.
            var supplied = settings.withPaths("instance.txt", "instance-second.txt");
            String suppliedId = request(client, base + "/campaigns", AutoLlmFileUtil.JSON.writeValueAsString(supplied)).path("id").asString();
            var suppliedCheck = request(client, base + "/campaigns/" + suppliedId + "/baseline-check", "{}");
            assertTrue(suppliedCheck.path("withinLimit").asBoolean(), suppliedCheck.toString());
            var suppliedProposal = get(client, base + "/campaigns/" + suppliedId + "/proposal");
            assertEquals(0, suppliedProposal.path("overlap").asInt());
            assertEquals(1, suppliedProposal.path("training").size()); assertEquals(1, suppliedProposal.path("testing").size());
            assertFalse(Files.exists(workspace.resolve("screenings")));
            String python = remote ? ssh.ssh.screeningServer().environment().get("MORK_SELECTOR_PYTHON") : Path.of("../example-tsptw/venv/bin/python3").toAbsolutePath().normalize().toString();
            var screening = new InstanceScreeningConfig(repo.resolve("sota.json").toString(), null, 0.000001, 3.0, 1000L, 1, 0.95, python, 1, 1000L, null, 100L);
            var screeningRequest = new ScreeningJobService.Request(settings, screening, repo.resolve("training.index").toString(), 0.15);
            String screeningId = request(client, base + "/screenings", AutoLlmFileUtil.JSON.writeValueAsString(screeningRequest)).path("id").asString();
            assertEquals("DRAFT", get(client, base + "/screenings/" + screeningId).path("status").asString());
            request(client, base + "/screenings/" + screeningId + "/resume", "{}");
            tools.jackson.databind.JsonNode selection;
            do { Thread.sleep(200); selection = get(client, base + "/screenings/" + screeningId); }
            while (List.of("RUNNING", "WAITING_FOR_REMOTE", "CANCELLATION_PENDING").contains(selection.path("status").asString()) && System.currentTimeMillis() < deadline);
            assertEquals("READY_FOR_REVIEW", selection.path("status").asString(), selection.toString());
            assertEquals(2, selection.path("progress").path("initialTotal").asInt());
            assertEquals(2, selection.path("progress").path("initialCompleted").asInt());
            Path mirror = Path.of(selection.path("mirror").asString());
            var manifest = AutoLlmFileUtil.read(mirror.resolve("proposal/manifest.json"), ScreeningData.Manifest.class);
            assertEquals(100, manifest.settings().confirmationHorizonMillis());
            assertFalse(Files.exists(mirror.resolve("proposal/approved.json")), "Preparation must not approve automatically");
            var review = get(client, base + "/screenings/" + screeningId + "/review");
            assertEquals(1, review.path("proposal").path("trainingCount").asInt()); assertEquals(2, review.path("proposal").path("testingCount").asInt());
            settings = settings.withPaths(mirror.resolve("proposal/proposed-train.index").toString(), mirror.resolve("proposal/proposed-test.index").toString());
            String reference = es.urjc.etsii.grafo.util.InstancePathUtil.list(settings.trainingPath()).getFirst();
            Map<String,Map<String,String>> originalInputs = AutoLlmFileUtil.read(mirror.resolve("data/original-inputs.json"), new tools.jackson.core.type.TypeReference<>() {});
            String originalReference = null;
            for (var input : originalInputs.entrySet()) if (input.getValue().get("path").equals(reference)) originalReference = input.getKey();
            assertNotNull(originalReference);
            var datasetRequest = new AutoLlmDatasetLibrary.Request(settings, "Reusable fixture", null);
            var datasetReview = request(client, base + "/datasets/preview", AutoLlmFileUtil.JSON.writeValueAsString(datasetRequest));
            var published = request(client, base + "/datasets", AutoLlmFileUtil.JSON.writeValueAsString(new AutoLlmDatasetLibrary.Request(settings, "Reusable fixture", datasetReview.path("digest").asString())));
            settings = settings.withPaths(published.path("trainingPath").asString(), published.path("comparisonPath").asString());
            reference = es.urjc.etsii.grafo.util.InstancePathUtil.list(settings.trainingPath()).getFirst();
            // Cleanup removes the original screening executable and payloads. Only the project library remains.
            var cleanup = request(client, base + "/cleanup/plan", AutoLlmFileUtil.JSON.writeValueAsString(new AutoLlmCleanup.Selection("screening", screeningId, null, false, true)));
            assertEquals(0, cleanup.path("blockers").size(), cleanup.toString());
            var removed = request(client, base + "/cleanup/apply", AutoLlmFileUtil.JSON.writeValueAsString(Map.of("digest", cleanup.path("digest").asString())));
            assertEquals("SUCCEEDED", removed.path("status").asString(), removed.toString()); assertFalse(Files.exists(mirror));
            Files.writeString(repo.resolve("src/main/java/Original.java"), "public class Original { public static final int REVISION = 2; }\n");
            git(repo, "add", "src/main/java/Original.java"); git(repo, "-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-m", "new baseline using saved datasets");
            var arguments = new ArrayList<>(settings.project().runArguments()); arguments.add("--instances.path.reference=" + originalReference);
            settings = new AutoLlmConfig(new AutoLlmConfig.Project(settings.project().repository(), settings.project().ref(), settings.project().buildCommand(), settings.project().artifact(), arguments), settings.workspace(), settings.trials(), settings.seed(), settings.maxParameters(), settings.sotaFile(), settings.initialConfigurationsFile(), settings.trainingPath(), settings.comparisonPath(), settings.generation(), settings.preparation(), settings.tuning(), settings.comparison(), settings.execution());
            String targetId = remote ? "server" : "local";
            var created = request(client, base + "/campaigns", AutoLlmFileUtil.JSON.writeValueAsString(settings));
            String id = created.path("id").stringValue();
            var metadata = request(client, base + "/campaigns/" + id + "/baseline-check", "{}"); assertTrue(metadata.path("ready").asBoolean(), metadata.toString());
            var draft = AutoLlmFileUtil.read(workspace.resolve(id).resolve("campaign.json"), AutoLlmCampaign.class); assertEquals("DRAFT", draft.status.name());
            assertNotEquals("HEAD", draft.config.project().ref());
            Path replay = Path.of("baseline-preflight/reproducibility/verified.json");
            assertTrue(Files.exists(workspace.resolve(id).resolve(remote ? "preparation" : "targets/local").resolve(replay)));
            if (remote) for (var target : draft.targets.values()) assertFalse(Files.exists(workspace.resolve(id).resolve(target.directory).resolve(replay)));
            var summary = get(client, base + "/campaigns/" + id + "/summary").path("targets").path(targetId); assertTrue(summary.path("comparisonLimitsResolved").asBoolean());
            assertEquals(50, summary.path("comparisonLimitMillis").get(0).asInt());
            var proposal = get(client, base + "/campaigns/" + id + "/proposal");
            assertEquals("LIVE_FILESTORE", proposal.path("storage").path("controller").path("capacity").path("source").asString());
            assertTrue(proposal.path("storage").path("approvalLine").asString().contains("additional peak estimate"));
            if (remote) assertEquals("LIVE_REMOTE_FILESTORE", proposal.path("storage").path("workers").path(targetId).path("capacity").path("source").asString());
            request(client, base + "/campaigns/" + id + "/approve", AutoLlmFileUtil.JSON.writeValueAsString(Map.of("digest", proposal.path("digest").asString())));
            request(client, base + "/campaigns/" + id + "/start", "{}");
            AutoLlmCampaign campaign;
            do {
                Thread.sleep(200);
                campaign = AutoLlmFileUtil.read(workspace.resolve(id).resolve("campaign.json"), AutoLlmCampaign.class);
            } while (Set.of(AutoLlmCampaign.CampaignStatus.RUNNING, AutoLlmCampaign.CampaignStatus.WAITING_FOR_REMOTE, AutoLlmCampaign.CampaignStatus.CANCELLATION_PENDING).contains(campaign.status) && parent.isAlive() && System.currentTimeMillis() < deadline);
            tools.jackson.databind.JsonNode campaigns;
            do {
                campaigns = AutoLlmFileUtil.JSON.readTree(client.send(HttpRequest.newBuilder(URI.create(base + "/campaigns")).GET().build(), HttpResponse.BodyHandlers.ofString()).body());
                if (!id.equals(campaigns.path("active").stringValue())) break;
                Thread.sleep(100);
            } while (parent.isAlive() && System.currentTimeMillis() < deadline);
            assertFalse(id.equals(campaigns.path("active").stringValue()), "Campaign must release the workspace after reporting");
            assertEquals("SUCCEEDED", campaign.status.name(), campaign.failure + "\n" + campaign.trials.getFirst().failure + "\n" + read(temp.resolve("parent.log")));
            var trial = campaign.trials.getFirst(); targetId = trial.targetId; Path root = workspace.resolve(id);
            assertEquals("SUCCEEDED", trial.status.name(), trial.failure);
            assertEquals(new GenerationPortfolio(GenerationPortfolio.Status.COMPLETE, 1), trial.portfolio);
            Path trialRoot = root.resolve(trial.executionDirectory());
            var retention = AutoLlmFileUtil.read(trialRoot.resolve("storage/artifact-retention.json"), Map.class);
            assertEquals("RELEASED", retention.get("status"), retention.toString());
            var checkoutRetention = AutoLlmFileUtil.read(trialRoot.resolve("storage/checkout/retention.json"), Map.class);
            assertEquals("RELEASED", checkoutRetention.get("status"), checkoutRetention.toString());
            assertFalse(Files.exists(trialRoot.resolve("source")));
            if (remote) {
                var remoteRetention = AutoLlmFileUtil.read(trialRoot.resolve("storage/remote-retention.json"), Map.class);
                assertEquals("RELEASED", remoteRetention.get("status"), remoteRetention.toString());
                for (Path descriptor : AutoLlmFileUtil.ownedFiles(trialRoot, "remote-job.json")) {
                    var job = AutoLlmFileUtil.read(descriptor, es.urjc.etsii.grafo.autoconfig.autollm.execution.WorkloadProtocol.Job.class);
                    assertTrue(job.managedStorage());
                    assertTrue(Files.exists(descriptor.resolveSibling("remote-acknowledged.json")));
                    Path remoteJob = Path.of(job.root()).resolve(".jobs/" + job.id());
                    assertFalse(Files.exists(remoteJob.resolve("result.zip")));
                    assertFalse(Files.exists(remoteJob.resolve("input.zip")));
                    assertTrue(Files.exists(remoteJob.resolve("job.json")));
                }
            }
            assertFalse(Files.exists(root.resolve(trial.artifact())));
            Path targetRoot = root.resolve(campaign.targets.get(trial.targetId).directory);
            String probeReference = AutoLlmFileUtil.JSON.readTree(read(root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.PREPARATION)).resolve("check/execution/probe-instance.json"))).path("instance").asString();
            assertEquals(reference, AutoLlmPoolUtil.localInstances(campaign, root, trial).apply(probeReference));
            Path restored = temp.resolve("restored-trial");
            var restoredSource = request(client, base + "/campaigns/" + id + "/trials/" + trial.number + "/source/restore",
                    AutoLlmFileUtil.JSON.writeValueAsString(Map.of("output", restored.toString())));
            assertTrue(restoredSource.path("verified").asBoolean());
            assertTrue(Files.isRegularFile(restored.resolve("src/main/java/es/urjc/etsii/grafo/autoconfigtests/components/FasterInvertedConstructiveNew.java")));
            Path rebuilt = temp.resolve("rebuilt-trial");
            var rebuiltArtifact = request(client, base + "/campaigns/" + id + "/trials/" + trial.number + "/artifact/rebuild",
                    AutoLlmFileUtil.JSON.writeValueAsString(Map.of("output", rebuilt.toString())));
            assertTrue(rebuiltArtifact.path("verification").path("verified").asBoolean(), rebuiltArtifact.toString());
            assertTrue(Files.isRegularFile(rebuilt.resolve("project.jar")));
            var storage = request(client, base + "/campaigns/" + id + "/storage/maintain", "{}");
            assertTrue(storage.path("availableBytes").asLong() > 0);
            assertTrue(Files.exists(root.resolve("reports/targets/" + targetId + "/campaign.xlsx")), () -> read(root.resolve("campaign-events.jsonl")));
            int measured = 0;
            for (var event : AutoLlmFileUtil.events(root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.COMPARISON)).resolve("execution/events.jsonl"))) if ("evaluation-result".equals(event.get("kind")) && Boolean.TRUE.equals(event.get("measured"))) { measured++; assertEquals("SUCCEEDED", event.get("state")); }
            assertEquals(8, measured);
            Path tuning = root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.TUNING));
            try (var workers = Files.list(tuning.resolve("execution/solver-workers"))) {
                assertEquals(1, workers.count(), "Healthy tuning should reuse one parallel solver JVM");
            }
            assertTrue(AutoLlmFileUtil.ownedFiles(root.resolve(trial.directory), "events.csv").isEmpty(), "Detailed component timing must be opt-in");
            var compact = get(client, base + "/campaigns/" + id + "/observation");
            var detailed = get(client, base + "/campaigns/" + id + "/status");
            assertFalse(compact.has("config")); assertFalse(compact.path("trials").get(0).has("attempts"));
            assertEquals("COMPLETE", compact.path("trials").get(0).path("portfolio").path("status").asString());
            assertTrue(compact.toString().length() < detailed.toString().length());
            System.out.println("AUTOLLM_OBSERVATION_BYTES remote=" + remote + " compact=" + compact.toString().length() + " detailed=" + detailed.toString().length());
            assertTrue(read(root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.TUNING)).resolve("runner.R")).contains("if (\"false\" == \"true\")"));
            assertFalse(Files.exists(root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.TUNING)).resolve("log-ablation.Rdata")));
            assertTrue(read(trialRoot.resolve("frozen/search-space.json")).contains("FasterInvertedConstructiveNew"));
            assertEquals(50, AutoLlmFileUtil.JSON.readTree(read(root.resolve(trial.outputDirectory(AutoLlmCampaign.Stage.COMPARISON)).resolve("execution/time-limits.json"))).properties().iterator().next().getValue().longValue());
            assertFalse(Files.exists(repo.resolve("src/main/java/es/urjc/etsii/grafo/autoconfigtests/components/FasterInvertedConstructiveNew.java")));
            request(client, base + "/campaigns/" + id + "/report", "{}"); var regenerated = get(client, base + "/campaigns/" + id); assertTrue(regenerated.path("reportFailure").isNull());
            assertEquals("COMPLETE", regenerated.path("generationUsage").path("status").stringValue());
            assertEquals(remote ? 40 : 20, regenerated.path("generationUsage").path("tokens").path("totalTokens").longValue());
            var evidence = trial.attempts.getFirst().generationEvidence;
            var progress = get(client, base + "/campaigns/" + id + "/trials/1/progress");
            assertEquals("SUCCEEDED", progress.path("status").asString());
            var activity = get(client, base + "/campaigns/" + id + "/trials/1/activity?attempt=1&cursor=0");
            assertTrue(activity.path("text").asString().contains("thread.started")); assertTrue(activity.path("nextCursor").asLong() > 0);
            assertEquals("ARCHIVED", evidence.status()); assertEquals("fixture-model", evidence.conversations().getFirst().models().getFirst());
            String archive = trial.attempts.getFirst().directory + "/" + evidence.conversations().getFirst().path();
            var downloaded = client.send(HttpRequest.newBuilder(URI.create(base + "/campaigns/" + id + "/artifact?path=" + archive)).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, downloaded.statusCode()); assertEquals(read(root.resolve(archive)), downloaded.body());
            assertTrue(Files.exists(root.resolve("reports/llm-usage.json"))); assertTrue(Files.exists(root.resolve(trial.directory).resolve("llm-usage.json")));
            if (remote) {
                assertEquals(2, campaign.targets.size()); assertEquals(2, campaign.trials.size());
                var assignedTargets = new HashSet<String>(); var workspaceIds = new HashSet<String>(); var assignmentIds = new HashSet<String>();
                for (var completed : campaign.trials) {
                    assignedTargets.add(completed.targetId); assertEquals("SUCCEEDED", completed.status.name(), completed.failure);
                    assertTrue(Files.exists(root.resolve("reports/targets/" + completed.targetId + "/campaign.xlsx")));
                    assertTrue(completed.outputDirectory(AutoLlmCampaign.Stage.COMPARISON).startsWith(completed.directory + "/"));
                    var descriptor = AutoLlmFileUtil.JSON.readTree(read(root.resolve(completed.outputDirectory(AutoLlmCampaign.Stage.COMPARISON)).resolve("remote-job.json")));
                    workspaceIds.add(descriptor.path("owner").path("workspaceId").asString());
                    assignmentIds.add(descriptor.path("owner").path("assignment").asString());
                    assertTrue(descriptor.path("root").asString().endsWith("/campaigns/" + id + "/targets/" + completed.targetId + "/trials/" + completed.number + "/assignments/" + completed.assignment().id));
                }
                var generationIntervals = new ArrayList<AutoLlmCampaign.Attempt>();
                for (var completed : campaign.trials) generationIntervals.add(completed.attempts.getFirst());
                generationIntervals.sort(Comparator.comparing(value -> value.startedAt));
                assertTrue(Instant.parse(generationIntervals.get(1).startedAt).isBefore(Instant.parse(generationIntervals.get(0).finishedAt)), "Two Codex sessions must allow generation to overlap");
                // Aliases on one machine use independent configured workspaces.
                assertFalse(assignedTargets.isEmpty()); assertTrue(Set.of("server", "second").containsAll(assignedTargets));
                assertEquals(assignedTargets.size(), workspaceIds.size()); assertFalse(workspaceIds.contains(null)); assertEquals(2, assignmentIds.size());
                assertFalse(Files.exists(root.resolve("reports/campaign.xlsx")));
                assertEquals(32, campaign.targets.get("server").host.effectiveWorkers());
                assertEquals(8, campaign.targets.get("second").host.effectiveWorkers());
                try (var files = Files.walk(root.resolve(trial.directory).resolve("metadata"))) { assertTrue(files.anyMatch(file -> file.getFileName().toString().equals("check.json"))); }
                assertFalse(Files.exists(root.resolve("targets/" + targetId + "/baseline-preflight/build/adopted-screening.json")));
                assertTrue(Files.exists(root.resolve("targets/" + targetId + "/baseline-preflight/build/stdout.log")));
            }
        } finally { parent.destroy(); if (!parent.waitFor(5, TimeUnit.SECONDS)) parent.destroyForcibly(); new AutoLlmProcessRunner().reconcile(workspace); }
        }
    }
    private tools.jackson.databind.JsonNode get(HttpClient client, String url) throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body()); return AutoLlmFileUtil.JSON.readTree(response.body());
    }
    private tools.jackson.databind.JsonNode request(HttpClient client, String url, String json) throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body()); return AutoLlmFileUtil.JSON.readTree(response.body());
    }
    private static String read(Path file) { try { return AutoLlmEvidenceFiles.readString(file); } catch (Exception e) { return file + ": " + e; } }
    private void git(Path repo, String... args) throws Exception { var command = new ArrayList<>(List.of("git")); command.addAll(List.of(args)); var process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true).start(); String output = new String(process.getInputStream().readAllBytes()); assertEquals(0, process.waitFor(), output); }
}
