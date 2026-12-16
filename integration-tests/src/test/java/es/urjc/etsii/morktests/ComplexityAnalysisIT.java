package es.urjc.etsii.morktests;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static es.urjc.etsii.morktests.TestUtils.runJavaProcess;
import static es.urjc.etsii.morktests.TestUtils.runProcess;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ComplexityAnalysisIT {

    @Test
    void recordsRelativeInputsAndReplaysWithoutRunningExperiments(@TempDir Path directory) throws Exception {
        var input = Files.createDirectory(directory.resolve("instances"));
        try (var files = Files.newDirectoryStream(Path.of("instancesautoconfig/sleepy"), "*.txt")) {
            for (var file : files) Files.copy(file, input.resolve(file.getFileName()));
        }
        var interpreter = "--tools.python=" + TestUtils.toolsPython();
        var timeout = Duration.ofMinutes(2);
        assertEquals(0, runJavaProcess(directory, timeout, interpreter, "--server.port=0",
                "--event.webserver.stop-on-execution-end=true", "--solver.benchmark=false",
                "--complexity-analysis", "--complexity.input=instances", "--solver.repetitions=1",
                "--solver.experiments=ComplexityExperiment"));
        Path recording;
        try (var traces = Files.newDirectoryStream(directory.resolve("time-stats"))) {
            recording = traces.iterator().next();
        }
        assertTrue(Files.isRegularFile(recording.resolve("instance_properties.csv")));
        String report = Files.readString(recording.resolve("complexity.json"));
        assertTrue(report.contains("\"time_exclusive\""));
        assertTrue(report.contains("\"ComplexityExperiment\""));

        assertEquals(0, runJavaProcess(directory, timeout, interpreter, "--server.port=0",
                "--event.webserver.stop-on-execution-end=true", "--instances.path.default=missing",
                "--complexity-analysis", "--complexity.run=" + recording, "--complexity.output=again.json"));
        assertEquals(report, Files.readString(directory.resolve("again.json")));
    }

    @Test
    void pythonReadsComponentTimings(@TempDir Path directory) throws Exception {
        String instances = "--instances.path.default=" + Path.of("instancesautoconfig/sleepy").toAbsolutePath();
        var timeout = Duration.ofMinutes(5);
        assertEquals(0, runJavaProcess(directory, timeout, instances,
                "--server.port=0", "--instance-properties", "--event.webserver.stopOnExecutionEnd=true"));
        assertEquals(0, runJavaProcess(directory, timeout, instances,
                "--server.port=0", "--event.webserver.stopOnExecutionEnd=true",
                "--solver.experiments=.*ComplexityExperiment.*", "--solver.time-stats=true",
                "--solver.repetitions=2", "--solver.nWorkers=4", "--solver.benchmark=false"));

        assertEquals(0, runProcess(Duration.ofMinutes(1), List.of(TestUtils.toolsPython(), "-B", "-c", """
                import sys
                from pathlib import Path
                sys.path.insert(0, "../py-tools/complexity-analysis")
                from time_stats import load_measurements

                root = Path(sys.argv[1])
                run, = (root / "time-stats").iterdir()
                data, features = load_measurements(run, root / "instance_properties.csv")
                assert "length" in features
                assert data["instance"].nunique() == len(list(Path("instancesautoconfig/sleepy").glob("*.txt")))
                for _, calls in data.groupby("instance"):
                    # Each run constructs once, then applies two improvers sequentially three times.
                    assert sorted(calls.time_count) == [1, 1, 3, 3, 3]
                    assert (calls.time >= calls.time_exclusive).all()
                    assert (calls.time_exclusive >= 0).all()
                """, directory.toString())));
    }
}
