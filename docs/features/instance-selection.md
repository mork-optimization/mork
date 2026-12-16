# Automatic instance selection

To first exclude inputs that reliably reach a common observed best within a short time threshold, use [instance screening](instance-screening.md). Screening proposes a new training/testing selection and requires user approval before publishing the indexes.

Since v0.18, Mork includes an automatic instance selector that can be used to decide which instances 
to use for the preliminary experimentation without user intervention.

## TL;DR

Choose **Instance selector** in [Mork Tools](../tools/python.md#launch-tools-from-the-dashboard), or invoke it directly.

```text
java -jar MyProblem.jar --instance-selector
```

The selector generates the index, CSV manifest, diagnostic data and plots in a temporary directory.
Only after generation succeeds does it publish them in the output folder.
If both `selected_instances.index` and `selected_instances.csv` exist, the selector treats the folder as
a previous selection. It replaces the selection files and removes obsolete selector plots.
It preserves unrelated files and refuses to overwrite a lone file with a reserved output name.

## Explore a selection in Mork Tools

Open **Tools → Instance selector**, choose the input and percentage, then click **Select instances**.
The results show the full pool, with the selected rows first in pick order. Search by ID or path,
filter by cluster or selection status, and click an instance for its full path and coordinates.
The table filters leave the charts and selected files unchanged. Clicking a point or silhouette bar
opens its row and clears any filters that would hide it.

The browser uses Plotly.js to draw the values saved by the Python selector. Hover for values, drag
to zoom, double-click to reset the axes, or use the chart toolbar to save a PNG. The original files
remain available under **Download files**.

| Python output | Website view | How to read it |
|---|---|---|
| `correlation.pdf` | **Correlation** | The same Pearson matrix uses a fixed scale from −1 (orange) through zero to +1 (blue). Up to eight properties, cells also show rounded values. The view lists excluded properties. |
| `pca.pdf` | **PCA** | Individual bars and the cumulative line show explained variance as percentages. Green bars indicate retained components. The dashed line marks the configured target. |
| `kElbow.pdf` | **Elbow** | Each point shows the measured distortion at a tested cluster count. A dashed line marks the detected elbow. When the search finds none, the selector uses one cluster. |
| `silhouette.pdf` | **Silhouette** | Each cluster contains sorted, clickable bars with one score per instance. Dots mark zero scores. The dashed line shows the overall mean. |
| `pairPlot.pdf` | **Clusters** | Choose any two retained dimensions for a scatter plot. PC 1 corresponds to the PDF's PCA 0. Diamonds show picks and rings show centroids. Choose **Cluster ID** for one dimension or **Histogram** for counts by cluster in place of the diagonal density plots. |
| `selected_instances.index` | **Selected instances** | The expandable preview preserves pick order and full load paths, including archive entries. The index remains downloadable. |
| `selected_instances.csv` | **Instance pool** | The CSV keeps the original properties for selected instances. The searchable table also includes the other instances and shows cluster, centroid distance, silhouette and pick order. |
| `selection-diagnostics.json` | All five views and the table | New machine-readable output with the fitted coordinates, scores, settings and paths of all inputs. It is published alongside the index and manifest. |

Small or constant pools can skip PCA, elbow search or silhouette scoring. Each view explains
unavailable results. When PCA is skipped, varying properties are shown in standardized units.
With no varying properties, all instances tie at zero distance and input order decides the picks.

After **Instance screening**, the same explorer covers the retained pool. Picks are proposed training
instances. Testing still includes every retained instance. Inspecting the charts does not approve the split.

**Demo**
<video controls style="width: 100%">
<source src="../instance-selection.mp4" type="video/mp4">
</video>

## Requirements
Install Python 3.11 or newer with `pip` and `venv`. Mork runs `python3` (`python.exe` on Windows) from your PATH to create a local `venv` if needed. The JAR includes the [user requirements](../tools/python.md#framework-users) and installs them automatically in that environment.

Declare at least one varying numeric property for meaningful clustering. See [How it works](#how-it-works)
for details on filtering and dimensionality reduction.

Instance properties can be easily declared during instance load or during instance construction using the method
`MyProblemInstance::setProperty(name,value)`. For example, for a space-free facility layout instance:
```java
    @Override
    public FLPInstance importInstance(BufferedReader reader, String filename) {
        Scanner sc = new Scanner(reader);
        // Instance parsing code removed for simplicity
        ...
        
        var instance = new FLPInstance(filename, lengths, weights, nRows, Map.of());
        double[] avgs = new double[n];
        for (int i = 0; i < weights.length; i++) {
            var row = weights[i];
            avgs[i] = (double) ArrayUtil.sum(row) / n;
        }
        instance.setProperty("n", n);
        instance.setProperty("avgWeights", ArrayUtil.sum(avgs) / n);
        instance.setProperty("minWeights", ArrayUtil.min(avgs));
        instance.setProperty("maxWeights", ArrayUtil.max(avgs));
        return instance;
    }
```

## Configuration
The behaviour of the instance selector can be easily configured, using the following properties:

| Property                           | Description                                                                                          | Default value                         |  
|------------------------------------|------------------------------------------------------------------------------------------------------|---------------------------------------|
| `instances.preliminar-percentage`  | Which proportion of the total set of instances should <br>be selected. Value must be in range (0, 1) | 0.15                                  |
| `instances.preliminar-output-path` | Where to save the preliminary instance index,<br> manifest and generated diagrams                    | output                                |
| `instances.properties-output` | Where to write the numeric properties CSV for selection or `--instance-properties` | instance_properties.csv |
| `instances.for-selection`          | Path to the whole set of instances                                                                   | Property <br>`instances.path.default` |

For example, to use a 20% preliminary set size, and output results to folder preliminar-output, the command would be similar to:
```text
java -jar MyProblem.jar --instance-selector --instances.preliminar-percentage=0.2 --instances.preliminar-output-path=preliminar-output
```
## Training and testing sets

For AutoLLM, first run [instance screening](instance-screening.md) on the full original input pool, unless a matching approved screening and selection already exists. Missing training/testing indexes trigger this preparation; do not bypass screening by selecting training directly from the raw pool. Keep existing approved sets when their provenance and input hashes still match and testing contains the entire retained pool, including training.

Screening invokes Mork's property-based selector on the retained pool. To invoke the selector directly for a separate selection task:

```bash
java -da -jar target/project.jar --instance-selector \
  --instances.for-selection=/absolute/path/retained.index \
  --instances.preliminar-percentage=0.15 \
  --instances.preliminar-output-path=/absolute/path/selection \
  --event.webserver.stop-on-execution-end=true
```

Use `selection/selected_instances.index` as the preliminary training selection. Final `test.index` contains **every retained instance, including all training instances**. Do not subtract the preliminary instances from final testing. Compare canonical load tokens, preserving archive-entry names; file basenames alone do not identify an instance. When moving an index, rebase its relative paths against the destination folder.

Record the original/retained/training/testing counts and the training/testing overlap. Configure AutoLLM `trainingPath` with `train.index` and `comparisonPath` with `test.index`. Standalone AutoConfig uses `instances.path.irace` for training; `instances.path.autollm-comparison` supplies AutoLLM's fallback testing input. Follow the [screening review and approval step](instance-screening.md#review-and-approve) before publishing or using the generated indexes, and keep both sets fixed across campaign trials.

## How it works

### Loading
The instance selector will load all instances specified in property `instances.for-selection`, or if not defined, `instances.path.default`.
If the folder contains folders inside, they will be recursively enumerated. For each instance, all declared properties are calculated, and non-numeric properties are ignored.
A CSV file with the raw property data is exported as `instance_properties.csv`, with a content similar to the following:
```csv
id,path,avgWeights,maxWeights,minWeights,n
A60_01.txt,instances/A60_01.txt,2.00,3.86,0.46,60.0
A60_02.txt,instances/A60_02.txt,1.14,2.7,0.26,60.0
A70_01.txt,instances/A70_01.txt,1.09,2.74,0.18,70.0
compressed_01.txt,instances/data.zip!compressed_01.txt,2.72,3.66,1.87,56.0
```

### Correlation and filtering
The Python script `instance-selector.py` replaces missing, nonnumeric or nonfinite values with zero,
drops constant columns and standardizes the remaining properties. It calculates the Pearson correlation
between each pair of standardized properties and exports it to `$output/correlation.pdf`.
![Correlation](correlation.png)

### Principal Component Analysis
Principal component analysis reduces the dimensionality of the standardized properties.
To decide how many components should be used, we select the minimum number of components whose accumulated
explained variance ratio is greater than a configured preset, normally 90%, and the `$output/pca.pdf` is generated 
containing a diagram detailing this step.
![PCA](pca.png)

### Clustering
Once the dimensionality is reduced, the next step is clustering the instances, using the k-means++ algorithm.
Because the number of clusters is not known in advance, we use the elbow method to decide a reasonable number of clusters.
The elbow method is based on the fact that the distortion score for each clustering try will decrease as we increase
the number of clusters, with diminishing returns. 
We select the number of clusters where the slope of the curve has a significant change, visually, the elbow of the curve.
The selector generates `$output/kElbow.pdf` and `$output/pairPlot.pdf`. The first diagram shows how the selector chose the cluster count.
![kElbow](kElbow.png)

The second shows pairs of coordinates by cluster. When at least two clusters exist, `$output/silhouette.pdf`
also shows how well each instance fits its cluster relative to the nearest other cluster.
![pairPlots](pairPlots.png)

### Instance ranking
Within each cluster the selector ranks instances by Euclidean distance to their centroid across all
retained dimensions. Ties keep input order. Each round visits clusters from largest to smallest,
choosing the next closest remaining instance from each. The requested size is the number of inputs
multiplied by the selected fraction and rounded up.
The selector writes the selected load tokens to `$output/selected_instances.index`. Configure `instances.path.default`
with that file to run the preliminary set without copying the original instances.
