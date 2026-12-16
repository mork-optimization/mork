package es.urjc.etsii.morktests;

import es.urjc.etsii.grafo.autoconfigtests.Main;
import es.urjc.etsii.grafo.autoconfig.autollm.AutoLlmFileUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ToolsIT {
    private final JsonMapper json = new JsonMapper();

    @Test
    void localToolServerRunsOnlyRequestedJobs(@TempDir Path root) throws Exception {
        Files.createDirectory(root.resolve("pool"));
        try (var files = Files.newDirectoryStream(Path.of("instancesautoconfig/sleepy"), "*.txt")) {
            for (var file : files) Files.copy(file, root.resolve("pool").resolve(file.getFileName()));
        }
        var log = root.resolve("server.log");
        var server = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Dmork.execution.directory=" + root, "-cp", System.getProperty("java.class.path"), Main.class.getName(),
                "--tools", "--server.port=0", "--whitelist=ACITestWhitelist", "--instances.path.default=pool",
                "--tools.python=" + TestUtils.toolsPython()).directory(root.toFile())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try (var client = HttpClient.newHttpClient()) {
            var ready = root.resolve("readiness.json");
            var deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
            while (!Files.exists(ready) && server.isAlive() && System.nanoTime() < deadline) Thread.sleep(100);
            assertTrue(Files.exists(ready), Files.readString(log));
            String base = "http://127.0.0.1:" + json.readTree(ready.toFile()).path("port").asInt();
            String jobs = base + "/api/tools/jobs";
            assertFalse(Files.exists(root.resolve(".mork/tools")));
            assertEquals(404, post(client, base + "/internal/autoconfig/irace/evaluations", "{}").statusCode());
            assertEquals(400, post(client, jobs, """
                    {"tool":"SELECT","input":"..","fraction":0.2}""").statusCode());
            assertEquals(400, post(client, jobs, """
                    {"tool":"COMPLEXITY","input":"pool","experiment":".*","repetitions":1}""").statusCode());
            String request = """
                    {"tool":"SELECT","input":"pool","fraction":0.2}""";
            var start = post(client, jobs, request);
            assertEquals(202, start.statusCode(), start.body());
            assertEquals(409, post(client, jobs, request).statusCode());
            var job = awaitJob(client, base, deadline);
            assertEquals("SUCCEEDED", job.path("state").asString(), job.path("log").asString());
            var output = root.resolve(job.path("directory").asString());
            assertTrue(Files.isRegularFile(output.resolve("selection/selected_instances.index")));
            var diagnostics = selectionReport(client, jobs, job);
            assertEquals(Files.readAllLines(output.resolve("instance_properties.csv")).size() - 1, diagnostics.path("instances").size());
            assertTrue(diagnostics.path("pca").path("retained").asInt() >= 1);
            assertFalse(Files.exists(root.resolve("instance_properties.csv")));

            Files.writeString(root.resolve("sota.json"), """
                    {"$component":"SimpleAlgorithm","constructive":{"$component":"FasterInvertedConstructive","sumThis":-10.0},
                     "improver":{"$component":"IncrementImprover"}}""");
            var screen = post(client, jobs, """
                    {"tool":"SCREEN","input":"pool/sleepy1.txt","sota":"sota.json","thresholdMillis":0.000001,"fraction":0.2}""");
            assertEquals(202, screen.statusCode(), screen.body());
            var review = awaitJob(client, base, deadline);
            assertEquals("READY_FOR_REVIEW", review.path("state").asString(), review.path("log").asString());
            var proposal = root.resolve(review.path("directory").asString()).resolve("screening");
            assertEquals(AutoLlmFileUtil.hash(proposal.resolve("proposal.json")), review.path("proposalSha256").asString());
            assertTrue(Files.isRegularFile(proposal.resolve("proposed-train.index")));
            var retained = selectionReport(client, jobs, review);
            assertEquals(1, retained.path("instances").size());
            assertTrue(retained.path("pca").isNull());
            assertFalse(Files.exists(proposal.resolve("train.index")));
            assertFalse(Files.exists(proposal.resolve("approved.json")));
            var analyze = post(client, jobs, """
                    {"tool":"COMPLEXITY","input":"pool","experiment":"ComplexityExperiment","repetitions":1}""");
            assertEquals(202, analyze.statusCode(), analyze.body());
            var analysis = awaitJob(client, base, deadline);
            assertEquals("SUCCEEDED", analysis.path("state").asString(), analysis.path("log").asString());
            var report = root.resolve(analysis.path("directory").asString()).resolve("complexity.json");
            var group = json.readTree(report.toFile()).path("groups").get(0);
            assertEquals("treemap", group.path("treemap").path("data").get(0).path("type").asString());
            var component = group.path("components").get(0);
            assertTrue(component.path("combinedMathml").asString().contains("<mn>"));
            var fit = component.path("fits").path("time").get(0);
            assertTrue(fit.path("mathml").asString().contains("<mn>"));
            assertTrue(fit.path("parameters").get(0).path("mathml").asString().contains("<mi>"));
            String charts = jobs + "/" + analysis.path("id").asString() + "/charts/0/";
            var figure = client.send(HttpRequest.newBuilder(URI.create(charts + "0")).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, figure.statusCode());
            var series = json.readTree(figure.body()).path("time").get(0).path("data");
            assertEquals("Observed", series.get(0).path("name").asString());
            assertEquals("Fitted", series.get(1).path("name").asString());
            assertEquals(404, client.send(HttpRequest.newBuilder(URI.create(charts + "-1")).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertTrue(server.isAlive());
        } finally {
            server.destroy();
            if (!server.waitFor(10, TimeUnit.SECONDS)) server.destroyForcibly();
        }
    }

    private JsonNode selectionReport(HttpClient client, String jobs, JsonNode job) throws Exception {
        for (var artifact : job.path("artifacts")) {
            if (!"selection-diagnostics.json".equals(artifact.path("filename").asString())) continue;
            var url = jobs + "/" + job.path("id").asString() + "/artifacts/" + artifact.path("id").asString();
            var response = client.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            return json.readTree(response.body());
        }
        return fail("Missing selection diagnostics for " + job.path("tool").asString());
    }

    private JsonNode awaitJob(HttpClient client, String base, long deadline) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/api/tools")).build();
        while (System.nanoTime() < deadline) {
            var status = client.send(request, HttpResponse.BodyHandlers.ofString());
            var job = json.readTree(status.body()).path("job");
            if (!"RUNNING".equals(job.path("state").asString())) return job;
            Thread.sleep(200);
        }
        throw new AssertionError("Tool did not finish in time");
    }

    private HttpResponse<String> post(HttpClient client, String url, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
