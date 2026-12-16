import type { Data, PlotlyDataLayoutConfig, Shape } from 'plotly.js';
import type { SelectionInstance, SelectionReport } from '../../service/tools-client';

export type VerticalAxis = number | 'cluster' | 'histogram';
export const colors = [
  '#2458bb',
  '#bf501b',
  '#008374',
  '#8e46b1',
  '#b62d65',
  '#727d1c',
  '#00759b',
  '#905939',
  '#42507a',
  '#cc8300',
  '#109746',
  '#6963d1',
  '#bd3535',
  '#358d98',
  '#6f4371',
];

function verticalLine(x: number): Partial<Shape> {
  return {
    type: 'line',
    x0: x,
    x1: x,
    yref: 'paper',
    y0: 0,
    y1: 1,
    line: { color: '#b34023', dash: 'dash' },
  };
}

// Plotly accepts HTML in tick labels and hover text. Input names are literal text.
function label(value: string) {
  return value.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');
}

function instanceLabel(row: SelectionInstance) {
  return label(row.id) + ' · ' + (row.order === null ? 'Not selected' : 'Pick #' + row.order);
}

function clusterRows(report: SelectionReport) {
  const groups = report.centers.map((): number[] => []);
  report.instances.forEach((instance, index) => groups[instance.cluster].push(index));
  return groups;
}

export function clusterChart(
  report: SelectionReport,
  axes: string[],
  x: number,
  y: VerticalAxis,
): PlotlyDataLayoutConfig {
  const data: Data[] = [];
  const pool = report.instances;
  for (const [cluster, indices] of clusterRows(report).entries()) {
    const rows = indices.map((i) => pool[i]);
    const values = rows.map((r) => r.coordinates[x]);
    const name = 'Cluster ' + cluster;
    const color = colors[cluster];
    if (y === 'histogram') {
      data.push({ type: 'histogram', name, x: values, marker: { color } });
    } else {
      data.push({
        type: 'scatter',
        mode: 'markers',
        name,
        x: values,
        y: rows.map((r) => (y === 'cluster' ? cluster : r.coordinates[y])),
        customdata: indices,
        text: rows.map(instanceLabel),
        hovertemplate: '%{text}<br>(%{x:.5g}, %{y:.5g})',
        marker: {
          color,
          opacity: 0.9,
          line: { color: '#fff', width: 1 },
          size: rows.map((r) => (r.order === null ? 9 : 14)),
          symbol: rows.map((r) => (r.order === null ? 'circle' : 'diamond')),
        },
      });
    }
  }
  if (y !== 'histogram') {
    data.push({
      type: 'scatter',
      mode: 'markers',
      name: 'Centroids',
      hoverinfo: 'skip',
      x: report.centers.map((c) => c[x]),
      y: report.centers.map((c, i) => (y === 'cluster' ? i : c[y])),
      marker: { symbol: 'circle-open', color: '#242338', size: 20, line: { width: 2 } },
    });
  }
  return {
    data,
    layout: {
      barmode: 'stack',
      showlegend: true,
      xaxis: { title: { text: label(axes[x]) }, automargin: true },
      yaxis: {
        title: {
          text: y === 'histogram' ? 'Instances' : y === 'cluster' ? 'Cluster ID' : label(axes[y]),
        },
        dtick: y === 'cluster' ? 1 : undefined,
        automargin: true,
      },
    },
  };
}

export function correlationChart(report: SelectionReport): PlotlyDataLayoutConfig {
  const properties = report.properties.map(label);
  return {
    data: [
      {
        type: 'heatmap',
        x: properties,
        y: properties,
        z: report.correlation,
        zmin: -1,
        zmax: 1,
        colorscale: [
          [0, '#b34b21'],
          [0.5, '#f4f4f8'],
          [1, '#185caa'],
        ],
        hoverongaps: false,
        hovertemplate: '%{x} × %{y}<br>r = %{z:.5f}<extra></extra>',
        texttemplate: properties.length <= 8 ? '%{z:.2f}' : '',
        colorbar: { thickness: 12, tickvals: [-1, -0.5, 0, 0.5, 1] },
      },
    ],
    layout: {
      xaxis: { type: 'category', automargin: true, side: 'bottom' },
      yaxis: { type: 'category', automargin: true, autorange: 'reversed' },
    },
  };
}

export function pcaChart(report: SelectionReport): PlotlyDataLayoutConfig {
  const pca = report.pca!;
  const x = pca.ratios.map((_, i) => i + 1);
  return {
    data: [
      {
        type: 'bar',
        name: 'Individual',
        x,
        y: pca.ratios,
        marker: { color: x.map((i) => (i <= pca.retained ? '#268578' : '#b9c9d3')) },
        hovertemplate: 'PC %{x} · %{y:.2%}',
      },
      {
        type: 'scatter',
        mode: 'lines+markers',
        name: 'Cumulative',
        x: [0, ...x],
        y: [0, ...pca.cumulative],
        line: { color: colors[0] },
        hovertemplate: '%{x} components · %{y:.2%}',
      },
    ],
    layout: {
      xaxis: { title: { text: 'Principal components' }, dtick: x.length <= 20 ? 1 : undefined },
      yaxis: { title: { text: 'Explained variance' }, tickformat: '.0%', range: [0, 1.05] },
      shapes: [
        {
          type: 'line',
          xref: 'paper',
          x0: 0,
          x1: 1,
          y0: report.varianceRatio,
          y1: report.varianceRatio,
          line: { color: '#b34023', dash: 'dash' },
        },
      ],
    },
  };
}

export function elbowChart(report: SelectionReport): PlotlyDataLayoutConfig {
  const elbow = report.elbow!;
  return {
    data: [
      {
        type: 'scatter',
        mode: 'lines+markers',
        x: elbow.k,
        y: elbow.distortion,
        line: { color: colors[0] },
        marker: { size: elbow.k.map((k) => (k === elbow.selected ? 14 : 8)) },
        hovertemplate: 'k = %{x}<br>Distortion %{y:.6g}<extra></extra>',
      },
    ],
    layout: {
      xaxis: { title: { text: 'Number of clusters' }, dtick: 1 },
      yaxis: { title: { text: 'Distortion score' }, rangemode: 'tozero', automargin: true },
      shapes: elbow.selected === null ? [] : [verticalLine(elbow.selected)],
    },
  };
}

export function silhouetteChart(report: SelectionReport): PlotlyDataLayoutConfig {
  const data: Data[] = [];
  const ticks: number[] = [];
  let start = 0;
  let minimum = 0;
  let maximum = 0;
  for (const [cluster, indices] of clusterRows(report).entries()) {
    indices.sort((a, b) => report.instances[a].silhouette! - report.instances[b].silhouette!);
    const rows = indices.map((i) => report.instances[i]);
    if (!rows.length) continue;
    minimum = Math.min(minimum, rows[0].silhouette!);
    maximum = Math.max(maximum, rows[rows.length - 1].silhouette!);
    data.push({
      type: 'bar',
      name: 'Cluster ' + cluster,
      orientation: 'h',
      marker: { color: colors[cluster] },
      x: rows.map((r) => r.silhouette),
      y: rows.map((_, i) => start + i),
      customdata: indices,
      text: rows.map(instanceLabel),
      textposition: 'none',
      hovertemplate: '%{text}<br>Silhouette %{x:.5f}',
    });
    // A zero-length bar, common for a singleton cluster, has no clickable area.
    const zeros = indices.filter((i) => report.instances[i].silhouette === 0);
    if (zeros.length) {
      const first = start + indices.indexOf(zeros[0]);
      data.push({
        type: 'scatter',
        mode: 'markers',
        name: 'Cluster ' + cluster,
        marker: { color: colors[cluster], size: 8 },
        x: zeros.map(() => 0),
        y: zeros.map((_, i) => first + i),
        customdata: zeros,
        text: zeros.map((i) => instanceLabel(report.instances[i])),
        hovertemplate: '%{text}<br>Silhouette 0',
      });
    }
    ticks.push(start + (rows.length - 1) / 2);
    start += rows.length + 1;
  }
  return {
    data,
    layout: {
      barmode: 'overlay',
      bargap: 0,
      showlegend: false,
      xaxis: {
        title: { text: 'Silhouette coefficient' },
        range: [Math.max(-1, minimum - 0.1), Math.min(1, maximum + 0.1)],
      },
      yaxis: {
        title: { text: 'Cluster ID' },
        tickvals: ticks,
        ticktext: ticks.map((_, i) => String(i)),
      },
      shapes: [verticalLine(report.meanSilhouette!)],
    },
  };
}
