"""Read completed Mork TimeStats recordings for complexity analysis."""

from collections import defaultdict
from dataclasses import dataclass
from itertools import groupby
import json
from operator import attrgetter
import os
from pathlib import Path

import numpy as np
import pandas as pd


def read_trace(directory: Path, experiment=None, algorithm=None, *, multiple=False):
    manifest = directory / "manifest.json"
    if not manifest.is_file():
        raise ValueError(f"Expected a TimeStats run directory containing manifest.json in {directory}. "
                         "Record a run with --solver.time-stats=true.")
    metadata = json.loads(manifest.read_text(encoding="utf-8"))
    if metadata.get("schemaVersion") != 1:
        raise ValueError("Unsupported TimeStats manifest schema")
    recording = metadata["recording"]
    if (recording["status"] != "COMPLETE" or recording.get("error")
            or recording["droppedEvents"] or recording["activeExecutions"]
            or recording["observedEvents"] != recording["flushedEvents"]):
        raise ValueError("TimeStats recording is incomplete. Use a complete run without dropped events.")

    executions = pd.read_csv(directory / "executions.csv", dtype=str, keep_default_na=False,
                             usecols=["run_id", "execution_id", "experiment", "instance_path", "instance_id", "algorithm"])
    events = pd.read_csv(directory / "events.csv", keep_default_na=False,
                         usecols=["run_id", "execution_id", "thread_id", "component_class", "method_signature",
                                  "start_ns", "end_ns"],
                         dtype={"run_id": str, "execution_id": str, "start_ns": "int64", "end_ns": "int64"})
    if len(executions) != recording["executions"] or len(events) != recording["flushedEvents"]:
        raise ValueError("TimeStats row counts disagree with the manifest")
    for frame in (executions, events):
        if not frame["run_id"].eq(recording["runId"]).all():
            raise ValueError("TimeStats CSV contains events or executions from another run")
    # Both files now belong to the same run. Execution IDs are unique within it.
    executions = executions.set_index("execution_id")
    if not executions.index.is_unique:
        raise ValueError("Duplicate TimeStats execution ID")
    if not events["execution_id"].isin(executions.index).all():
        raise ValueError("TimeStats event refers to an unknown execution")

    for column, selected in (("experiment", experiment), ("algorithm", algorithm)):
        choices = sorted(executions[column].unique())
        if selected is None and (multiple or len(choices) == 1):
            continue
        if selected not in choices:
            raise ValueError(f"Select --{column} from {choices}")
        executions = executions[executions[column] == selected]
    events = events[events["execution_id"].isin(executions.index)]
    if events.empty:
        raise ValueError("The selected executions contain no timing events")
    return executions, events


@dataclass
class CallTotals:
    inclusive_ns: int = 0
    exclusive_ns: int = 0
    count: int = 0


def aggregate_calls(executions, events):
    """Average durations in milliseconds per call and call counts per execution."""
    totals = defaultdict(CallTotals)
    repetitions = executions.groupby(["instance_id", "instance_path"]).size().to_dict()
    instances = {row.Index: (row.instance_id, row.instance_path) for row in executions.itertuples()}
    # Sort once for all threads. Parents start first and end last. For identical
    # intervals reverse the recording order because the child exits first.
    ordered = events.iloc[::-1].sort_values(
        ["execution_id", "thread_id", "start_ns", "end_ns"], ascending=[True, True, True, False])
    for (execution, thread), calls in groupby(ordered.itertuples(index=False), attrgetter("execution_id", "thread_id")):
        identifier, path = instances[execution]
        stack = []
        for call in calls:
            start, end = call.start_ns, call.end_ns
            if end < start:
                raise ValueError(f"Negative duration in execution {execution}, thread {thread}")
            while stack and start >= stack[-1][0]:
                stack.pop()
            duration = end - start
            parent = ""
            if stack:
                parent_end, parent, parent_stats = stack[-1]
                if end > parent_end:
                    raise ValueError(f"Overlapping calls in execution {execution}, thread {thread}")
                # Subtract only direct children. Their durations already include descendants.
                parent_stats.exclusive_ns -= duration

            child = f"{call.component_class}#{call.method_signature}"
            component = f"{parent}/{child}" if parent else child
            stats = totals[identifier, path, component, parent, child]
            stats.inclusive_ns += duration
            stats.exclusive_ns += duration
            stats.count += 1
            stack.append((end, component, stats))

    rows = []
    for (identifier, path, component, parent, child), stats in totals.items():
        rows.append((identifier, path, component, parent, child,
                     stats.inclusive_ns / stats.count / 1e6, stats.exclusive_ns / stats.count / 1e6,
                     stats.count / repetitions[identifier, path]))
    return pd.DataFrame(rows, columns=["instance", "path", "component", "parent", "child",
                                       "time", "time_exclusive", "time_count"])


def load_measurements(directory: Path, properties: Path, experiment=None, algorithm=None):
    executions, events = read_trace(directory, experiment, algorithm)
    return measurements(executions, events, properties)


def measurements(executions, events, properties):
    if events.empty:
        raise ValueError("The selected executions contain no timing events")
    instances = pd.read_csv(properties, dtype={"id": str, "path": str}, keep_default_na=False)
    features = list(instances.columns.drop(["id", "path"]))
    instances = instances.rename(columns={"id": "instance"})
    # --instance-properties writes absolute paths in the solver's launch directory.
    # Preserve archive entry names and logical paths through symlinks.
    base = properties.resolve().parent

    def load_path(token):
        container, marker, entry = token.partition("!")
        return os.path.normpath(base / container) + marker + entry

    instances["path"] = instances["path"].map(load_path)
    executions["instance_path"] = executions["instance_path"].map(load_path)
    stats = aggregate_calls(executions, events)
    data = stats.merge(instances, on=["instance", "path"], how="left", validate="many_to_one", indicator=True)
    missing = data[data["_merge"] == "left_only"]
    if not missing.empty:
        raise ValueError(f"No matching instance properties for {missing.iloc[0]['path']}")
    return data.drop(columns=["path", "_merge"]), features


def numeric_features(data, properties, min_points):
    features = []
    for name in properties:
        values = pd.to_numeric(data[name], errors="coerce")
        if not np.isfinite(values).all() or values.nunique() < min_points:
            print(f"Skipping {name}: need complete numeric values and at least {min_points} distinct values")
            continue
        data[name] = values
        features.append(name)
    if not features:
        raise ValueError(f"No usable numeric instance properties with at least {min_points} distinct values")
    return features
