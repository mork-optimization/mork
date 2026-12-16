import argparse

import pandas as pd
from pandas import DataFrame

import plotly.express as px
import plotly.graph_objects as go
from plotly.subplots import make_subplots

# Use colors from a plotly scale
colors = px.colors.qualitative.Plotly


def load_df(path: str) -> DataFrame:
    df = pd.read_csv(path, sep=r"\s+", names=["Distance", "Latency", "Profit", "nClients"])
    df.drop(['nClients'], axis=1, inplace=True)
    df['Profit'] = df['Profit'].abs()
    return df


def scatter_tests(df1: DataFrame, df2: DataFrame):
    fig = make_subplots(rows=2, cols=2)
    fig.add_trace(
        go.Scatter(x=df1['Profit'], y=df1['Latency'], mode='markers', name='SOTA'),
        row=1, col=1
    )
    fig.add_trace(
        go.Scatter(x=df2['Profit'], y=df2['Latency'], mode='markers', name='Mio'),
        row=1, col=1
    )

    fig.add_trace(
        go.Scatter(x=df1['Profit'], y=df1['Distance'], mode='markers', name='SOTA'),
        row=1, col=2
    )
    fig.add_trace(
        go.Scatter(x=df2['Profit'], y=df2['Distance'], mode='markers', name='Mio'),
        row=1, col=2
    )

    fig.add_trace(
        go.Scatter(x=df1['Distance'], y=df1['Latency'], mode='markers', name='SOTA'),
        row=2, col=1
    )
    fig.add_trace(
        go.Scatter(x=df2['Distance'], y=df2['Latency'], mode='markers', name='Mio'),
        row=2, col=1
    )

    fig.show()


def pareto3d(fronts: list[DataFrame]):
    meshes = []

    for i, front in enumerate(fronts):
        meshes.append(go.Mesh3d(
            x=front['Distance'],
            y=front['Latency'],
            z=front['Profit'],
            opacity=0.5,
            color=colors[i % len(colors)]
        ))

    fig = go.Figure(data=meshes)
    fig.update_layout(
        scene=dict(
            xaxis_title='Distance',
            yaxis_title='Latency',
            zaxis_title='Profit'
        )
    )

    fig.show()


def main():
    parser = argparse.ArgumentParser(description="Compare Pareto fronts by distance, latency and profit.")
    parser.add_argument("fronts", nargs="+", help="Whitespace-separated Pareto front files")
    parser.add_argument("--3d", dest="show_3d", action="store_true", help="Plot all fronts in one 3D view")
    args = parser.parse_args()
    if args.show_3d:
        pareto3d([load_df(path) for path in args.fronts])
    elif len(args.fronts) == 2:
        scatter_tests(load_df(args.fronts[0]), load_df(args.fronts[1]))
    else:
        parser.error("Provide two files for comparison or pass --3d to plot all fronts")


if __name__ == '__main__':
    main()
