"""Estimate per-call, exclusive and invocation-count models for a component tree."""

from collections import defaultdict
from dataclasses import dataclass
from functools import cache, cached_property
from itertools import combinations
from xml.sax.saxutils import escape

import numpy as np
import pandas as pd
from scipy.optimize import nnls
import sympy as sp
from sympy.printing.mathml import MathMLPresentationPrinter

MEASUREMENTS = ("time", "time_exclusive", "time_count")
MIN_POINTS = 5


class FormulaPrinter(MathMLPresentationPrinter):
    def _print_Symbol(self, symbol, style="plain"):
        # CSV headers are literal names, including underscores and trailing digits.
        # SymPy's MathML printer writes raw XML text nodes.
        identifier = self.dom.createElement("mi")
        identifier.appendChild(self.dom.createTextNode(escape(symbol.name)))
        return identifier


def mathml(expression):
    return FormulaPrinter({"mul_symbol": "dot"}).doprint(expression)


@dataclass
class Fit:
    features: tuple[str, ...]
    terms: tuple[sp.Expr, ...]
    coefficients: tuple[float, ...]
    errors: tuple[float, ...]
    mse: float

    @property
    def score(self):
        # A two-property model must improve MSE by 20% to beat a simpler model.
        return self.mse / 0.8 if len(self.features) == 2 else self.mse

    @cached_property
    def formula(self):
        # Build expressions only for models retained in the ranking.
        result = sp.Float(self.coefficients[-1])
        for term, coefficient in zip(self.terms, self.coefficients[:-1], strict=True):
            result += coefficient * term
        return result


@dataclass
class Component:
    data: pd.DataFrame
    fits: dict[str, list[Fit]]
    combined: sp.Expr
    combined_mse: float


def evaluate(formula, data):
    """Evaluate the expression on all rows, including constant predictions."""
    symbols = sorted(formula.free_symbols, key=str)
    if not symbols:
        return np.full(len(data), float(formula))
    function = sp.lambdify(symbols, formula, modules="numpy", dummify=True)
    return function(*(data[symbol.name].to_numpy(dtype=float) for symbol in symbols))


def basis(x, log):
    log_x = log(x)
    return log_x, x, x * log_x, x ** 2, x ** 3, 2 ** (x / 1_000_000)


def candidate_models(data, features):
    # Transform each property once. Invalid domains (e.g. log(0)) only exclude
    # the affected terms, not the entire property.
    transforms = {}
    for feature in features:
        values = data[feature].to_numpy(dtype=float)
        with np.errstate(all="ignore"):
            columns = basis(values, np.log)
        terms = basis(sp.Symbol(feature), sp.log)
        transforms[feature] = {}
        for index, (term, column) in enumerate(zip(terms, columns, strict=True)):
            if np.isfinite(column).all():
                transforms[feature][index] = (term, column)
                yield (feature,), (term,), (column,)

    if len(data) < MIN_POINTS:
        return
    for first, second in combinations(features, 2):
        for i, (left, x) in transforms[first].items():
            for j, (right, y) in transforms[second].items():
                if i == j:
                    continue
                yield (first, second), (left, right), (x, y)
                with np.errstate(over="ignore", invalid="ignore"):
                    product = x * y
                if np.isfinite(product).all():
                    yield (first, second), (left * right,), (product,)


def fit_component(data, features):
    targets = {}
    fits = {name: [] for name in MEASUREMENTS}
    for name in MEASUREMENTS:
        values = data[name].to_numpy(dtype=float)
        if np.all(values == values[0]):
            fits[name].append(Fit((), (), (float(values[0]),), (0.,), 0.))
        else:
            targets[name] = values
    if not targets:
        return fits

    # All models are linear in their coefficients, including the intercept.
    # Scale columns to keep large cubic and exponential terms well conditioned.
    ones = np.ones(len(data))
    for names, terms, columns in candidate_models(data, features):
        design = np.column_stack((*columns, ones))
        scale = np.abs(design).max(axis=0)
        if np.any(scale == 0):
            continue
        design /= scale
        dof = len(data) - design.shape[1]
        uncertainty = np.linalg.norm(np.linalg.pinv(design), axis=1) / scale
        uncertainty /= np.sqrt(dof) if dof > 0 else np.nan
        for name, values in targets.items():
            try:
                coefficients, residual = nnls(design, values)
            except RuntimeError:
                continue
            mse = float(residual ** 2 / len(values))
            if not np.isfinite(mse):
                continue
            fit = Fit(names, terms, tuple(coefficients / scale), tuple(uncertainty * residual), mse)
            fits[name].append(fit)

    for name, candidates in fits.items():
        if not candidates:
            raise ValueError(f"No valid models for {name} in {data.component.iloc[0]}")
        candidates.sort(key=lambda fit: fit.score)
        singles = [fit for fit in candidates if len(fit.features) <= 1][:5]
        pairs = [fit for fit in candidates if len(fit.features) == 2][:7]
        fits[name] = sorted(singles + pairs, key=lambda fit: fit.score)
    return fits


def analyze(data, features):
    groups = data.groupby("component", sort=False)
    fits = {}
    children = defaultdict(list)
    for index, (name, rows) in enumerate(groups, 1):
        print(f"Fitting component {index}/{len(groups)}", flush=True)
        fits[name] = fit_component(rows, features)
        children[rows.parent.iloc[0]].append(name)

    @cache
    def total_time(name):
        # Each child's total already includes all of its descendants.
        best = fits[name]
        total = best["time_exclusive"][0].formula * best["time_count"][0].formula
        for child in children[name]:
            total += total_time(child)
        return total

    components = {}
    for name, rows in groups:
        combined = total_time(name) / fits[name]["time_count"][0].formula
        with np.errstate(all="ignore"):
            error = evaluate(combined, rows) - rows.time.to_numpy()
            mse = float(np.mean(error ** 2))
        components[name] = Component(rows, fits[name], combined, mse)
    return components
