import { TestbedHarnessEnvironment } from '@angular/cdk/testing/testbed';
import { Component, input, output, provideZonelessChangeDetection } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MatSelectHarness } from '@angular/material/select/testing';
import { By } from '@angular/platform-browser';
import { ComplexityExplorer } from '../complexity-explorer/complexity-explorer';
import { ToolPlot } from '../tool-plot/tool-plot';
import { of } from 'rxjs';
import { ToolJob, ToolsClient } from '../../service/tools-client';
import { ToolsDashboard } from './tools-dashboard';

@Component({ selector: 'app-tool-plot', template: '' })
class PlotStub {
  readonly figure = input.required<unknown>();
  readonly selected = output<number>();
}

describe('Tools dashboard', () => {
  const options = { input: 'pool', fraction: 0.25, screening: true, experiments: ['Sweep'] };
  const running: ToolJob = {
    id: 'a',
    tool: 'SELECT',
    state: 'RUNNING',
    directory: 'output',
    log: '',
    artifacts: [],
  };

  function setup(job: ToolJob | null = null, screening = true) {
    const fit = {
      formula: '2*n',
      mathml: '<mrow><mn>2</mn><mo>·</mo><mi>n</mi></mrow>',
      mse: 0.1,
      features: ['n'],
      parameters: [{ term: 'n', mathml: '<mi>n</mi>', coefficient: 2, error: 0.03 }],
    };
    const component = {
      path: 'Solver#run()',
      instances: 8,
      combined: 'n/2',
      combinedMathml: '<mfrac><mi>n</mi><mn>2</mn></mfrac>',
      combinedMse: 0.5,
      fits: {
        time: [fit, { ...fit, formula: 'n**2', mathml: '<msup><mi>n</mi><mn>2</mn></msup>' }],
        time_exclusive: [fit],
        time_count: [
          {
            ...fit,
            formula: '1',
            mathml: '<mn>1</mn>',
            features: [],
            parameters: [{ term: 'Intercept', coefficient: 1, error: 0 }],
          },
        ],
      },
    };
    const group = {
      experiment: 'Sweep',
      algorithm: 'Greedy',
      treemap: { data: [{ type: 'treemap' }] },
      components: [component],
    };
    const client = {
      workspace: () => of({ options: { ...options, screening }, job }),
      launch: vi.fn(() => of(running)),
      cancel: vi.fn(() => of({ options, job: { ...running, state: 'CANCELLED' } })),
      url: () => '/artifact',
      selection: vi.fn(() =>
        of({
          instances: [
            {
              id: 'retained',
              path: '/pool/a',
              order: 1,
              cluster: 0,
              coordinates: [0],
              distance: 0,
              silhouette: null,
            },
          ],
          centers: [[0]],
          properties: [],
          dropped: ['size'],
          pca: null,
          elbow: null,
          correlation: [],
          meanSilhouette: null,
          seed: 42,
          fraction: 0.25,
          varianceRatio: 0.9,
        }),
      ),
      report: () =>
        of({
          groups: [
            {
              ...group,
              components: [component, { ...component, path: 'Solver#run()/Child#work()' }],
            },
            { ...group, algorithm: 'Local search' },
          ],
        }),
      charts: vi.fn(() =>
        of({
          time: [{ data: [1] }, { data: [2] }],
          time_exclusive: [{ data: [3] }],
          time_count: [{ layout: { annotations: [{ text: 'Constant count' }] } }],
        }),
      ),
    };
    TestBed.configureTestingModule({
      imports: [ToolsDashboard],
      providers: [provideZonelessChangeDetection(), { provide: ToolsClient, useValue: client }],
    });
    TestBed.overrideComponent(ComplexityExplorer, {
      remove: { imports: [ToolPlot] },
      add: { imports: [PlotStub] },
    });
    const fixture = TestBed.createComponent(ToolsDashboard);
    fixture.detectChanges();
    return { fixture, client, view: fixture.componentInstance };
  }

  afterEach(() => TestBed.resetTestingModule());

  it('uses the project selection defaults and prevents overlapping launches', () => {
    const { view, client } = setup();
    view.launch();
    view.launch();
    expect(client.launch).toHaveBeenCalledOnce();
    expect(client.launch).toHaveBeenCalledWith({ tool: 'SELECT', input: 'pool', fraction: 0.25 });
    view.cancel(running);
    expect(view.job()?.state).toBe('CANCELLED');
  });

  it('displays the selector on the retained pool without approving the screening', async () => {
    const job: ToolJob = {
      ...running,
      tool: 'SCREEN',
      state: 'READY_FOR_REVIEW',
      artifacts: [{ id: 'results', filename: 'selection-diagnostics.json', size: 500 }],
    };
    const { fixture, client } = setup(job);
    await fixture.whenStable();
    expect(client.selection).toHaveBeenCalledWith(job, 'results');
    const explorer = fixture.nativeElement.querySelector('app-selection-explorer');
    expect(explorer.textContent).toContain('Proposed training selection');
    expect(explorer.textContent).toContain('No properties vary');
    expect(explorer.querySelector('tbody button').textContent).toContain('retained');
    expect(client.launch).not.toHaveBeenCalled();
  });

  it('submits only recording inputs for a replay and renders ranked fits', () => {
    const { view, client, fixture } = setup({
      ...running,
      tool: 'COMPLEXITY',
      state: 'SUCCEEDED',
      artifacts: [{ id: 'report', filename: 'complexity.json', size: 500 }],
    });
    expect(fixture.nativeElement.querySelector('.summary math').textContent).toBe('2·n');
    expect(fixture.nativeElement.querySelector('details math mi').textContent).toBe('n');
    expect(fixture.nativeElement.querySelector('details math mfrac')).toBeTruthy();
    view.saved = true;
    view.run = 'traces/one';
    view.launch();
    expect(client.launch).toHaveBeenCalledWith({
      tool: 'COMPLEXITY',
      run: 'traces/one',
      properties: '',
    });
  });

  it('explains unavailable screening and keeps approval separate from launches', () => {
    const { fixture, client } = setup(
      { ...running, tool: 'SCREEN', state: 'READY_FOR_REVIEW', proposalSha256: 'a'.repeat(64) },
      false,
    );
    expect(fixture.nativeElement.textContent).toContain('autoconfig module');
    expect(fixture.nativeElement.textContent).toContain(
      '--instance-screening.review-sha256=' + 'a'.repeat(64),
    );
    expect(fixture.nativeElement.querySelector('button[type=submit]')).toBeNull();
    expect(client.launch).not.toHaveBeenCalled();
  });

  it('connects treemap clicks, models and measurements to the active recording', async () => {
    const job: ToolJob = {
      ...running,
      tool: 'COMPLEXITY',
      state: 'SUCCEEDED',
      artifacts: [{ id: 'results', filename: 'complexity.json', size: 6_000_000 }],
    };
    const { fixture, client } = setup(job);
    await fixture.whenStable();
    const explorer: ComplexityExplorer = fixture.debugElement.query(
      By.directive(ComplexityExplorer),
    ).componentInstance;
    const plots = () =>
      fixture.debugElement
        .queryAll(By.directive(PlotStub))
        .map((x) => x.componentInstance as PlotStub);
    expect(plots()[0].figure()).toEqual({ data: [{ type: 'treemap' }] });
    expect(client.charts).toHaveBeenCalledWith(job, 0, 0);
    plots()[0].selected.emit(1);
    await fixture.whenStable();
    expect(explorer.component().path).toContain('Child');
    expect(client.charts).toHaveBeenCalledWith(job, 0, 1);
    const select = await TestbedHarnessEnvironment.loader(fixture).getHarness(MatSelectHarness);
    expect(await select.getValueText()).toContain('#1 →');
    await select.clickOptions({ text: /#2 →/ });
    await fixture.whenStable();
    expect(plots()[1].figure()).toEqual({ data: [2] });
    expect(explorer.model().formula).toBe('n**2');
    expect(fixture.nativeElement.querySelector('.summary math msup mn').textContent).toBe('2');
    expect(fixture.nativeElement.querySelector('mat-select math msup')).toBeTruthy();
    expect(fixture.nativeElement.querySelector('tr.active strong').textContent).toContain('#2 →');
    explorer.metric.set('time_count');
    await fixture.whenStable();
    expect(explorer.rank()).toBe(0);
    expect(fixture.nativeElement.querySelector('.summary math').textContent).toBe('1');
    expect(fixture.nativeElement.textContent).toContain('Constant count');
    expect(client.charts).toHaveBeenCalledTimes(2);
    explorer.groupIndex.set(1);
    await fixture.whenStable();
    expect(explorer.componentIndex()).toBe(0);
    expect(client.charts).toHaveBeenCalledWith(job, 1, 0);
    expect(client.launch).not.toHaveBeenCalled();
  });
});
