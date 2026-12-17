# Complexity analysis

Estimate how the runtime of each algorithm component changes with instance properties such as instance size.
The dashboard shows the call hierarchy, time spent in each component and the best-fitting functions.

## Instance properties
Instance properties (also called *instance features*) are the numeric characteristics of each
instance that the tool uses as the independent variables when fitting complexity functions. Examples are 
the number of nodes or edges of a graph, the number of jobs, the instance size, etc.

These are the same properties you expose from your `Instance` class through `setProperty(key, value)`
(or by overriding `customProperties()`). The analysis reads one value per property and instance and
tries to explain the measured execution times as a function of them.

!!! note
    An instance property is only usable if it takes at least a handful of different values across the
    analyzed instances (5 by default). Properties that are constant, or that barely change, are
    discarded because they cannot explain how the execution time scales. The tool can fit against a
    single property or a pair of properties, penalizing two-property fits to avoid overfitting.

## Run from Mork

In [Mork Tools](python.md#launch-tools-from-the-dashboard), choose **Complexity analysis** and start a new recording or select the directory of a saved recording. The interactive results appear in the same page. Mork uses the Python dashboard’s Plotly charts and runs the controls in Angular. No additional server is needed.

1. Choose an experiment and algorithm. Click a tile in **Call hierarchy** or use the component list. Hover over a tile for its inclusive and exclusive timings. **Reset view** returns to the full tree.
2. Choose a measurement, then pick a ranked fit. The number before the arrow is its rank. For example, `#3 →` marks the third fit for this component and measurement. The dot inside a formula means multiplication.
3. Compare observed instances with the fitted curve. For two properties, drag to rotate the fitted surface. It spans the observed range of each property, including combinations with no observations. Constant measurements show a single value.
4. Inspect the coefficients, standard errors and mean squared error. **Compare time estimates** shows how the direct fit compares with the exclusive and combined estimates.

Changing the view or refreshing the page reuses the completed analysis. To fit the data again, choose **Saved recording**, enter the TimeStats run directory and click **Analyze recording**. This leaves the original measurements intact and skips solver execution.

The equivalent CLI command runs the configured experiments, records component timings and fits each experiment and algorithm separately.

```bash
java -jar MyProblem.jar --complexity-analysis --solver.repetitions=5
```

Mork saves the exact measured inputs' numeric properties as `instance_properties.csv` alongside the trace and `complexity.json` in `time-stats/<run-id>/`. At least one complete numeric property needs five distinct values. Use `--solver.experiments=NAME` to restrict the run and `--complexity.input=instances/` to override the input for every selected experiment.

To fit a completed trace again without executing the solver, pass its directory.

```bash
java -jar MyProblem.jar --complexity-analysis --complexity.run=time-stats/RUN_ID \
    --complexity.output=reports/complexity.json
```

For older recordings, supply `--complexity.properties=PATH` if the matching CSV is missing from both the trace and the launch directory. Use `--complexity.experiment=NAME` or `--complexity.algorithm=NAME` to filter the report. Omitting `--complexity.output` writes or replaces `complexity.json` in the trace directory.

## Record timing and properties separately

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

The original standalone Panel interface is available for users running Python directly. Mork Tools provides the same interactive charts within the existing frontend.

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
For headless use, add `--report complexity.json` to the Python command. This writes a JSON report for all matching experiment and algorithm pairs without starting Panel. The report includes plain text and presentation MathML for the fitted equations. The Mork frontend renders the MathML locally.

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

### TreeMap visualization

The main output is an interactive **treemap**: each box represents an algorithm component, nested
following the call hierarchy (an algorithm contains its constructive, its improver, and so on). Every
box is annotated with the best complexity function found for that component with respect to the
instance properties, so you can see at a glance which components dominate the running time and how
each one scales.

The treemap is interactive: only the top levels are shown initially, and clicking a component expands
its children, letting you drill down into the parts of the algorithm that matter most.

### Fitness chart

For any component you can open a **fitness chart** that plots the measured execution times (as data
points) against the fitted complexity function (as a curve). When the best fit depends on a single
instance property the chart is a 2D plot; when it depends on two properties it becomes a 3D surface.

This chart is how you judge the quality of a fit: if the curve follows the data points closely the
estimated complexity is trustworthy, whereas a poor fit hints that the component's cost depends on
some property that is not being measured, or that more (or larger) instances are needed.