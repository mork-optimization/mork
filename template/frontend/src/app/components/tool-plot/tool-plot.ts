import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  effect,
  input,
  output,
  signal,
  viewChild,
} from '@angular/core';
import type { PlotlyDataLayoutConfig } from 'plotly.js';

/** Load Plotly only when displaying results in Tools. */
@Component({
  selector: 'app-tool-plot',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div #plot></div>
    @if (failed()) {
      <p role="alert">Could not draw the chart. Reload the page or try another view.</p>
    }
  `,
  styles: `
    :host {
      display: block;
      position: relative;
      min-width: 0;
    }
    div {
      width: 100%;
      height: 100%;
    }
    p {
      position: absolute;
      inset: 1rem;
      color: var(--mat-sys-error);
    }
  `,
})
export class ToolPlot {
  readonly figure = input.required<PlotlyDataLayoutConfig>();
  readonly selected = output<number>();
  readonly failed = signal(false);
  private readonly container = viewChild.required<ElementRef<HTMLElement>>('plot');

  constructor() {
    effect((onCleanup) => {
      const parent = this.container().nativeElement;
      const figure = this.figure();
      const hierarchy = figure.data[0]?.type === 'treemap';
      const target = document.createElement('div');
      target.style.height = '100%';
      parent.appendChild(target);
      this.failed.set(false);
      let purge: (() => void) | undefined;
      onCleanup(() => {
        target.remove();
        purge?.();
      });
      import('plotly.js-dist-min')
        .then(async ({ default: Plotly }) => {
          if (!target.isConnected) return;
          // Plotly mutates trace objects, including binary arrays from Plotly.py.
          const { data, layout } = structuredClone(figure);
          const compact = hierarchy || !!layout?.scene;
          const graph = await Plotly.newPlot(
            target,
            data,
            {
              autosize: true,
              margin: compact ? { t: 28, b: 12, l: 4, r: 4 } : { t: 32, b: 50, l: 62, r: 18 },
              font: { family: 'system-ui, sans-serif', size: 12 },
              legend: { orientation: 'h', x: 0.5, xanchor: 'center', y: 1.04, yanchor: 'bottom' },
              hoverlabel: { align: 'left' },
              ...layout,
            },
            { responsive: true, displaylogo: false, displayModeBar: 'hover' },
          );
          purge = () => Plotly.purge(graph);
          if (!target.isConnected) return purge();
          graph.on('plotly_click', (event) => {
            const point = event.points[0];
            // A cluster trace contains only some rows, so use the original row index.
            const index = hierarchy ? point?.pointNumber : point?.customdata;
            if (typeof index === 'number' && Number.isInteger(index)) this.selected.emit(index);
          });
        })
        .catch(() => {
          if (target.isConnected) this.failed.set(true);
        });
    });
  }
}
