#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Run representative cross-language JMH cases with the GC profiler."""

from __future__ import annotations

import argparse
import json
import math
import os
import subprocess
from pathlib import Path

from report_files import staged_reports
from run import OPERATIONS, benchmark_method, load_cases, representative_cases


ROOT = Path(__file__).resolve().parents[2]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stage", type=Path, required=True)
    parser.add_argument("--java-jar", type=Path, required=True)
    parser.add_argument("--operations", nargs="+", choices=OPERATIONS)
    arguments = parser.parse_args()
    stage = arguments.stage.resolve()
    cases = load_cases(stage / "manifest.json")
    if arguments.operations:
        enabled = set(arguments.operations)
        cases = [case for case in cases if case.operation in enabled]
    if not cases:
        parser.error("No cases selected for GC profiling")
    with staged_reports(stage) as (output,):
        profile(stage, output, arguments.java_jar, representative_cases(cases))


def profile(stage, output_dir, jar, cases):
    raw = output_dir / "gc"
    raw.mkdir(parents=True)
    environment = os.environ.copy()
    environment["MOOCORE_CROSS_LANGUAGE_CASES"] = str((stage / "cases").resolve())
    records = []
    for case in cases:
        operation = case.operation
        method = benchmark_method(operation)
        output = raw / f"{case.case_id}.json"
        benchmark = (
            "^es\\.urjc\\.etsii\\.grafo\\.benchmarks\\."
            f"CrossLanguageMoocoreBenchmark\\.{method}$"
        )
        command = [
            "java", "--add-modules", "jdk.incubator.vector",
            "-jar", str(jar.resolve()), benchmark,
            "-p", f"selectedCaseId={case.case_id}",
            "-f", "1", "-wi", "1", "-i", "2", "-w", "1s", "-r", "1s",
            "-prof", "gc", "-rf", "json", "-rff", str(output),
            "-jvmArgsPrepend", "--add-modules=jdk.incubator.vector",
        ]
        subprocess.run(command, cwd=ROOT, check=True, env=environment)
        with output.open(encoding="utf-8") as source:
            result = json.load(source)[0]
        allocation = float(result["secondaryMetrics"]["gc.alloc.rate.norm"]["score"])
        if not math.isfinite(allocation) or allocation < 0:
            raise ValueError(f"Invalid allocation measurement for {case.case_id}")
        records.append({
            "case_id": case.case_id,
            "operation": operation,
            "objectives": case.objectives,
            "method": case.method,
            "bytes_per_op": allocation,
        })
    with (output_dir / "gc-summary.json").open("w", encoding="utf-8") as destination:
        json.dump({"schema_version": 1, "records": records}, destination, indent=2)
        destination.write("\n")


if __name__ == "__main__":
    main()
