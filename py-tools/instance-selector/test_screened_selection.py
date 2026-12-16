"""Selection stays valid when runtime screening leaves a small or degenerate pool."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import numpy as np
import pandas as pd

spec = importlib.util.spec_from_file_location("instance_selector", Path(__file__).with_name("instance-selector.py"))
selector = importlib.util.module_from_spec(spec)
spec.loader.exec_module(selector)


class ScreenedSelectionTest(unittest.TestCase):
    def test_invalid_input_and_failed_generation_preserve_previous_results(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            properties = output / "properties.csv"
            args = ["-p", str(properties), "-o", str(output)]
            for name in (*selector.OUTPUT_FILES, "notes.txt"):
                (output / name).write_text("previous " + name)

            with self.assertRaises(SystemExit):
                selector.main(args)
            properties.write_text("id,path,size\na,/data/a,1\nb,/data/b,2\n")
            for option in ("--size", "--varianceratio"):
                with self.assertRaises(SystemExit):
                    selector.main([*args, option, "0"])
            with patch.object(selector, "save_pairplot", side_effect=RuntimeError("failed plot")):
                with self.assertRaisesRegex(RuntimeError, "failed plot"):
                    selector.main(args)

            for name in (*selector.OUTPUT_FILES, "notes.txt"):
                self.assertEqual((output / name).read_text(), "previous " + name)
            self.assertFalse(list(output.glob(".mork-selector-*")))

    def test_refuses_unrelated_files_and_symlinks_with_output_names(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            properties = output / "properties.csv"
            properties.write_text("input")
            plot = output / "correlation.pdf"
            plot.write_text("unrelated")
            with tempfile.TemporaryDirectory(dir=output) as staging, self.assertRaises(FileExistsError):
                selector.publish_selection(Path(staging), output, properties)
            self.assertEqual(plot.read_text(), "unrelated")

            (output / selector.SELECTED_INDEX_FILENAME).touch()
            (output / selector.SELECTED_MANIFEST_FILENAME).touch()
            plot.unlink()
            plot.symlink_to(properties)
            with tempfile.TemporaryDirectory(dir=output) as staging, self.assertRaises(FileExistsError):
                selector.publish_selection(Path(staging), output, properties)
            self.assertTrue(plot.is_symlink())
            self.assertEqual(properties.read_text(), "input")

    def test_publication_rolls_back_after_a_write_error(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            staging = output / "staging"
            staging.mkdir()
            properties = output / "input.csv"
            properties.touch()
            for name in selector.OUTPUT_FILES:
                (output / name).write_text("old")
                (staging / name).write_text("new")
            replace = Path.replace

            def fail_index(source, target):
                if source == staging / selector.SELECTED_INDEX_FILENAME:
                    raise PermissionError("locked index")
                return replace(source, target)

            with patch.object(Path, "replace", fail_index), self.assertRaises(PermissionError):
                selector.publish_selection(staging, output, properties)
            for name in selector.OUTPUT_FILES:
                self.assertEqual((output / name).read_text(), "old")

    def test_cli_writes_cluster_plots_and_selects_default_fraction(self):
        with tempfile.TemporaryDirectory() as directory:
            properties = Path(directory, "properties.csv")
            output = Path(directory, "output")
            # Four well-separated groups of five instances.
            rows = [(i, f"/data/{i}.txt", 100 * (i // 5) + i % 5) for i in range(20)]
            pd.DataFrame(rows, columns=["id", "path", "size"]).to_csv(properties, index=False)

            with patch.object(selector, "print", create=True) as output_line:
                selector.main(["-p", str(properties), "-o", str(output), "-vr", "0.9"])
            messages = [call.args[0] for call in output_line.call_args_list]
            for phase in ("Loading", "Preparing", "correlations", "PCA", "K-means", "silhouette",
                          "pair plot", "Selecting instances", "index written"):
                self.assertTrue(any(phase in message for message in messages), phase)
            self.assertTrue(all(call.kwargs.get("flush") for call in output_line.call_args_list))

            self.assertEqual(len((output / "selected_instances.index").read_text().splitlines()), 3)
            for plot in ("kElbow.pdf", "silhouette.pdf"):
                self.assertGreater((output / plot).stat().st_size, 0)
            report = json.loads((output / selector.DIAGNOSTICS_FILENAME).read_text())
            self.assertEqual(report["correlation"], [[1.]])
            self.assertEqual(report["pca"]["retained"], 1)
            self.assertEqual(report["elbow"]["k"], list(range(2, 16)))
            self.assertEqual(len(report["centers"]), report["elbow"]["selected"])
            instances = report["instances"]
            self.assertEqual(len(instances), 20)
            self.assertAlmostEqual(report["meanSilhouette"], np.mean([row["silhouette"] for row in instances]))
            chosen = sorted((row for row in instances if row["order"]), key=lambda row: row["order"])
            self.assertEqual([row["path"] for row in chosen], (output / selector.SELECTED_INDEX_FILENAME).read_text().splitlines())
            for row in instances:
                center = report["centers"][row["cluster"]]
                self.assertAlmostEqual(row["distance"], np.linalg.norm(np.subtract(center, row["coordinates"])))

            notes = output / "notes.txt"
            notes.write_text("keep")
            properties.write_text("id,path,size\na,/data/a,1\nb,/data/b,2\n")
            selector.main(["-p", str(properties), "-o", str(output)])
            self.assertEqual(notes.read_text(), "keep")
            self.assertEqual(len((output / "selected_instances.index").read_text().splitlines()), 1)
            for plot in ("pca.pdf", "kElbow.pdf", "silhouette.pdf"):
                self.assertFalse((output / plot).exists())
            small = json.loads((output / selector.DIAGNOSTICS_FILENAME).read_text())
            self.assertEqual(small["properties"], ["size"])
            self.assertIsNone(small["pca"])
            self.assertIsNone(small["elbow"])
            self.assertIsNone(small["meanSilhouette"])

    def test_constant_report_has_no_fake_property_or_undefined_json_values(self):
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory)
            properties = output / "properties.csv"
            properties.write_text("id,path,size,missing\nsame,/a.zip!a,1,\nsame,/a.zip!b,1,\n")
            selector.main(["-p", str(properties), "-o", directory])
            report = json.loads((output / selector.DIAGNOSTICS_FILENAME).read_text())
            self.assertEqual(report["properties"], [])
            self.assertEqual(report["dropped"], ["size", "missing"])
            self.assertEqual(report["correlation"], [])
            self.assertEqual([row["path"] for row in report["instances"]], ["/a.zip!a", "/a.zip!b"])
            self.assertEqual([row["order"] for row in report["instances"]], [1, None])
            self.assertIsNone(report["instances"][0]["silhouette"])

    def test_pairplot_supports_thirteen_clusters_and_the_full_elbow_range(self):
        for count in (13, 15):
            with self.subTest(count=count), tempfile.TemporaryDirectory() as directory:
                labels = np.repeat(np.arange(count), 3)
                points = np.arange(len(labels), dtype=float).reshape(-1, 1)
                selector.save_pairplot(points, directory, labels)
                self.assertGreater(Path(directory, "pairPlot.pdf").stat().st_size, 0)

    def test_selected_tokens_preserve_logical_paths_through_symlinks(self):
        with tempfile.TemporaryDirectory() as directory:
            real = Path(directory, "real")
            real.mkdir()
            alias = Path(directory, "alias")
            alias.symlink_to(real, target_is_directory=True)
            token = str(alias / "instances.zip") + "!nested/instance.txt"
            self.assertEqual(selector.absolute_load_token(token), token)
            self.assertEqual(selector.absolute_load_token(str(alias / "instance.txt")), str(alias / "instance.txt"))

    def select(self, count, properties):
        data = pd.DataFrame({"id": ["same-id"] * count,
                             "path": [f"/data/archive.zip!group-{i}/instance.txt" for i in range(count)],
                             **properties})
        with tempfile.TemporaryDirectory() as directory:
            prepared = selector.prepare_df(data)
            reduced, _ = selector.save_pca(prepared, directory)
            model, _ = selector.elbow_method(reduced, directory, random_state=1234)
            rows, _ = selector.select_instances(reduced, model, .15)
            selector.write_selected_manifest(data, rows, directory)
            tokens = Path(directory, "selected_instances.index").read_text().splitlines()
            self.assertEqual(len(tokens), int(np.ceil(.15 * count)))
            self.assertEqual(len(tokens), len(set(tokens)))
            self.assertTrue(set(tokens) <= set(data["path"]))
            return rows

    def test_pca_matches_fractional_sklearn_with_one_fit(self):
        data = pd.DataFrame(np.random.default_rng(42).normal(size=(30, 5)))
        expected = selector.PCA(n_components=.7).fit_transform(data)
        model = selector.PCA()
        with tempfile.TemporaryDirectory() as directory, patch.object(selector, "PCA", return_value=model) as pca:
            actual, details = selector.save_pca(data, directory, .7)
        pca.assert_called_once()
        np.testing.assert_allclose(actual, expected)
        self.assertEqual(details["retained"], expected.shape[1])
        np.testing.assert_allclose(details["cumulative"], model.explained_variance_ratio_.cumsum())

    def test_round_robin_skips_depleted_clusters_and_keeps_ties_stable(self):
        points = np.array([[3], [1], [-1], [2], [12], [11], [20]])
        model = selector.KMeans(n_clusters=3)
        model.cluster_centers_ = np.array([[0], [10], [20]])
        model.labels_ = np.array([0, 0, 0, 0, 1, 1, 2])
        chosen, distances = selector.select_instances(points, model, .9)
        self.assertEqual(chosen, [1, 5, 6, 2, 4, 3, 0])
        np.testing.assert_allclose(distances, [3, 1, 1, 2, 2, 1, 0])

    def test_one_instance_can_be_selected_for_training_and_full_testing(self):
        self.select(1, {"n": [10]})

    def test_two_instances_select_the_preliminary_fraction(self):
        self.select(2, {"n": [10, 20]})

    def test_small_pool_bounds_elbow_search(self):
        self.select(5, {"n": list(range(5)), "k": [2, 2, 3, 3, 4]})

    def test_constant_or_missing_features_have_deterministic_one_cluster_fallback(self):
        first = self.select(20, {"n": [7] * 20, "optional": [float("nan")] * 20})
        second = self.select(20, {"n": [7] * 20, "optional": [float("nan")] * 20})
        self.assertEqual(first, second)
        self.select(3, {})


if __name__ == "__main__":
    unittest.main()
