"""Command line and Panel entry points for the Mork complexity dashboard."""

import argparse
from pathlib import Path


def create_dashboard(argv=None):
    parser = argparse.ArgumentParser(
        description="Estimate the time complexity of algorithm components from a Mork TimeStats run.")
    parser.add_argument("-p", "--properties", type=Path, default=Path("instance_properties.csv"),
                        help="CSV written by --instance-properties")
    parser.add_argument("-i", "--data", type=Path, required=True,
                        help="TimeStats run directory containing manifest.json, executions.csv and events.csv")
    parser.add_argument("--experiment", help="Experiment name, required when the trace contains several")
    parser.add_argument("--algorithm", help="Algorithm name, required when the experiment contains several")
    args = parser.parse_args(argv)

    from time_stats import load_measurements, numeric_features
    from fitting import analyze, MIN_POINTS

    try:
        data, properties = load_measurements(args.data, args.properties, args.experiment, args.algorithm)
        features = numeric_features(data, properties, MIN_POINTS)
        components = analyze(data, features)
    except (OSError, ValueError, KeyError) as error:
        parser.error(str(error))

    from dashboard import build_dashboard
    return build_dashboard(components)


if __name__ == "__main__":
    create_dashboard().show()
else:
    import panel as pn
    if pn.state.served:
        create_dashboard().servable()
