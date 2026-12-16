import type Highcharts from 'highcharts/esm/highcharts';
import type {} from 'highcharts/options/boxplot';
import { ChartViewModel, InstanceDashboardModel } from '../model/dashboard';
import { InstanceDetail, ObjectiveMode, ResultView } from '../model/normal-experiment';

interface Repetitions {
  scores: Highcharts.PointOptionsObject[];
  convergence: Highcharts.PointOptionsObject[];
  best?: number;
}

export class NormalChartUtil {
  static instance(
    detail: InstanceDetail,
    mode: ObjectiveMode,
    showReference = true,
  ): InstanceDashboardModel {
    const { objective } = detail;
    const better = (candidate: number, best: number) =>
      mode === 'MAXIMIZE' ? candidate > best : candidate < best;
    const groups = new Map<string, Repetitions>();
    function group(name: string): Repetitions {
      let repetitions = groups.get(name);
      if (!repetitions) {
        repetitions = { scores: [], convergence: [] };
        groups.set(name, repetitions);
      }
      return repetitions;
    }
    // Keep the declared order, including algorithms with no completed repetitions.
    for (const { name } of detail.algorithms) group(name);
    let bestSolution: ResultView | null = null;
    for (const result of detail.results) {
      const row = group(result.algorithmName);
      const value = result.objectives[objective];
      const valid = result.state === 'SUCCEEDED' && Number.isFinite(value);
      if (valid) {
        if (row.best === undefined || better(value, row.best)) row.best = value;
        if (!bestSolution || better(value, bestSolution.objectives[objective]))
          bestSolution = result;
      }
      const point = { x: result.ordinal, custom: { iteration: result.iteration } };
      row.scores.push({ ...point, y: valid ? value : null });
      row.convergence.push({ ...point, y: valid ? row.best : null });
    }

    return {
      selectedObjective: objective,
      referenceValue: this.referenceValue(detail),
      scoreChart: this.lineChart(detail, groups, 'scores', showReference),
      convergenceChart: this.lineChart(detail, groups, 'convergence', showReference),
      bestSolution,
    };
  }

  private static referenceValue(detail: InstanceDetail): number | null {
    const value = detail.instance.references[detail.objective];
    return Number.isFinite(value) ? value : null;
  }

  private static scoreAxis(
    detail: InstanceDetail,
    showReference: boolean,
  ): Highcharts.YAxisOptions {
    const visibleReference = showReference ? this.referenceValue(detail) : null;
    const plotLines: Highcharts.YAxisPlotLinesOptions[] = [];
    if (visibleReference !== null) {
      plotLines.push({
        id: 'reference',
        className: 'reference-line',
        value: visibleReference,
        color: '#d32f2f',
        dashStyle: 'Dash',
        width: 2,
        zIndex: 4,
        label: { text: `Reference: ${visibleReference}` },
      });
    }

    return {
      title: { text: detail.objective },
      plotLines,
      softMin: visibleReference ?? undefined,
      softMax: visibleReference ?? undefined,
    };
  }

  private static lineChart(
    detail: InstanceDetail,
    groups: Map<string, Repetitions>,
    metric: 'scores' | 'convergence',
    showReference: boolean,
  ): ChartViewModel {
    const convergence = metric === 'convergence';
    const title =
      detail.instance.instanceName + (convergence ? ' best score across repetitions' : ' scores');
    const description = convergence
      ? 'Best score reached by each algorithm over completed repetitions.'
      : 'Raw score for every successful repetition.';
    const series: Highcharts.SeriesLineOptions[] = [];
    for (const [name, row] of groups) {
      series.push({
        type: 'line',
        name,
        data: row[metric],
        lineWidth: convergence ? 2 : 1,
        marker: { enabled: !convergence },
        animation: false,
        turboThreshold: 0,
      });
    }
    return {
      options: {
        accessibility: { enabled: true, description },
        boost: { enabled: true, useGPUTranslations: true, seriesThreshold: 25 },
        chart: { animation: false, height: 320, spacing: [12, 12, 12, 12] },
        credits: { enabled: false },
        exporting: { enabled: true },
        legend: { enabled: true },
        title: { text: title, style: { display: 'none' } },
        subtitle: {
          text: `Objective: ${detail.objective}`,
        },
        xAxis: {
          allowDecimals: false,
          min: 1,
          title: { text: 'Repetition' },
        },
        yAxis: this.scoreAxis(detail, showReference),
        tooltip: {
          headerFormat: '',
          pointFormat:
            '<b>{series.name}</b><br/>Repetition: {point.x}<br/>Iteration: {point.custom.iteration}<br/>Value: {point.y}',
        },
        plotOptions: {
          series: {
            animation: false,
            connectNulls: false,
          },
        },
        series,
      },
    };
  }

  static distribution(detail: InstanceDetail, showReference = true): ChartViewModel {
    return {
      options: {
        chart: { type: 'boxplot', height: 320, animation: false },
        plotOptions: { series: { animation: false } },
        title: { text: 'Score distribution' },
        credits: { enabled: false },
        exporting: { enabled: true },
        accessibility: { enabled: true },
        xAxis: { categories: detail.algorithms.map((a) => a.name) },
        yAxis: this.scoreAxis(detail, showReference),
        series: [
          {
            type: 'boxplot',
            name: detail.objective,
            data: detail.algorithms.flatMap((a, x) => {
              const stats = a.objective;
              return stats.best === null || stats.worst === null
                ? []
                : [
                    {
                      x,
                      low: Math.min(stats.best, stats.worst),
                      q1: stats.lowerQuartile!,
                      median: stats.median!,
                      q3: stats.upperQuartile!,
                      high: Math.max(stats.best, stats.worst),
                    },
                  ];
            }),
          },
        ],
      },
    };
  }
  static qualityRuntime(detail: InstanceDetail, showReference = true): ChartViewModel {
    const points = new Map<string, Highcharts.PointOptionsObject[]>();
    for (const { name } of detail.algorithms) points.set(name, []);
    for (const result of detail.results) {
      if (result.state !== 'SUCCEEDED' || result.executionTime === null) continue;
      const score = result.objectives[detail.objective];
      if (!Number.isFinite(score)) continue;
      points.get(result.algorithmName)?.push({
        x: result.executionTime / 1000000,
        y: score,
        custom: { iteration: result.iteration },
      });
    }
    return {
      options: {
        chart: { type: 'scatter', height: 320, animation: false },
        plotOptions: { series: { animation: false } },
        title: { text: 'Score versus runtime' },
        credits: { enabled: false },
        exporting: { enabled: true },
        accessibility: { enabled: true },
        xAxis: { title: { text: 'Runtime (ms)' } },
        yAxis: this.scoreAxis(detail, showReference),
        tooltip: {
          pointFormat:
            'Runtime: {point.x} ms<br/>Score: {point.y}<br/>Iteration: {point.custom.iteration}',
        },
        series: Array.from(points, ([name, data]) => ({ type: 'scatter', name, data })),
      },
    };
  }
}
