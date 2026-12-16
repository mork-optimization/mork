import argparse
import math
import os
import shutil
import tempfile
from os.path import join
from pathlib import Path

import pandas as pd  # data manipulation and analysis
import numpy as np  # working with arrays and matrices

from pandas import DataFrame
from sklearn import preprocessing  # standardization  of data
from sklearn.decomposition import PCA  # principal component analysis
from sklearn.cluster import KMeans  # K-Means clustering
from sklearn.metrics import pairwise_distances  # Compute the distance matrix between two vectors
from yellowbrick.cluster import KElbowVisualizer, SilhouetteVisualizer  # elbow method helpers

import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt  # plotting library


import seaborn as sns  # plotting library

import warnings
from matplotlib import MatplotlibDeprecationWarning
warnings.filterwarnings("ignore",category=MatplotlibDeprecationWarning)
warnings.filterwarnings("ignore",category=FutureWarning)


SELECTED_INDEX_FILENAME = "selected_instances.index"
SELECTED_MANIFEST_FILENAME = "selected_instances.csv"
OUTPUT_FILES = ("correlation.pdf", "pca.pdf", "kElbow.pdf", "silhouette.pdf", "pairPlot.pdf",
                SELECTED_MANIFEST_FILENAME, SELECTED_INDEX_FILENAME)


def progress(message: str):
    print(message, flush=True)


def prepare_df(df: DataFrame) -> DataFrame:
    cloned = df.drop(["id", "path"], axis=1).apply(pd.to_numeric, errors="coerce")
    cloned = cloned.replace([np.inf, -np.inf], np.nan).fillna(0)
    cloned = cloned.loc[:, cloned.nunique() > 1]
    if cloned.empty:
        return pd.DataFrame({"constant": np.zeros(len(df))})
    cloned = pd.DataFrame(preprocessing.scale(cloned), columns=cloned.columns)
    return cloned


def save_correlation(df: DataFrame, output_path: str):
    correlation = df.corr()
    fig = plt.figure(figsize=(10, 10))
    sns.heatmap(correlation, vmax=1, square=True, annot=True, cmap='cubehelix')
    plt.title('Correlation between different features')
    plt.savefig(join(output_path, "correlation.pdf"))
    plt.close(fig)
    plt.clf()


def save_pca(df: DataFrame, output_path: str, explained_pca_ratio=0.90) -> DataFrame:
    if len(df) < 3 or np.allclose(df.to_numpy(), 0):
        progress("Skipping PCA for a small or constant instance pool")
        return df.to_numpy()
    progress("Running principal component analysis (PCA)")
    pca = PCA().fit(df)
    line_data = np.cumsum(pca.explained_variance_ratio_)
    line_data = np.insert(line_data, 0, 0)
    plt.bar(np.arange(1, len(pca.explained_variance_ratio_) + 1), pca.explained_variance_ratio_, color='g')
    plt.plot(np.arange(0, len(line_data)), line_data, marker='D')
    plt.xlim(0, len(pca.explained_variance_ratio_))
    plt.axhline(y=explained_pca_ratio, color='black', linestyle='--')
    plt.xlabel('Number of components')
    plt.ylabel('Cumulative explained variance')
    plt.savefig(join(output_path, "pca.pdf"))
    plt.clf()

    sklearn_pca = PCA(n_components=explained_pca_ratio)
    transformed_data = sklearn_pca.fit_transform(df)
    progress(f"PCA retained {transformed_data.shape[1]} components from {df.shape[1]} properties")
    return transformed_data


def elbow_method(df: DataFrame, output_path: str, init_kmeans='k-means++', random_state=42, max_iter=1000,
                 max_n_cluster=15) -> (KMeans, int):
    upper = min(max_n_cluster, len(df) - 1, len(np.unique(df, axis=0)))
    if upper < 3:
        progress("Using one cluster for a small or constant instance pool")
        return KMeans(n_clusters=1, random_state=random_state, max_iter=max_iter).fit(df), 1
    progress(f"Running K-means with the elbow method for 2 to {upper} clusters")
    model = KMeans(init=init_kmeans, random_state=random_state, max_iter=max_iter)

    # Yellowbrick 1.5 checks the removed _estimator_type attribute. Both plots use KMeans.
    visualizer = KElbowVisualizer(model, k=(2, upper + 1), timings=False, force_model=True)
    visualizer.fit(df)  # Fit the data to the visualizer
    visualizer.finalize()
    visualizer.ax.set_title("")
    visualizer.ax.set_ylabel("Distortion Score")
    visualizer.ax.set_xlabel("Number of clusters")
    visualizer.show(outpath=join(output_path, "kElbow.pdf"))
    plt.clf()

    n_clusters = visualizer.elbow_value_ or 1
    kmeans = KMeans(n_clusters=n_clusters, init=init_kmeans, random_state=random_state, max_iter=max_iter).fit(df)
    return kmeans, n_clusters


def save_silhouette(df: DataFrame, output_path: str, kmeans: KMeans):
    if kmeans.n_clusters < 2 or kmeans.n_clusters >= len(df):
        return
    progress("Generating the silhouette diagram")
    visualizer = SilhouetteVisualizer(kmeans, colors='yellowbrick', force_model=True)
    visualizer.fit(df)
    visualizer.finalize()
    visualizer.ax.set_title("")
    visualizer.ax.set_ylabel("Cluster ID")
    visualizer.ax.set_xlabel("Silhouette Coefficients")
    visualizer.show(outpath=join(output_path, "silhouette.pdf"))
    plt.clf()


def save_pairplot(df: DataFrame, output_path: str, labels):
    cluster_ids = np.unique(labels)
    palette = dict(zip(cluster_ids, sns.color_palette("husl", n_colors=len(cluster_ids))))

    result = {"Cluster Id": labels}
    for i in range(df.shape[1]):
        result["PCA  " + str(i)] = df[:, i]

    testdf = pd.DataFrame(result)
    pplot = sns.pairplot(testdf, hue="Cluster Id", palette=palette)
    pplot.savefig(join(output_path, "pairPlot.pdf"))
    plt.close(pplot.fig)


def select_instances(original_df: DataFrame, filtered_df: DataFrame, kmeans: KMeans, labels, n_cluster, size=0.15):
    distances = pairwise_distances(kmeans.cluster_centers_, filtered_df)
    distancesToCentroid = []
    i = 0
    for c in labels:
        distancesToCentroid.append(distances[c][i])
        i += 1

    clusters = {}
    clusters["ClusterId"] = labels
    clusters["Row"] = original_df.index
    clusters["Instance"] = [name for name in original_df["id"]]
    clusters["Distances"] = distancesToCentroid
    cluster_df = pd.DataFrame(clusters)

    sorted_df = []

    for k in range(n_cluster):
        dfk = cluster_df.loc[cluster_df["ClusterId"] == k]
        sorted_df.append(dfk.sort_values(by="Distances", ascending=True).to_numpy())

    # Sort by cluster size
    sorted_df.sort(key=lambda x: -len(x))

    instance_remaining = math.ceil(size * len(labels))
    preliminary_rows = []
    aux = [i for i in sorted_df.copy()]

    stopAt = instance_remaining
    takeFromCluster = 0
    while takeFromCluster < stopAt:
        cluster = aux[takeFromCluster % len(aux)]
        if len(cluster) == 0:
            stopAt += 1
        else:
            row = int(cluster[0][1])
            preliminary_rows.append(row)
            aux[takeFromCluster % len(aux)] = np.delete(cluster, 0, 0)

        takeFromCluster += 1

    return preliminary_rows


def absolute_load_token(load_token: str) -> str:
    # Keep the caller's logical container path, as Mork does. Resolving symlinks
    # would turn /var into /private/var on macOS and invalidate pool membership.
    if "!" not in load_token:
        return os.path.abspath(load_token)
    archive_path, entry_path = load_token.split("!", maxsplit=1)
    return os.path.abspath(archive_path) + "!" + entry_path


def write_selected_manifest(original_df: DataFrame, chosen_rows: list[int], output_folder: str):
    selected_df = original_df.iloc[chosen_rows].copy()
    selected_df["path"] = selected_df["path"].map(absolute_load_token)

    index_path = join(output_folder, SELECTED_INDEX_FILENAME)
    manifest_path = join(output_folder, SELECTED_MANIFEST_FILENAME)
    with open(index_path, "w", encoding="utf-8") as index_file:
        for instance_path in selected_df["path"]:
            index_file.write(f"{instance_path}\n")
    selected_df.to_csv(manifest_path, index=False)


def publish_selection(staging: Path, output: Path, properties: Path):
    # Both files identify a previous selection. A lone plot may belong to the user.
    previous = (output / SELECTED_INDEX_FILENAME).is_file() and (output / SELECTED_MANIFEST_FILENAME).is_file()
    backup = staging / "previous"
    backup.mkdir()
    for name in OUTPUT_FILES:
        target = output / name
        if not target.exists() and not target.is_symlink():
            continue
        if not previous or target.is_symlink() or not target.is_file() or target.samefile(properties):
            raise FileExistsError(f"Refusing to overwrite {target}. Choose a different output directory.")
        shutil.copy2(target, backup / name)

    for name in (SELECTED_MANIFEST_FILENAME, SELECTED_INDEX_FILENAME):
        if not (staging / name).is_file():
            raise FileNotFoundError(f"Selection did not produce {name}")

    # Replace each file in place, publishing the index last. Retire stale optional plots.
    published = []
    try:
        for name in OUTPUT_FILES:
            target = output / name
            source = staging / name
            if source.exists():
                source.replace(target)
            elif (backup / name).exists():
                target.unlink()
            else:
                continue
            published.append(target)
    except (OSError, KeyboardInterrupt):
        for target in reversed(published):
            saved = backup / target.name
            if saved.exists():
                saved.replace(target)
            else:
                target.unlink(missing_ok=True)
        raise


def generate_selection(original_df, output, size, variance_ratio, seed):
    progress(f"Preparing data for {len(original_df)} instances")
    filtered_df = prepare_df(original_df)
    progress("Calculating property correlations")
    save_correlation(filtered_df, output)
    pca_df = save_pca(filtered_df, output, variance_ratio)
    kmeans, n_clusters = elbow_method(pca_df, output, random_state=seed)
    progress(f"Assigning instances to {n_clusters} clusters")
    labels = kmeans.predict(pca_df)
    save_silhouette(pca_df, output, kmeans)
    progress("Generating the cluster pair plot")
    save_pairplot(pca_df, output, labels)
    progress("Selecting instances by distance to the cluster centroids")
    chosen_rows = select_instances(original_df, pca_df, kmeans, labels, n_clusters, size)
    write_selected_manifest(original_df, chosen_rows, output)
    progress(f"Selected {len(chosen_rows)} of {len(original_df)} instances from {n_clusters} clusters (target {size:.1%})")
    progress(f"Properties used: {list(filtered_df.columns)}")
    progress(f"Selected instances: {original_df.iloc[chosen_rows]['id'].to_list()}")


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Select a representative subset of instances for preliminary experiments.",
        epilog="If useful for your research, consider citing the original Mork methodology: https://doi.org/10.1162/evco_a_00317")
    parser.add_argument("-p", "--properties", type=Path, default=Path("instance_properties.csv"),
                        help="CSV written by --instance-properties.")
    parser.add_argument("-o", "--output", type=Path, default=Path("output"),
                        help="Directory for the selection index, manifest and plots.")
    parser.add_argument("-s", "--size", type=float, default=0.15,
                        help="Fraction of instances to select for the preliminary set (default 15%%).")
    parser.add_argument("-vr", "--varianceratio", type=float, default=0.90, help="Explained variance ratio.")
    parser.add_argument("--seed", type=int, default=42, help="Seed for deterministic property-based selection.")
    args = parser.parse_args(argv)
    if not 0 < args.size < 1 or not 0 < args.varianceratio < 1:
        parser.error("Selection fraction and variance ratio must be between zero and one")
    progress(f"Loading instance properties from {args.properties}")
    try:
        original_df = pd.read_csv(args.properties, dtype={"id": str, "path": str}, keep_default_na=False)
    except (OSError, ValueError) as error:
        parser.error(f"Cannot read instance properties: {error}")
    if original_df.empty or not {"id", "path"}.issubset(original_df.columns) or original_df["path"].eq("").any():
        parser.error("Provide a nonempty instance CSV with id and path columns and a path for every row")

    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output, prefix=".mork-selector-") as directory:
        staging = Path(directory)
        generate_selection(original_df, staging, args.size, args.varianceratio, args.seed)
        publish_selection(staging, args.output, args.properties)
    progress(f"Selected instance index written to {args.output / SELECTED_INDEX_FILENAME}")
    progress(f"Selected instance manifest written to {args.output / SELECTED_MANIFEST_FILENAME}")


if __name__ == "__main__":
    main()
