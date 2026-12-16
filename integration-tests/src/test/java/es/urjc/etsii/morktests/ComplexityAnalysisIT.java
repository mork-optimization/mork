package es.urjc.etsii.morktests;

import es.urjc.etsii.grafo.util.PythonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static es.urjc.etsii.morktests.TestUtils.runJavaProcess;
import static es.urjc.etsii.morktests.TestUtils.runProcess;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class ComplexityAnalysisIT {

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

        var venv = Path.of("../example-tsptw/venv/bin/python3");
        var python = Files.isExecutable(venv) ? venv.toString() : PythonUtil.getPythonPath(false);
        assertEquals(0, runProcess(Duration.ofMinutes(1), List.of(python, "-B", "-c", """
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
