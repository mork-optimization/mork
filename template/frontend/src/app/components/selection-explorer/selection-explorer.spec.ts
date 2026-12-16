import { Component, input, output } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import type { SelectionReport } from '../../service/tools-client';
import { ToolPlot } from '../tool-plot/tool-plot';
import { SelectionExplorer } from './selection-explorer';

@Component({ selector: 'app-tool-plot', template: '' })
class PlotStub {
  readonly figure = input.required<unknown>();
  readonly selected = output<number>();
}

describe('Selection explorer', () => {
  function setup(overrides: Partial<SelectionReport> = {}) {
    const report: SelectionReport = {
      fraction: 0.15,
      seed: 42,
      varianceRatio: 0.9,
      properties: ['n', 'm'],
      dropped: ['constant'],
      correlation: [
        [1, 0.2],
        [0.2, 1],
      ],
      pca: { retained: 2, ratios: [0.8, 0.2], cumulative: [0.8, 1] },
      elbow: { k: [2, 3], distortion: [4, 3], selected: 2 },
      meanSilhouette: 0.5,
      centers: [
        [1, 2],
        [5, 4],
      ],
      instances: Array.from({ length: 12 }, (_, i) => ({
        id: 'same',
        path: '/pool.zip!case-' + i,
        cluster: i % 2,
        coordinates: [i, i + 1],
        distance: i / 3,
        order: i === 5 ? 1 : i === 0 ? 2 : null,
        silhouette: (11 - i) / 11,
      })),
      ...overrides,
    };
    TestBed.configureTestingModule({ imports: [SelectionExplorer] });
    TestBed.overrideComponent(SelectionExplorer, {
      remove: { imports: [ToolPlot] },
      add: { imports: [PlotStub] },
    });
    const fixture = TestBed.createComponent(SelectionExplorer);
    fixture.componentRef.setInput('report', report);
    fixture.detectChanges();
    return { fixture, report, view: fixture.componentInstance };
  }

  it('uses the recorded axes, scores, threshold and chosen elbow for all five views', () => {
    const { view, report } = setup();
    expect(view.figure()?.data[0]).toMatchObject({
      type: 'scatter',
      x: [0, 2, 4, 6, 8, 10],
      y: [1, 3, 5, 7, 9, 11],
      customdata: [0, 2, 4, 6, 8, 10],
    });
    view.changeX(1);
    expect(view.y()).toBe(0);
    view.y.set('histogram');
    expect(view.figure()?.data[0]).toMatchObject({ type: 'histogram', x: [1, 3, 5, 7, 9, 11] });
    view.view.set('Correlation');
    expect(view.figure()?.data[0]).toMatchObject({ z: report.correlation });
    view.view.set('PCA');
    expect(view.figure()?.data[1]).toMatchObject({ y: [0, 0.8, 1] });
    expect(view.figure()?.layout?.shapes?.[0].y0).toBe(0.9);
    view.view.set('Elbow');
    expect(view.figure()?.data[0]).toMatchObject({ x: [2, 3], y: [4, 3] });
    expect(view.figure()?.layout?.shapes?.[0].x0).toBe(2);
    view.view.set('Silhouette');
    expect(view.figure()?.data[0]).toMatchObject({ customdata: [10, 8, 6, 4, 2, 0] });
    expect(view.figure()?.data.at(-1)).toMatchObject({ type: 'scatter', customdata: [11], x: [0] });
    expect(view.figure()?.layout?.shapes?.[0].x0).toBe(0.5);
  });

  it('keeps pick order and locates chart points across pages, filters and repeated IDs', () => {
    const { view, fixture } = setup();
    expect(
      view
        .page()
        .slice(0, 2)
        .map((r) => r.path),
    ).toEqual(['/pool.zip!case-5', '/pool.zip!case-0']);
    view.scope.set('selected');
    expect(view.filtered()).toHaveLength(2);
    view.cluster.set(1);
    expect(view.filtered()).toHaveLength(1);
    const plot: PlotStub = fixture.debugElement.query(By.directive(PlotStub)).componentInstance;
    plot.selected.emit(11);
    fixture.detectChanges();
    expect(view.offset()).toBe(10);
    expect(fixture.nativeElement.querySelector('.inspection code').textContent).toBe(
      '/pool.zip!case-11',
    );
    expect(fixture.nativeElement.querySelector('.active button').title).toBe('/pool.zip!case-11');
    view.query.set('CASE-4');
    expect(view.offset()).toBe(0);
    expect(view.filtered().map((row) => row.path)).toEqual(['/pool.zip!case-4']);
    expect(view.report().instances[0].order).toBe(2);
  });

  it('distinguishes a missing elbow from an omitted search and skips undefined diagnostics', () => {
    const { view, fixture } = setup({
      properties: [],
      correlation: [],
      pca: null,
      elbow: { k: [2, 3], distortion: [3, 2], selected: null },
      meanSilhouette: null,
    });
    for (const name of ['Clusters', 'PCA', 'Correlation', 'Silhouette'] as const) {
      view.view.set(name);
      expect(view.figure()).toBeNull();
    }
    view.view.set('Elbow');
    fixture.detectChanges();
    expect(view.figure()?.layout?.shapes).toEqual([]);
    expect(fixture.nativeElement.textContent).toContain('No elbow was detected');
  });
});
