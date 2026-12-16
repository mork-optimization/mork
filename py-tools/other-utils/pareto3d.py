"""Compare distance, latency and profit across Pareto fronts."""

import argparse
from pathlib import Path

import numpy as np
import pandas as pd
import plotly.graph_objects as go
from plotly.colors import qualitative
from plotly.subplots import make_subplots

PROFIT_LABELS = {"as-is": "Profit", "negate": "Profit (negated)", "absolute": "Absolute profit"}


def load_front(path: Path, profit: str) -> pd.DataFrame:
    try:
        data = pd.read_csv(path, sep=r"\s+", header=None, dtype=float)
    except ValueError as error:
        raise ValueError(f"{path}: {error}") from error
    if data.shape[1] != 4 or not np.isfinite(data.to_numpy()).all():
        raise ValueError(f"{path}: expected four finite numbers per row (distance, latency, profit, clients)")
    data.columns = ["Distance", "Latency", "Profit", "Clients"]
    if profit == "negate":
        data["Profit"] = -data["Profit"]
    elif profit == "absolute":
        data["Profit"] = data["Profit"].abs()
    return data


def plot_fronts(paths: list[Path], profit="as-is", show_3d=False):
    pairs = [("Profit", "Latency"), ("Profit", "Distance"), ("Distance", "Latency")]
    figure = go.Figure() if show_3d else make_subplots(rows=1, cols=len(pairs))
    labels = {"Distance": "Distance", "Latency": "Latency", "Profit": PROFIT_LABELS[profit]}
    names = [path.name for path in paths]
    for index, path in enumerate(paths):
        data = load_front(path, profit)
        name = path.name if names.count(path.name) == 1 else str(path)
        color = qualitative.Plotly[index % len(qualitative.Plotly)]
        if show_3d:
            figure.add_scatter3d(x=data.Distance, y=data.Latency, z=data.Profit, name=name,
                                 mode="markers", marker=dict(color=color, size=4), legendgroup=name)
            if len(data) >= 3:
                figure.add_mesh3d(x=data.Distance, y=data.Latency, z=data.Profit, name=name,
                                  color=color, opacity=.4, legendgroup=name, showlegend=False)
            continue
        for column, (x, y) in enumerate(pairs, 1):
            figure.add_trace(go.Scatter(x=data[x], y=data[y], mode="markers", name=name,
                                        marker_color=color, legendgroup=name, showlegend=column == 1),
                             row=1, col=column)
    if show_3d:
        figure.update_scenes(xaxis_title=labels["Distance"], yaxis_title=labels["Latency"],
                             zaxis_title=labels["Profit"])
    else:
        for column, (x, y) in enumerate(pairs, 1):
            figure.update_xaxes(title_text=labels[x], row=1, col=column)
            figure.update_yaxes(title_text=labels[y], row=1, col=column)
    figure.update_layout(title="Pareto fronts", legend_title="Input file")
    return figure


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fronts", type=Path, nargs="+", help="Whitespace-separated Pareto front files")
    parser.add_argument("--3d", dest="show_3d", action="store_true", help="Plot all fronts in one 3D view")
    parser.add_argument("--profit", choices=PROFIT_LABELS, default="as-is",
                        help="Keep signed profits (default), negate a minimized objective, or plot absolute values")
    args = parser.parse_args(argv)
    if not args.show_3d and len(args.fronts) != 2:
        parser.error("Provide two files for comparison or pass --3d to plot all fronts")
    try:
        figure = plot_fronts(args.fronts, args.profit, args.show_3d)
    except (OSError, ValueError) as error:
        parser.error(str(error))
    figure.show()


if __name__ == "__main__":
    main()
