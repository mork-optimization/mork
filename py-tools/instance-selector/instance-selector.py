import argparse
import json
import math
import os
import shutil
import tempfile
from os.path import join
from pathlib import Path

import matplotlib
import numpy as np
import pandas as pd
from pandas import DataFrame
from sklearn import preprocessing
from sklearn.cluster import KMeans
from sklearn.decomposition import PCA

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import seaborn as sns
from yellowbrick.cluster import KElbowVisualizer, SilhouetteVisualizer


SELECTED_INDEX_FILENAME = "selected_instances.index"
SELECTED_MANIFEST_FILENAME = "selected_instances.csv"
DIAGNOSTICS_FILENAME = "selection-diagnostics.json"
OUTPUT_FILES = ("correlation.pdf", "pca.pdf", "kElbow.pdf", "silhouette.pdf", "pairPlot.pdf",
                DIAGNOSTICS_FILENAME, SELECTED_MANIFEST_FILENAME, SELECTED_INDEX_FILENAME)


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
    return correlation


def save_pca(df: DataFrame, output_path: Path, explained_pca_ratio=0.90):
    if len(df) < 3 or np.allclose(df.to_numpy(), 0):
        progress("Skipping PCA for a small or constant instance pool")
        return df.to_numpy(), None
    progress("Running principal component analysis (PCA)")
    pca = PCA()
    transformed = pca.fit_transform(df)
    ratios = pca.explained_variance_ratio_
    cumulative = np.cumsum(ratios, dtype=np.float64)
    # Match sklearn's fractional n_components rule, including exact threshold ties.
    count = min(len(ratios), np.searchsorted(cumulative, explained_pca_ratio, side="right") + 1)

    fig, axis = plt.subplots()
    axis.bar(np.arange(1, len(ratios) + 1), ratios, color="g")
    axis.plot(np.arange(len(ratios) + 1), np.r_[0, cumulative], marker="D")
    axis.axhline(y=explained_pca_ratio, color="black", linestyle="--")
    axis.set(xlabel="Number of components", ylabel="Cumulative explained variance")
    fig.savefig(join(output_path, "pca.pdf"))
    plt.close(fig)

    progress(f"PCA retained {count} components from {df.shape[1]} properties")
    return transformed[:, :count], dict(ratios=ratios.tolist(), cumulative=cumulative.tolist(), retained=int(count))


def elbow_method(df: np.ndarray, output_path: Path, init_kmeans='k-means++', random_state=42, max_iter=1000,
                 max_n_cluster=15):
    upper = min(max_n_cluster, len(df) - 1, len(np.unique(df, axis=0)))
    if upper < 3:
        progress("Using one cluster for a small or constant instance pool")
        return KMeans(n_clusters=1, random_state=random_state, max_iter=max_iter).fit(df), None
    progress(f"Running K-means with the elbow method for 2 to {upper} clusters")
    model = KMeans(init=init_kmeans, random_state=random_state, max_iter=max_iter)

    # Yellowbrick 1.5 checks the removed _estimator_type attribute. Both plots use KMeans.
    visualizer = KElbowVisualizer(model, k=(2, upper + 1), timings=False, force_model=True)
    visualizer.fit(df)
    visualizer.finalize()
    visualizer.ax.set_title("")
    visualizer.ax.set_ylabel("Distortion Score")
    visualizer.ax.set_xlabel("Number of clusters")
    visualizer.show(outpath=join(output_path, "kElbow.pdf"))
    plt.close(visualizer.fig)

    n_clusters = visualizer.elbow_value_ or 1
    kmeans = KMeans(n_clusters=n_clusters, init=init_kmeans, random_state=random_state, max_iter=max_iter).fit(df)
    return kmeans, dict(k=visualizer.k_values_, distortion=visualizer.k_scores_,
                        selected=int(visualizer.elbow_value_) if visualizer.elbow_value_ else None)


def save_silhouette(df: np.ndarray, output_path: Path, kmeans: KMeans):
    if kmeans.n_clusters < 2 or kmeans.n_clusters >= len(df):
        return None, None
    progress("Generating the silhouette diagram")
    visualizer = SilhouetteVisualizer(kmeans, colors='yellowbrick', force_model=True)
    visualizer.fit(df)
    visualizer.finalize()
    visualizer.ax.set_title("")
    visualizer.ax.set_ylabel("Cluster ID")
    visualizer.ax.set_xlabel("Silhouette Coefficients")
    visualizer.show(outpath=join(output_path, "silhouette.pdf"))
    plt.close(visualizer.fig)
    return visualizer.silhouette_samples_, visualizer.silhouette_score_


def save_pairplot(df: np.ndarray, output_path: Path, labels):
    cluster_ids = np.unique(labels)
    palette = dict(zip(cluster_ids, sns.color_palette("husl", n_colors=len(cluster_ids))))

    result = {"Cluster Id": labels}
    for i in range(df.shape[1]):
        result["PCA  " + str(i)] = df[:, i]

    testdf = pd.DataFrame(result)
    pplot = sns.pairplot(testdf, hue="Cluster Id", palette=palette)
    pplot.savefig(join(output_path, "pairPlot.pdf"))
    plt.close(pplot.fig)


def select_instances(points: np.ndarray, model: KMeans, size: float) -> tuple[list[int], np.ndarray]:
    # Rank only the members of each cluster. Equal distances keep input order.
    clusters = []
    distances = np.empty(len(points))
    for cluster, center in enumerate(model.cluster_centers_):
        rows = np.flatnonzero(model.labels_ == cluster)
        distances[rows] = np.linalg.norm(points[rows] - center, axis=1)
        clusters.append(rows[np.argsort(distances[rows], kind="stable")])
    clusters.sort(key=len, reverse=True)

    # Pick one row per cluster per round, starting with the largest cluster.
    target = math.ceil(size * len(points))
    chosen = []
    for rank in range(len(clusters[0])):
        for rows in clusters:
            if rank >= len(rows):
                break
            chosen.append(int(rows[rank]))
            if len(chosen) == target:
                return chosen, distances
    return chosen, distances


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

    for name in (DIAGNOSTICS_FILENAME, SELECTED_MANIFEST_FILENAME, SELECTED_INDEX_FILENAME):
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
    correlation = save_correlation(filtered_df, output)
    pca_df, pca = save_pca(filtered_df, output, variance_ratio)
    kmeans, elbow = elbow_method(pca_df, output, random_state=seed)
    progress(f"Assigned instances to {kmeans.n_clusters} clusters")
    silhouettes, mean_silhouette = save_silhouette(pca_df, output, kmeans)
    progress("Generating the cluster pair plot")
    save_pairplot(pca_df, output, kmeans.labels_)
    progress("Selecting instances by distance to the cluster centroids")
    chosen_rows, distances = select_instances(pca_df, kmeans, size)
    write_selected_manifest(original_df, chosen_rows, output)

    # Export the actual fitted values, indexed by input row. IDs can repeat across archives.
    order = {row: index for index, row in enumerate(chosen_rows, 1)}
    instances = []
    for i, (identifier, path) in enumerate(original_df[["id", "path"]].itertuples(index=False, name=None)):
        instances.append(dict(id=identifier, path=absolute_load_token(path), cluster=int(kmeans.labels_[i]),
                              coordinates=pca_df[i].tolist(), distance=distances[i], order=order.get(i),
                              silhouette=silhouettes[i] if silhouettes is not None else None))
    # A synthetic zero column keeps KMeans usable when no property varies.
    properties = [] if correlation.isna().all().all() else list(filtered_df.columns)
    diagnostics = dict(schemaVersion=1, fraction=size, seed=seed, varianceRatio=variance_ratio,
                       properties=properties, dropped=[key for key in original_df if key not in ("id", "path", *properties)],
                       correlation=correlation.to_numpy(dtype=object, na_value=None).tolist() if properties else [],
                       pca=pca, elbow=elbow, meanSilhouette=mean_silhouette,
                       centers=kmeans.cluster_centers_.tolist(), instances=instances)
    (output / DIAGNOSTICS_FILENAME).write_text(json.dumps(diagnostics, allow_nan=False, separators=(",", ":")),
                                               encoding="utf-8")
    progress(f"Selected {len(chosen_rows)} of {len(original_df)} instances from {kmeans.n_clusters} clusters (target {size:.1%})")
    progress(f"Properties used: {list(filtered_df.columns)}")
    progress(f"Selected instances: {original_df.iloc[chosen_rows]['id'].to_list()}")


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Select a representative subset of instances for preliminary experiments.",
        epilog="If useful for your research, consider citing the original Mork methodology: https://doi.org/10.1162/evco_a_00317")
    parser.add_argument("-p", "--properties", type=Path, default=Path("instance_properties.csv"),
                        help="CSV written by --instance-properties.")
    parser.add_argument("-o", "--output", type=Path, default=Path("output"),
                        help="Directory for the selection index, manifest, diagnostics JSON and plots.")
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
