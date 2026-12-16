"""Interactive views of the fitted component tree."""

import numpy as np
import pandas as pd
import plotly.graph_objects as go
from sympy import latex

from fitting import Component, Fit, evaluate

MEASUREMENT_LABELS = {
    "time": "Time per call (ms)",
    "time_exclusive": "Exclusive time per call (ms)",
    "time_count": "Calls per execution",
}


def component_label(component: str) -> str:
    """Keep full Java signatures as IDs, but shorten package names for the charts."""
    labels = []
    for frame in component.split("/"):
        class_name, _, signature = frame.partition("#")
        short_class = class_name.split(".")[-1].split("$")[-1]
        method = signature.partition("(")[0].split(".")[-1]
        labels.append(f"{short_class}::{method}")
    return " → ".join(labels)


def short(formula):
    return str(formula.evalf(3))


def treemap(components: dict[str, Component], *, compact=False):
    labels, parents, sizes, details = [], [], [], []
    for name, component in components.items():
        data = component.data
        count = data.time_count.mean()
        # Cost and call count can vary together. Average per-instance totals.
        total = (data.time * data.time_count).mean()
        exclusive = (data.time_exclusive * data.time_count).mean()
        inclusive_fit = component.fits["time"][0]
        exclusive_fit = component.fits["time_exclusive"][0]
        labels.append(component_label(data.child.iloc[0]))
        parents.append(data.parent.iloc[0])
        sizes.append(np.sqrt(exclusive))
        details.append([
            total, total / count, count, exclusive, exclusive / count, count,
            component.combined_mse, short(component.combined),
            inclusive_fit.mse, short(inclusive_fit.formula),
            exclusive_fit.mse, short(exclusive_fit.formula),
        ])
        print(f"{component_label(name)} — {short(inclusive_fit.formula)} ms per call "
              f"(MSE {inclusive_fit.mse:.4g})")

    # Mork displays the full comparisons below the charts, so keep its tooltips narrow.
    estimates = (
        "Combined MSE %{customdata[6]:.3g}<br>"
        "Direct MSE %{customdata[8]:.3g}<br>"
        "Exclusive MSE %{customdata[10]:.3g}"
    ) if compact else (
        "Combined (MSE %{customdata[6]:.3g}) %{customdata[7]}<br>"
        "Direct (MSE %{customdata[8]:.3g}) %{customdata[9]}<br>"
        "Exclusive (MSE %{customdata[10]:.3g}) %{customdata[11]}"
    )
    return go.Figure(go.Treemap(
        ids=list(components), labels=labels, parents=parents, values=sizes,
        branchvalues="remainder", maxdepth=5, customdata=details,
        marker=dict(colors=sizes, colorscale="RdYlGn_r", cmin=0, cmax=max(sizes),
                    showscale=True, colorbar_title="√ms"),
        hovertemplate=(
            "<b>%{label}</b><br>"
            "Total %{customdata[0]:.3g} ms (%{customdata[1]:.3g} × %{customdata[2]:.3g})<br>"
            "Exclusive %{customdata[3]:.3g} ms (%{customdata[4]:.3g} × %{customdata[5]:.3g})<br>"
            + estimates + "<extra></extra>"
        ),
    ))


def fit_chart(data: pd.DataFrame, fit: Fit, measurement: str):
    chart = go.Figure()
    label = MEASUREMENT_LABELS[measurement]
    points = dict(mode="markers", name="Observed", text=data.get("instance"),
                  marker=dict(size=7, color="#3046ca", opacity=.85))
    if not fit.features:
        chart.add_annotation(text=f"{label} is constant at {fit.coefficients[0]:.5g}", showarrow=False)
        chart.update_xaxes(visible=False)
        chart.update_yaxes(visible=False)
    elif len(fit.features) == 1:
        feature = fit.features[0]
        x = data[feature]
        grid = pd.DataFrame({feature: np.linspace(x.min(), x.max(), 500)})
        chart.add_scatter(x=x, y=data[measurement], **points)
        chart.add_scatter(x=grid[feature], y=evaluate(fit.formula, grid), mode="lines", name="Fitted",
                          line=dict(color="#c24b20", width=2.5))
        chart.update_layout(xaxis_title=feature, yaxis_title=label)
    else:
        first, second = fit.features
        # A triangulation of correlated samples can collapse to a line. Evaluate the
        # actual fitted expression across both observed feature ranges instead.
        x = np.linspace(data[first].min(), data[first].max(), 25)
        y = np.linspace(data[second].min(), data[second].max(), 25)
        xx, yy = np.meshgrid(x, y)
        grid = pd.DataFrame({first: xx.ravel(), second: yy.ravel()})
        z = evaluate(fit.formula, grid).reshape(xx.shape)
        points["marker"]["size"] = 4
        chart.add_scatter3d(x=data[first], y=data[second], z=data[measurement], **points)
        chart.add_surface(x=x, y=y, z=z, colorscale=["#ffc78d", "#d95917"], showscale=False,
                          opacity=0.65, name="Fitted", showlegend=True)
        chart.update_scenes(xaxis_title=first, yaxis_title=second, zaxis_title=label)
        # View increasing cost surfaces from the low-value corner to avoid an edge-on view.
        chart.update_scenes(camera_eye=dict(x=-1.55, y=-1.65, z=1.55))
    return chart


def build_dashboard(components: dict[str, Component]):
    import panel as pn

    pn.extension("mathjax", "plotly")
    tree = pn.pane.Plotly(treemap(components), width=620, height=500)
    root = next(name for name, component in components.items() if not component.data.parent.iloc[0])
    measurement = pn.widgets.Select(label="Measurement", options={
        label: key for key, label in MEASUREMENT_LABELS.items()
    })

    def selection(event, metric):
        name = event["points"][0].get("id", root) if event else root
        component = components[name]
        fits = component.fits[metric]
        options = {f"#{index + 1} → {short(fit.formula)}": index for index, fit in enumerate(fits)}
        ranked = pn.widgets.Select(label="Ranked fits", options=options, width=500)

        def details(index):
            # Construct only the selected chart, not every candidate in the tree.
            fit = fits[index]
            return pn.Column(
                pn.pane.LaTeX(f"${latex(fit.formula)}$", renderer="mathjax"),
                pn.pane.Plotly(fit_chart(component.data, fit, metric), width=520, height=360),
                pn.pane.Markdown(f"**Mean squared error** {fit.mse:.5g}"),
                pn.Accordion(("Parameters", pn.pane.Str(
                    f"Coefficients: {np.array(fit.coefficients)}\nStandard errors: {np.array(fit.errors)}"
                ))),
            )

        return pn.Column(pn.pane.Str(component_label(name)), ranked, pn.bind(details, ranked))

    return pn.FlexBox(pn.Column(tree, measurement), pn.bind(selection, tree.param.click_data, measurement))
