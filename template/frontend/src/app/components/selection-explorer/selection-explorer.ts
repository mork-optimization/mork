import { DecimalPipe, PercentPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  input,
  linkedSignal,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SelectionInstance, SelectionReport } from '../../service/tools-client';
import { ToolPlot } from '../tool-plot/tool-plot';
import {
  clusterChart,
  colors,
  correlationChart,
  elbowChart,
  pcaChart,
  silhouetteChart,
  VerticalAxis,
} from './selection-charts';

@Component({
  selector: 'app-selection-explorer',
  imports: [DecimalPipe, PercentPipe, FormsModule, ToolPlot],
  templateUrl: './selection-explorer.html',
  styleUrl: './selection-explorer.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class SelectionExplorer {
  readonly report = input.required<SelectionReport>();
  readonly screening = input(false);
  readonly views = ['Clusters', 'Correlation', 'PCA', 'Elbow', 'Silhouette'] as const;
  readonly view = signal<(typeof this.views)[number]>('Clusters');
  readonly colors = colors;
  readonly selected = computed(
    () => this.report().instances.filter((r) => r.order !== null).length,
  );
  readonly axes = computed(() => {
    const { pca, properties } = this.report();
    return pca ? Array.from({ length: pca.retained }, (_, i) => 'PC ' + (i + 1)) : properties;
  });
  readonly x = linkedSignal({ source: this.axes, computation: () => 0 });
  readonly y = linkedSignal<VerticalAxis>(() => (this.axes().length > 1 ? 1 : 'cluster'));
  readonly figure = computed(() => {
    const report = this.report();
    switch (this.view()) {
      case 'Clusters':
        return this.axes().length ? clusterChart(report, this.axes(), this.x(), this.y()) : null;
      case 'Correlation':
        return report.properties.length ? correlationChart(report) : null;
      case 'PCA':
        return report.pca ? pcaChart(report) : null;
      case 'Elbow':
        return report.elbow ? elbowChart(report) : null;
      case 'Silhouette':
        return report.meanSilhouette !== null ? silhouetteChart(report) : null;
    }
  });

  readonly inspected = signal<SelectionInstance | null>(null);
  readonly query = signal('');
  readonly cluster = signal<number | null>(null);
  readonly scope = signal<'all' | 'selected' | 'remaining'>('all');
  readonly ordered = computed(() =>
    [...this.report().instances].sort(
      (a, b) => (a.order ?? Number.MAX_SAFE_INTEGER) - (b.order ?? Number.MAX_SAFE_INTEGER),
    ),
  );
  readonly filtered = computed(() => {
    const term = this.query().trim().toLowerCase();
    const cluster = this.cluster();
    const scope = this.scope();
    return this.ordered().filter(
      (row) =>
        (cluster === null || cluster === row.cluster) &&
        (scope === 'all' || (scope === 'selected') === (row.order !== null)) &&
        (!term || row.id.toLowerCase().includes(term) || row.path.toLowerCase().includes(term)),
    );
  });
  readonly pageSize = 10;
  readonly offset = linkedSignal({ source: this.filtered, computation: () => 0 });
  readonly page = computed(() =>
    this.filtered().slice(this.offset(), this.offset() + this.pageSize),
  );

  changeX(value: number) {
    if (this.y() === value) this.y.set(this.x());
    this.x.set(value);
  }

  inspectPoint(index: number) {
    const row = this.report().instances[index];
    if (!row) return;
    if (!this.filtered().includes(row)) {
      this.query.set('');
      this.cluster.set(null);
      this.scope.set('all');
    }
    const position = this.filtered().indexOf(row);
    this.offset.set(Math.floor(position / this.pageSize) * this.pageSize);
    this.inspected.set(row);
  }
}
