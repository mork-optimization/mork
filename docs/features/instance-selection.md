# Automatic instance selection

To first exclude inputs that reliably reach a common observed best within a short time threshold, use [instance screening](instance-screening.md). Screening proposes a new training/testing selection and requires user approval before publishing the indexes.

Since v0.18, Mork includes an automatic instance selector that can be used to decide which instances 
to use for the preliminary experimentation without user intervention.

## TL;DR

Any JAR file built con Mork v0.18 or later, can be invoked as follows:
```text
java -jar MyProblem.jar --instance-selector
```

The selector generates the index, CSV manifest and plots in a temporary directory.
Only after generation succeeds does it publish them in the output folder.
If both `selected_instances.index` and `selected_instances.csv` exist, the selector treats the folder as
a previous selection. It replaces the selection files and removes obsolete selector plots.
It preserves unrelated files and refuses to overwrite a lone file with a reserved output name.

**Demo**
<video controls style="width: 100%">
<source src="../instance-selection.mp4" type="video/mp4">
</video>

## Requirements
Install Python 3.11 or newer with `pip` and `venv`. Mork runs `python3` (`python.exe` on Windows) from your PATH to create a local `venv` if needed. The JAR includes the [user requirements](../tools/python.md#framework-users) and installs them automatically in that environment.

Moreover, the instance must declare at least one numeric property to use for classification. 
The more properties declared, the better. Any redundant information in instance properties will be 
automatically removed, see section [How it works](#how-it-works) for more information.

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
The data is then loaded by the Python script `instance_selector.py`, and the first step is 
calculating the correlation between each pair of properties, and exporting it to `$output/correlation.pdf`. Example:
![Correlation](correlation.png)

### Principal Component Analysis
Then, characteristics are standardized and the PCA (Principal Component Analysis) method is used to reduce
the dimensionality of the characteristics set. 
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

While the second one can be used to visually validate the quality of the clustering:
![pairPlots](pairPlots.png)

### Instance ranking
The last step consists on ranking the instances in each cluster according to their distance to the cluster centroid,
and selecting the top instances for each cluster, up to the number of instances requested. 
The amount of selected preliminary instances is the multiplication of the ratio defined by the user and the total number of instances detected.
The selector writes the selected load tokens to `$output/selected_instances.index`. Configure `instances.path.default`
with that file to run the preliminary set without copying the original instances.
