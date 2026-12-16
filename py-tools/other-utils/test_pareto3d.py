from pathlib import Path
import tempfile
import unittest

from pareto3d import load_front, plot_fronts


class ParetoTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.paths = [Path(directory.name, name) for name in ("first.txt", "second.txt")]
        for path in self.paths:
            path.write_text("1 2 -3 4\n2 1 4 5\n3 4 -8 6\n")

    def test_signed_profits_and_one_legend_entry_per_file(self):
        fig = plot_fronts(self.paths)
        self.assertEqual(list(fig.data[0].x), [-3, 4, -8])
        self.assertEqual([trace.name for trace in fig.data if trace.showlegend], ["first.txt", "second.txt"])
        self.assertEqual(fig.layout.xaxis.title.text, "Profit")
        self.assertEqual(fig.layout.yaxis2.title.text, "Distance")
        self.assertEqual(fig.layout.yaxis3.title.text, "Latency")
        self.assertEqual(fig.data[0].marker.color, fig.data[2].marker.color)

    def test_3d_labels_describe_the_selected_profit_transform(self):
        fig = plot_fronts(self.paths, "negate", True)
        self.assertEqual(list(fig.data[0].z), [3, -4, 8])
        self.assertEqual(fig.layout.scene.zaxis.title.text, "Profit (negated)")
        self.assertEqual(fig.data[0].name, "first.txt")
        self.assertEqual(load_front(self.paths[0], "absolute").Profit.tolist(), [3, 4, 8])

    def test_bad_rows_identify_the_file(self):
        for row in ("1 2 3", "1 2 3 4 5", "1 2 inf 4", "1 2 nope 4", ""):
            with self.subTest(row=row), self.assertRaisesRegex(ValueError, "first.txt"):
                self.paths[0].write_text(row)
                load_front(self.paths[0], "as-is")
