# SPDX-License-Identifier: MIT

import importlib.util
import json
import sys
import tempfile
import unittest
from dataclasses import replace
from unittest import mock
from pathlib import Path

import numpy as np


SCRIPT = Path(__file__).with_name("run.py")
SPEC = importlib.util.spec_from_file_location("cross_language_run", SCRIPT)
benchmark = importlib.util.module_from_spec(SPEC)
sys.modules[SPEC.name] = benchmark
SPEC.loader.exec_module(benchmark)


class CrossLanguageBenchmarkTest(unittest.TestCase):

    def test_requires_only_moocore_and_reporting_packages(self):
        self.assertEqual(
            {
                "numpy": "numpy",
                "matplotlib": "matplotlib",
                "py-cpuinfo": "cpuinfo",
                "moocore": "moocore",
            },
            benchmark.REQUIRED_IMPORTS,
        )

    def test_approximation_operation_returns_raw_moocore_value(self):
        case = benchmark.Case(
            case_id="approximation",
            operation="hypervolume_approximation",
            dataset="data",
            size=2,
            objectives=2,
            points="points.bin",
            method="DZ2019-MC",
            exact_hv=1.0,
        )
        points = np.array([[0.2, 0.8], [0.8, 0.2]])
        reference = np.array([[1.0, 1.0]])
        with mock.patch("moocore.hv_approx", return_value=0.75) as hv_approx:
            implementation, operation = benchmark.make_python_operation(
                case, points, reference
            )
            self.assertEqual("moocore DZ2019-MC", implementation)
            self.assertEqual(0.75, operation())
        hv_approx.assert_called_once()
        arguments, keywords = hv_approx.call_args
        self.assertIs(points, arguments[0])
        np.testing.assert_array_equal(reference[0], keywords.pop("ref"))
        self.assertEqual(
            {
                "nsamples": benchmark.SAMPLES,
                "seed": benchmark.SEED,
                "method": "DZ2019-MC",
            },
            keywords,
        )

    def test_hypervolume_operation_binds_points(self):
        case = benchmark.Case(
            case_id="hypervolume",
            operation="hypervolume",
            dataset="data",
            size=2,
            objectives=2,
            points="points.bin",
        )
        points = np.array([[0.2, 0.8], [0.8, 0.2]])
        reference = np.array([[1.0, 1.0]])
        implementation, operation = benchmark.make_python_operation(
            case, points, reference
        )
        self.assertEqual("moocore", implementation)
        self.assertAlmostEqual(0.28, operation())

    def test_matrix_round_trip(self):
        values = np.array([[1.25, -2.5], [3.75, 4.0]])
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "matrix.bin"
            benchmark.write_matrix(path, values)
            np.testing.assert_array_equal(values, benchmark.read_matrix(path))

    def test_aggregate_calculates_ratio_to_python_moocore(self):
        common = {
            "case_id": "case",
            "operation": "hypervolume",
            "dataset": "data",
            "size": 100,
            "objectives": 3,
            "method": None,
            "fork": 0,
        }
        records = [
            common | {
                "implementation": "moocore",
                "runtime": "python",
                "samples_ns_op": [10.0, 12.0],
            },
            common | {
                "implementation": "mork-moocore",
                "runtime": "java",
                "samples_ns_op": [20.0, 24.0],
            },
        ]
        results = benchmark.aggregate(records)
        java = next(result for result in results if result["runtime"] == "java")
        self.assertEqual(2.0, java["ratio_to_moocore"])

    def test_parse_jmh_normalizes_microseconds(self):
        case = benchmark.Case(
            case_id="case",
            operation="hypervolume",
            dataset="data",
            size=100,
            objectives=3,
            points="points.bin",
        )
        payload = [{
            "benchmark": "example.hypervolume",
            "params": {"selectedCaseId": "case"},
            "primaryMetric": {
                "score": 2.0,
                "scoreUnit": "us/op",
                "rawData": [[1.5, 2.5]],
            },
        }]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "jmh.json"
            path.write_text(json.dumps(payload), encoding="utf-8")
            records = benchmark.parse_jmh([path], {"case": case})
        self.assertEqual([1500.0, 2500.0], records[0]["samples_ns_op"])


class PythonCheckpointTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.source = Path(temp.name) / "baseline"
        self.output = Path(temp.name) / "comparison"
        self.case = benchmark.Case(
            "case", "nondominated", "data", 100, 2, "../inputs/data.bin",
            oracle="../oracles/case.bin", keep_weakly=False,
        )
        self.other = replace(self.case, case_id="other", size=10)
        for directory in (self.source, self.output):
            builder = benchmark.CaseBuilder(directory)
            builder.matrix("data", np.ones((100, 2)))
            builder.oracle("case", np.ones(100))
            builder.add(self.case)
        self.inputs = benchmark.input_checksums(self.output, [self.case])
        manifest = self.source / "manifest.json"
        benchmark.write_manifest(manifest, [self.case, self.other])
        (self.source / "raw").mkdir()
        self.forks = benchmark.python_forks(self.source)
        for fork, path in enumerate(self.forks):
            row = self.case.result_fields() | {
                "runtime": "python", "implementation": "moocore", "fork": fork,
                "samples_ns_op": [2.5] * benchmark.MEASUREMENT_ITERATIONS,
            }
            skip = {"case_id": "other", "implementation": "moocore", "reason": "slow"}
            path.write_text(json.dumps({"records": [row], "skipped": [skip]}))
        checksums = self.inputs.copy()
        for path in [manifest, *self.forks]:
            checksums[path.relative_to(self.source).as_posix()] = benchmark.sha256(path)
        self.baseline = {
            "python_checksums": checksums, "measurement": {"forks": len(self.forks)},
            "cpu": "cpu", "os": "os", "machine": "machine", "logical_cpus": 4,
            "python": "3.11", "packages": {"moocore": "1", "numpy": "2"},
            "moocore_revision": "a", "testsuite_revision": "b", "repository_revision": "original",
        }
        (self.source / "environment.json").write_text(json.dumps(self.baseline))

    def test_subset_ignores_stale_files_and_unselected_records_and_skips(self):
        (self.source / "raw/python-fork-99.json").write_text("stale")
        current = self.baseline | {"repository_revision": "new Java revision"}
        original = benchmark.load_baseline(self.source, current)
        self.assertEqual(original["repository_revision"], "original")
        benchmark.verify_baseline(self.source, original, [self.case], self.inputs)
        records, skipped = benchmark.read_python_results(self.source, [self.case])
        self.assertEqual([row["fork"] for row in records], list(range(len(self.forks))))
        self.assertEqual(skipped, [])
        records, skipped = benchmark.read_python_results(self.source, [self.other])
        self.assertEqual(records, [])
        self.assertEqual(len(skipped), len(self.forks))

    def test_rejects_different_measurement_profile_machine_or_packages(self):
        for change in ({"measurement": {"forks": len(self.forks) + 1}}, {"cpu": "different"},
                       {"packages": {"moocore": "other", "numpy": "2"}}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "Incompatible"):
                benchmark.load_baseline(self.source, self.baseline | change)
        (self.source / "environment.json").write_text("{}")
        with self.assertRaisesRegex(ValueError, "fresh baseline"):
            benchmark.load_baseline(self.source, self.baseline)

    def test_incompatible_profile_stops_before_generating_cases_or_launching_java(self):
        jar = self.source / "benchmark.jar"
        jar.touch()
        command = ["run.py", "--java-jar", str(jar), "--reuse-python", str(self.source),
                   "--output", str(self.output)]
        current = self.baseline | {"measurement": {"forks": len(self.forks) + 1}}
        with (mock.patch.object(sys, "argv", command),
              mock.patch.object(benchmark, "TESTSUITE_DATA", self.source),
              mock.patch.object(benchmark, "fail_missing_dependencies"),
              mock.patch.object(benchmark, "environment_metadata", return_value=current),
              mock.patch.object(benchmark, "prepare_cases") as prepare,
              mock.patch.object(benchmark, "run_java_benchmarks") as java,
              self.assertRaisesRegex(SystemExit, "measurement")):
            benchmark.main()
        prepare.assert_not_called()
        java.assert_not_called()

    def test_rejects_changed_cases_even_with_the_same_id(self):
        for case in (replace(self.case, size=10), replace(self.case, keep_weakly=True),
                     replace(self.case, case_id="missing")):
            with self.subTest(case=case), self.assertRaisesRegex(ValueError, "baseline case"):
                benchmark.verify_baseline(self.source, self.baseline, [case], self.inputs)

    def test_rejects_changed_inputs_or_worker_files(self):
        for name in ("inputs/data.bin", "cases/case.properties", "oracles/case.bin"):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "baseline input"):
                changed = self.inputs | {name: "different"}
                benchmark.verify_baseline(self.source, self.baseline, [self.case], changed)
        self.forks[0].write_text("{}")
        with self.assertRaisesRegex(ValueError, "checkpoint file"):
            benchmark.verify_baseline(self.source, self.baseline, [self.case], self.inputs)

    def test_rejects_duplicate_missing_and_mislabeled_measurements(self):
        path = self.forks[0]
        row = json.loads(path.read_text())["records"][0]
        for records in ([], [row, row], [row | {"fork": 1}], [row | {"size": 10}],
                        [row | {"runtime": "java"}], [row | {"samples_ns_op": []}]):
            with self.subTest(records=records), self.assertRaises(ValueError):
                path.write_text(json.dumps({"records": records, "skipped": []}))
                benchmark.read_python_results(self.source, [self.case])

    def test_aggregate_cannot_report_a_ratio_for_different_sizes_or_duplicate_forks(self):
        python = json.loads(self.forks[0].read_text())["records"][0] | {"size": 10}
        java = python | {"size": 100, "runtime": "java", "implementation": "mork-moocore",
                         "samples_ns_op": [10.0] * benchmark.MEASUREMENT_ITERATIONS}
        with self.assertRaisesRegex(ValueError, "Conflicting measurements"):
            benchmark.aggregate([python, java])
        with self.assertRaisesRegex(ValueError, "Duplicate measurement"):
            benchmark.aggregate([java, java])


if __name__ == "__main__":
    unittest.main()
