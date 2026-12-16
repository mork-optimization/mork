import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  linkedSignal,
  signal,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatSelectModule } from '@angular/material/select';
import { ComplexityReport, Measurement, ToolJob, ToolsClient } from '../../service/tools-client';
import { ComplexityFormula } from './complexity-formula';
import { ToolPlot } from '../tool-plot/tool-plot';

@Component({
  selector: 'app-complexity-explorer',
  imports: [FormsModule, MatSelectModule, ComplexityFormula, ToolPlot],
  templateUrl: './complexity-explorer.html',
  styleUrl: './complexity-explorer.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ComplexityExplorer {
  private readonly client = inject(ToolsClient);
  readonly job = input.required<ToolJob>();
  readonly report = input.required<ComplexityReport>();
  readonly groupIndex = signal(0);
  readonly group = computed(() => this.report().groups[this.groupIndex()]);
  readonly tree = linkedSignal(() => this.group().treemap);
  readonly root = computed(() =>
    Math.max(
      0,
      this.group().components.findIndex((c) => !c.path.includes('/')),
    ),
  );
  readonly componentIndex = linkedSignal({ source: this.group, computation: () => this.root() });
  readonly component = computed(() => this.group().components[this.componentIndex()]);
  readonly metric = signal<Measurement>('time');
  readonly fits = computed(() => this.component().fits[this.metric()]);
  readonly rank = linkedSignal({ source: this.fits, computation: () => 0 });
  readonly model = computed(() => this.fits()[this.rank()]);
  readonly charts = rxResource({
    params: () => ({ job: this.job(), group: this.groupIndex(), component: this.componentIndex() }),
    stream: ({ params }) => this.client.charts(params.job, params.group, params.component),
  });

  selectComponent(index: number, fromTree = false) {
    const component = this.group().components[index];
    if (!component) return;
    this.componentIndex.set(index);
    // Plotly navigates the hierarchy on tile clicks. Keep it in sync with keyboard selection too.
    if (!fromTree) {
      const { treemap } = this.group();
      const level = index === this.root() ? '' : component.path;
      this.tree.set({ ...treemap, data: treemap.data.map((trace) => ({ ...trace, level })) });
    }
  }

  label(path: string) {
    return path
      .split('/')
      .map((frame) => {
        const [type, signature] = frame.split('#');
        const method = signature?.split('(')[0].split('.').pop();
        return type.split(/[.$]/).pop() + (method ? '.' + method : '');
      })
      .join(' → ');
  }

  number(value: number | null) {
    return value === null ? 'Unavailable' : Number(value.toPrecision(5)).toString();
  }
}
