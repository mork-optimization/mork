"""Command line and Panel entry points for the Mork complexity dashboard."""

import argparse
import json
import math
from pathlib import Path
import tempfile


def describe_fit(fit):
    from fitting import mathml

    parameters = []
    for term, coefficient, error in zip((*fit.terms, None), fit.coefficients, fit.errors, strict=True):
        parameter = dict(term="Intercept", coefficient=coefficient, error=error if math.isfinite(error) else None)
        if term is not None:
            parameter.update(term=str(term), mathml=mathml(term))
        parameters.append(parameter)
    formula = fit.formula.evalf(6)
    return dict(formula=str(formula), mathml=mathml(formula), mse=fit.mse, features=fit.features, parameters=parameters)


def figure_json(figure):
    # Plotly.js supplies its own defaults. Keep the same traces and axes as the Panel view.
    figure.layout.template = None
    return json.loads(figure.to_json())


def export_charts(directory, models):
    """Keep the observations and curves out of the index. Mork loads one component at a time."""
    from dashboard import fit_chart, treemap

    directory.mkdir(parents=True, exist_ok=True)
    for index, model in enumerate(models.values()):
        charts = {}
        for metric, candidates in model.fits.items():
            charts[metric] = [figure_json(fit_chart(model.data, fit, metric)) for fit in candidates]
        (directory / f"{index}.json").write_text(json.dumps(charts, allow_nan=False, separators=(",", ":")),
                                                encoding="utf-8")
    return figure_json(treemap(models, compact=True))


def write_report(args):
    """Fit each experiment/algorithm separately, reading the large event file once."""
    from fitting import analyze, mathml, MIN_POINTS
    from time_stats import read_trace, measurements, numeric_features

    inputs = [args.properties, args.data / "manifest.json", args.data / "executions.csv", args.data / "events.csv"]
    if args.report.resolve() in {file.resolve() for file in inputs}:
        raise ValueError("The report must be separate from the trace and properties files")
    executions, events = read_trace(args.data, args.experiment, args.algorithm, multiple=True)
    groups = []
    for (experiment, algorithm), runs in executions.groupby(["experiment", "algorithm"]):
        selected = events[events.execution_id.isin(runs.index)]
        if selected.empty:
            raise ValueError(f"No timing events for {experiment} / {algorithm}")
        data, properties = measurements(runs.copy(), selected, args.properties)
        features = numeric_features(data, properties, MIN_POINTS)
        components = []
        models = analyze(data, features)
        for path, model in models.items():
            fits = {}
            for metric, candidates in model.fits.items():
                fits[metric] = [describe_fit(fit) for fit in candidates]
            combined = model.combined.evalf(6)
            components.append(dict(path=path, instances=len(model.data), fits=fits,
                                   combined=str(combined), combinedMathml=mathml(combined),
                                   combinedMse=model.combined_mse if math.isfinite(model.combined_mse) else None))
            print(f"{experiment} / {algorithm} / {path}: {fits['time'][0]['formula']} ms per call")
        group = dict(experiment=experiment, algorithm=algorithm, components=components)
        if args.charts:
            group["treemap"] = export_charts(args.charts / str(len(groups)), models)
        groups.append(group)

    report = json.dumps(dict(schemaVersion=1, groups=groups), allow_nan=False, indent=2)
    args.report.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.report.parent) as folder:
        temporary = Path(folder) / "report.json"
        temporary.write_text(report + "\n", encoding="utf-8")
        temporary.replace(args.report)
    print(f"Complexity report written to {args.report}")


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Estimate the time complexity of algorithm components from a Mork TimeStats run.")
    parser.add_argument("-p", "--properties", type=Path, default=Path("instance_properties.csv"),
                        help="CSV written by --instance-properties")
    parser.add_argument("-i", "--data", type=Path, required=True,
                        help="TimeStats run directory containing manifest.json, executions.csv and events.csv")
    parser.add_argument("--experiment", help="Filter by experiment (required for Panel when there are several)")
    parser.add_argument("--algorithm", help="Filter by algorithm (required for Panel when there are several)")
    parser.add_argument("--report", type=Path, help="Write ranked fits for each matching algorithm as JSON and exit")
    parser.add_argument("--charts", type=Path, help="Export interactive Plotly figures for Mork Tools with --report")
    args = parser.parse_args(argv)
    if args.charts and not args.report:
        parser.error("--charts requires --report")

    from time_stats import load_measurements, numeric_features
    from fitting import analyze, MIN_POINTS

    try:
        if args.report:
            return write_report(args)
        data, properties = load_measurements(args.data, args.properties, args.experiment, args.algorithm)
        features = numeric_features(data, properties, MIN_POINTS)
        components = analyze(data, features)
    except (OSError, ValueError, KeyError) as error:
        parser.error(str(error))

    from dashboard import build_dashboard
    return build_dashboard(components)


if __name__ == "__main__":
    dashboard = main()
    if dashboard is not None:
        dashboard.show()
else:
    import panel as pn
    if pn.state.served:
        main().servable()
