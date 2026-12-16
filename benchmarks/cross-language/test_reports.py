# SPDX-License-Identifier: MIT
"""A failed regeneration must leave existing benchmark reports usable."""

from contextlib import redirect_stderr
from io import StringIO
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

import calculate_gaps
from report_files import staged_reports
import run
import update_performance_report


HEADER = "operation,case_id,method,runtime,dataset,size,objectives,mean_ns_op\n"
JAVA = "hypervolume,hv,,java,sample,10,2,20\n"
PYTHON = "hypervolume,hv,,python,sample,10,2,10\n"


class ReportTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.results = self.root / "results.csv"
        self.results.write_text(HEADER + JAVA + PYTHON)
        self.csv = self.root / "gaps.csv"
        self.markdown = self.root / "gaps.md"
        self.csv.write_text("original CSV")
        self.markdown.write_text("original Markdown")

    def gaps(self, *args):
        with patch.object(sys, "argv", ["calculate_gaps.py", str(self.results), *args]):
            calculate_gaps.main()

    def check_preserved(self):
        self.assertEqual(self.csv.read_text(), "original CSV")
        self.assertEqual(self.markdown.read_text(), "original Markdown")
        self.assertFalse(list(self.root.rglob(".mork-report-*")))

    def test_empty_incomplete_or_invalid_pairs_preserve_reports(self):
        for rows in ("", JAVA, JAVA + JAVA, JAVA + PYTHON.replace(",10,2,", ",11,2,"),
                     JAVA + PYTHON.replace(",2,10", ",2,nan")):
            self.results.write_text(HEADER + rows)
            with self.subTest(rows=rows), redirect_stderr(StringIO()), self.assertRaises(SystemExit):
                self.gaps()
            self.check_preserved()

    def test_markdown_failure_after_csv_generation_preserves_both(self):
        with (patch.object(calculate_gaps, "generate_markdown", side_effect=RuntimeError("failed")),
              self.assertRaises(RuntimeError)):
            self.gaps()
        self.check_preserved()

    def test_failed_second_replacement_restores_the_first(self):
        replace = Path.replace

        def fail_markdown(source, destination):
            if destination == self.markdown:
                raise PermissionError("locked")
            return replace(source, destination)

        with patch.object(Path, "replace", fail_markdown), redirect_stderr(StringIO()), self.assertRaises(SystemExit):
            self.gaps()
        self.check_preserved()

    def test_successful_regeneration_and_distinct_paths(self):
        with redirect_stderr(StringIO()), self.assertRaises(SystemExit):
            self.gaps("--csv-output", str(self.markdown))
        self.check_preserved()
        self.gaps()
        self.assertIn("java_to_native_ratio", self.csv.read_text())
        self.assertIn("2.000x", self.markdown.read_text())

    def test_late_benchmark_failure_preserves_checkpoint_and_plots(self):
        directory = self.root / "baseline"
        (directory / "plots").mkdir(parents=True)
        for name in ("manifest.json", "report.md", "plots/hv.png", "results.csv"):
            (directory / name).write_text("baseline")

        def fail_after_writing(_args, stage, _source):
            stage.mkdir()
            (stage / "report.md").write_text("new report")
            raise RuntimeError("failed plot")

        command = ["run.py", "--output", str(directory), "--java-jar", str(self.results)]
        with (patch.object(sys, "argv", command), patch.object(run, "TESTSUITE_DATA", self.root),
              patch.object(run, "fail_missing_dependencies"),
              patch.object(run, "run_checkpoint", side_effect=fail_after_writing),
              self.assertRaisesRegex(RuntimeError, "failed plot")):
            run.main()
        for name in ("manifest.json", "report.md", "plots/hv.png", "results.csv"):
            self.assertEqual((directory / name).read_text(), "baseline")
        with staged_reports(directory) as (stage,):
            (stage / "plots").mkdir(parents=True)
            (stage / "plots/hv.png").write_text("new")
        self.assertEqual((directory / "plots/hv.png").read_text(), "new")
        self.assertEqual((directory / "report.md").read_text(), "baseline")

    def test_empty_performance_checkpoint_preserves_existing_markdown(self):
        (self.root / "results.json").write_text('{"results":[]}')
        command = ["update_performance_report.py", "--stage", f"baseline={self.root}", "--output", str(self.markdown)]
        with patch.object(sys, "argv", command), self.assertRaisesRegex(ValueError, "No Java measurements"):
            update_performance_report.main()
        self.check_preserved()
