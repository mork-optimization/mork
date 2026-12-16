"""Numerical and interactive checks with known costs."""

import unittest
from unittest.mock import patch

import numpy as np
import pandas as pd

import dashboard
from fitting import analyze, evaluate, fit_component
from time_stats import numeric_features


class AnalysisTest(unittest.TestCase):
    def setUp(self):
        n = np.arange(1., 13.)
        m = np.random.default_rng(42).permutation(n)
        self.data = pd.DataFrame({
            "component": "Root#run()", "parent": "", "child": "Root#run()",
            "n": n, "m": m, "time": 3 * n + 4, "time_exclusive": 4., "time_count": 1.,
        })

    def test_linear_and_constant_models(self):
        fits = fit_component(self.data, ["n"])
        direct = fits["time"][0]
        np.testing.assert_allclose(direct.coefficients, [3, 4], atol=1e-10)
        np.testing.assert_allclose(evaluate(direct.formula, self.data), self.data.time)
        counts = fits["time_count"]
        self.assertEqual(len(counts), 1)
        self.assertEqual(counts[0].features, ())
        np.testing.assert_allclose(evaluate(counts[0].formula, self.data), 1.)

    def test_two_feature_ranking_does_not_change_reported_error(self):
        n, m = self.data.n, self.data.m
        for times in (3 * n + 2 * m ** 2 + 4, 2 * n * m ** 2 + 4):
            self.data["time"] = times + np.sin(n) * .1
            fit = fit_component(self.data, ["n", "m"])["time"][0]
            self.assertEqual(fit.features, ("n", "m"))
            error = evaluate(fit.formula, self.data) - self.data.time
            self.assertAlmostEqual(fit.mse, np.mean(error ** 2))
            self.assertGreater(fit.mse, 0)
            self.assertAlmostEqual(fit.score, fit.mse / .8)
            self.assertEqual(len(dashboard.fit_chart(self.data, fit, "time").data), 2)

    def test_invalid_transforms_do_not_remove_usable_features(self):
        self.data["x"] = np.linspace(-1., 2e9, len(self.data))
        self.data["time"] = self.data.x * 1e-10 + 3
        self.data["missing"] = None
        self.data["constant"] = 1
        features = numeric_features(self.data, ["missing", "constant", "x"], 5)
        self.assertEqual(features, ["x"])
        best = fit_component(self.data, features)["time"][0]
        np.testing.assert_allclose(evaluate(best.formula, self.data), self.data.time)

    def test_nested_prediction_accounts_for_call_counts(self):
        child = self.data.assign(component="Root#run()/Child#work()", parent="Root#run()",
                                 child="Child#work()", time=self.data.n, time_exclusive=self.data.n,
                                 time_count=3.)
        models = analyze(pd.concat([self.data, child]), ["n"])
        root = models["Root#run()"]
        np.testing.assert_allclose(evaluate(root.combined, root.data), self.data.time)
        self.assertAlmostEqual(root.combined_mse, 0.)

    def test_dashboard_only_renders_the_selected_fit(self):
        models = analyze(self.data, ["n", "m"])
        with patch.object(dashboard, "fit_chart", wraps=dashboard.fit_chart) as draw:
            panel = dashboard.build_dashboard(models)
            panel.get_root()
            self.assertEqual(draw.call_count, 1)
            panel[0][1].value = "time_count"
            self.assertEqual(draw.call_args.args[2], "time_count")
            self.assertEqual(draw.call_args.args[1].features, ())


if __name__ == "__main__":
    unittest.main()
