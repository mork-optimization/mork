"""Regression cases for the TimeStats schema emitted by CsvTimeStatsSink."""

import csv
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

from time_stats import load_measurements


class TimeStatsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.properties = self.root / "instance_properties.csv"
        self.path = "instances/a,b.zip!nested/file.txt"
        self.write_csv(self.properties, [
            ("id", "path", "size"),
            ("001", self.root / self.path, 10),
            ("001", self.root / "other.txt", 20),
        ])
        self.executions = [("run", "e1", "exp", self.path, "001", "A", 0, 123)]
        self.events = [("run", "e1", 1, "Root", "run()", 0, 10_000_000)]

    def write_csv(self, path, rows):
        with path.open("w", encoding="utf-8", newline="") as file:
            csv.writer(file).writerows(rows)

    def load(self, experiment=None, algorithm=None, **overrides):
        recording = {"runId": "run", "status": "COMPLETE", "executions": len(self.executions),
                     "activeExecutions": 0, "observedEvents": len(self.events), "droppedEvents": 0,
                     "flushedEvents": len(self.events), **overrides}
        (self.root / "manifest.json").write_text(json.dumps({"schemaVersion": 1, "recording": recording}))
        self.write_csv(self.root / "executions.csv", [
            ("run_id", "execution_id", "experiment", "instance_path", "instance_id", "algorithm", "repetition", "seed"),
            *self.executions])
        self.write_csv(self.root / "events.csv", [
            ("run_id", "execution_id", "thread_id", "component_class", "method_signature", "start_ns", "end_ns"),
            *self.events])
        return load_measurements(self.root, self.properties, experiment, algorithm)

    def test_nested_calls_across_threads_and_repetitions(self):
        self.executions.append(("run", "e2", "exp", self.path, "001", "A", 1, 456))
        self.events += [
            ("run", "e1", 1, "Child", "work(int, int)", 4_000_000, 6_000_000),
            ("run", "e2", 1, "Root", "run()", 0, 8_000_000),
            ("run", "e1", 2, "Parallel", "run()", 0, 7_000_000),
            ("run", "e1", 1, "Leaf", "run()", 1_000_000, 3_000_000),
            ("run", "e1", 1, "Child", "work(int, int)", 0, 4_000_000),
        ]
        data, features = self.load()
        self.assertEqual(features, ["size"])
        self.assertEqual(set(data.instance), {"001"})
        self.assertEqual(set(data["size"]), {10})
        self.assertEqual(len(data), 4)
        root, child, leaf, parallel = [data[data.child.str.startswith(name)].iloc[0]
                                       for name in ("Root", "Child", "Leaf", "Parallel")]
        self.assertEqual((root.time, root.time_exclusive, root.time_count), (9, 6, 1))
        self.assertEqual((child.time, child.time_exclusive, child.time_count), (3, 2, 1))
        self.assertEqual((leaf.time, leaf.time_exclusive, leaf.time_count), (2, 2, .5))
        self.assertEqual(child.parent, root.component)
        self.assertEqual(leaf.parent, child.component)
        self.assertEqual(parallel.parent, "")

    def test_identical_intervals_are_recorded_child_first(self):
        self.events.insert(0, ("run", "e1", 1, "Child", "run()", 0, 10_000_000))
        data, _ = self.load()
        root, child = data.iloc[0], data.iloc[1]
        self.assertTrue(root.child.startswith("Root"))
        self.assertEqual(child.parent, root.component)
        self.assertEqual(root.time_exclusive, 0)
        self.assertEqual(child.time_exclusive, 10)

    def test_duplicate_ids_use_the_instance_path(self):
        self.executions.append(("run", "e2", "exp", "other.txt", "001", "A", 0, 123))
        self.events.append(("run", "e2", 1, "Root", "run()", 0, 2_000_000))
        data, _ = self.load()
        self.assertEqual(dict(zip(data["size"], data.time)), {10: 10, 20: 2})

    def test_experiments_and_algorithms_are_never_pooled(self):
        self.executions += [("run", "e2", "exp", self.path, "001", "B", 0, 123),
                            ("run", "e3", "other", self.path, "001", "A", 0, 123)]
        self.events += [("run", "e2", 1, "Root", "run()", 0, 5_000_000),
                        ("run", "e3", 1, "Root", "run()", 0, 1_000_000)]
        with self.assertRaisesRegex(ValueError, "--experiment"):
            self.load()
        with self.assertRaisesRegex(ValueError, "--algorithm"):
            self.load("exp")
        self.assertEqual(self.load("exp", "B")[0].time.tolist(), [5])
        self.assertEqual(self.load("other")[0].time.tolist(), [1])

    def test_incomplete_or_truncated_recordings_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "manifest.json"):
            load_measurements(self.root, self.properties)
        for override in ({"status": "FAILED"}, {"droppedEvents": 1}, {"activeExecutions": 1},
                         {"observedEvents": 2}, {"executions": 2}, {"observedEvents": 2, "flushedEvents": 2}):
            with self.subTest(override=override), self.assertRaises(ValueError):
                self.load(**override)

    def test_headless_report_keeps_groups_separate_and_protects_inputs(self):
        self.executions = []
        self.events = []
        properties = [("id", "path", "size")]
        for i in range(1, 7):
            name = f"case-{i}"
            properties.append((name, self.root / name, i))
            for algorithm in ("A", "B"):
                key = f"{algorithm}-{i}"
                self.executions.append(("run", key, "exp", name, name, algorithm, 0, 123))
                duration = i if algorithm == "A" else i * i
                self.events.append(("run", key, 1, "Root", "run()", 0, duration * 1_000_000))
        self.write_csv(self.properties, properties)
        self.load("exp", "A")
        command = [sys.executable, "-B", str(Path(__file__).with_name("complexity-analysis.py")),
                   "-i", str(self.root), "-p", str(self.properties), "--report"]
        report = self.root / "output" / "report.json"
        charts = self.root / "charts"
        subprocess.run([*command, report, "--charts", charts], check=True, capture_output=True)
        groups = json.loads(report.read_text())["groups"]
        self.assertEqual(["A", "B"], [group["algorithm"] for group in groups])
        for index, group in enumerate(groups):
            component, = group["components"]
            self.assertEqual(component["instances"], 6)
            self.assertEqual(set(component["fits"]), {"time", "time_count", "time_exclusive"})
            tree, = group["treemap"]["data"]
            self.assertEqual(tree["ids"], [component["path"]])
            self.assertEqual(tree["type"], "treemap")
            figures = json.loads((charts / str(index) / "0.json").read_text())
            self.assertEqual(len(figures["time"]), len(component["fits"]["time"]))
            observed, fitted = figures["time"][0]["data"]
            self.assertEqual(observed["text"][0], "case-1")
            self.assertEqual(fitted["mode"], "lines")
            self.assertIn("constant", figures["time_count"][0]["layout"]["annotations"][0]["text"])
            self.assertEqual(component["fits"]["time"][0]["parameters"][-1]["term"], "Intercept")
            self.assertIn("error", component["fits"]["time"][0]["parameters"][0])
        original = self.properties.read_bytes()
        result = subprocess.run([*command, self.properties], capture_output=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(original, self.properties.read_bytes())

    def test_unmatched_rows_and_invalid_timings_are_rejected(self):
        for run, execution, start, end, reason in [
            ("other", "e1", 0, 1, "another run"),
            ("run", "unknown", 0, 1, "unknown execution"),
            ("run", "e1", 2, 1, "Negative duration"),
            ("run", "e1", 1, 11_000_000, "Overlapping calls"),
        ]:
            with self.subTest(reason=reason), self.assertRaisesRegex(ValueError, reason):
                self.events[1:] = [(run, execution, 1, "Child", "run()", start, end)]
                self.load()
        self.events.pop()
        self.executions[0] = ("run", "e1", "exp", "missing.txt", "001", "A", 0, 123)
        with self.assertRaisesRegex(ValueError, "missing.txt"):
            self.load()


if __name__ == "__main__":
    unittest.main()
