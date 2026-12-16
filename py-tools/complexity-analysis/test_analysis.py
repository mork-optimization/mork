"""Numerical and interactive checks with known costs."""

import unittest
from unittest.mock import patch
from xml.etree import ElementTree

import numpy as np
import pandas as pd

import dashboard
from fitting import analyze, evaluate, fit_component, mathml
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

    def test_mathml_preserves_property_names_and_powers(self):
        name = "n_2<&>"
        self.data[name] = self.data.n
        self.data["time"] = self.data.n ** 2 + 5
        best = fit_component(self.data, [name])["time"][0]
        formula = ElementTree.fromstring(mathml(best.formula))
        self.assertEqual(formula.findtext(".//msup/mi"), name)
        self.assertEqual(formula.findtext(".//msup/mn"), "2")
        inverse = ElementTree.fromstring(mathml(1 / best.formula))
        self.assertEqual(inverse.tag, "mfrac")
        self.assertEqual(inverse.findtext("mn"), "1")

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
            observed, surface = dashboard.fit_chart(self.data, fit, "time").data
            self.assertEqual(observed.type, "scatter3d")
            self.assertEqual(surface.type, "surface")
            np.testing.assert_allclose(observed.z, self.data.time)
            corner = pd.DataFrame({"n": [n.min()], "m": [m.min()]})
            self.assertAlmostEqual(surface.z[0][0], evaluate(fit.formula, corner)[0])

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
            ranked = next(widget for widget in panel.select() if getattr(widget, "label", "") == "Ranked fits")
            self.assertTrue(list(ranked.options)[2].startswith("#3 → "))
            ranked.value = 2
            self.assertIs(draw.call_args.args[1], models["Root#run()"].fits["time"][2])
            panel[0][1].value = "time_count"
            self.assertEqual(draw.call_args.args[2], "time_count")
            self.assertEqual(draw.call_args.args[1].features, ())


if __name__ == "__main__":
    unittest.main()
