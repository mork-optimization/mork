# Complexity analysis

Estimate how the runtime of each algorithm component changes with instance size or other numeric properties.
The dashboard shows the call hierarchy, time spent in each component and the best-fitting functions.

## Record an experiment

Run both commands from the same directory with the same instance configuration. Replace `MyProblem.jar` with your solver JAR.

```bash
java -jar MyProblem.jar --instance-properties
java -jar MyProblem.jar --solver.time-stats=true --solver.repetitions=5
```

The first command writes `instance_properties.csv`. At least one numeric property must have a value for every
analyzed instance and at least five distinct values. The analysis matches instances by both ID and path.
Keep the CSV in the launch directory so relative paths in the trace match the exported absolute paths.

The second command records [component timings](../features/time-stats.md) in `time-stats/<run-id>/`.
Wait for the run to finish. A usable directory contains `manifest.json`, `executions.csv` and `events.csv`.
The analysis rejects incomplete runs, dropped events and inconsistent row counts. Mork 0.23 uses this
directory as its input. Legacy solution JSON and per-execution CSV exports are unsupported.

## Open the dashboard

Follow the [Python setup instructions](python.md#framework-users). From the Mork checkout, supply the
properties file and one run directory. Replace the example paths and run ID with your own.

```bash
python py-tools/complexity-analysis/complexity-analysis.py \
    -p /path/to/experiment/instance_properties.csv \
    -i /path/to/experiment/time-stats/RUN_ID
```

If the run contains multiple experiments, add `--experiment NAME`. If that experiment compares several
algorithms, add `--algorithm NAME`. The tool lists the available names when a choice is required.
You can analyze another algorithm from the same recording without rerunning the solver.

## Read the results

Select a component in the treemap and choose a measurement to inspect the ranked fits.

| Measurement | Meaning |
|---|---|
| `time` | Average milliseconds per call, including nested calls |
| `time_exclusive` | Average milliseconds per call after subtracting directly nested calls on the same thread |
| `time_count` | Average calls per execution of an instance, including repetitions where the component did not run |

The tool reconstructs calls separately for each execution and thread. It fits functions of one or two
instance properties to each call path using nonnegative least squares. The candidate functions include
logarithmic, linear, linearithmic, quadratic, cubic and exponential growth.

The treemap compares a direct fit to total time per call with a combined estimate from exclusive time
and nested calls. The ranking favors simpler models. A two-property fit needs a 20% reduction in mean
squared error to outrank a one-property fit. The dashboard always displays the original error.
Selecting a fit draws its scatter plot and shows the coefficients and estimated standard errors.
