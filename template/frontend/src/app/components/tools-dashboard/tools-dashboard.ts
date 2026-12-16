import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  OnInit,
  inject,
  signal,
} from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatToolbarModule } from '@angular/material/toolbar';
import { ComplexityExplorer } from '../complexity-explorer/complexity-explorer';
import { SelectionExplorer } from '../selection-explorer/selection-explorer';
import {
  ComplexityReport,
  Tool,
  ToolJob,
  ToolRequest,
  ToolsClient,
  ToolWorkspace,
} from '../../service/tools-client';

@Component({
  selector: 'app-tools-dashboard',
  imports: [
    FormsModule,
    MatButtonModule,
    MatProgressBarModule,
    MatToolbarModule,
    ComplexityExplorer,
    SelectionExplorer,
  ],
  templateUrl: './tools-dashboard.html',
  styleUrl: './tools-dashboard.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ToolsDashboard implements OnInit {
  readonly client = inject(ToolsClient);
  private readonly destroy = inject(DestroyRef);
  private timer?: ReturnType<typeof setTimeout>;
  readonly options = signal<ToolWorkspace['options'] | null>(null);
  readonly job = signal<ToolJob | null>(null);
  readonly report = signal<ComplexityReport | null>(null);
  readonly selection = rxResource({
    params: () => {
      const job = this.job();
      if (job?.state !== 'SUCCEEDED' && job?.state !== 'READY_FOR_REVIEW') return undefined;
      const file = job.artifacts.find((f) => f.filename === 'selection-diagnostics.json');
      return file ? { job, id: file.id } : undefined;
    },
    stream: ({ params }) => this.client.selection(params.job, params.id),
  });
  readonly preview = signal('');
  readonly error = signal('');
  readonly busy = signal(false);
  readonly tools: Tool[] = ['SELECT', 'SCREEN', 'COMPLEXITY'];
  readonly names = {
    SELECT: 'Instance selector',
    SCREEN: 'Instance screening',
    COMPLEXITY: 'Complexity analysis',
  };
  readonly descriptions = {
    SELECT: 'Choose a representative subset using numerical instance properties.',
    SCREEN:
      'Measure a fixed algorithm, identify trivial cases and propose training and testing sets for review.',
    COMPLEXITY:
      'Estimate how runtime and call counts scale with instance properties. At least one numeric property needs five distinct values.',
  };
  readonly states = {
    RUNNING: 'Running',
    SUCCEEDED: 'Completed',
    FAILED: 'Failed',
    CANCELLED: 'Cancelled',
    READY_FOR_REVIEW: 'Ready for review',
  };
  tool: Tool = 'SELECT';
  input = '';
  percent = 15;
  threshold = 10;
  sota = '';
  experiment = '';
  repetitions = 5;
  saved = false;
  run = '';
  properties = '';

  ngOnInit() {
    this.destroy.onDestroy(() => clearTimeout(this.timer));
    this.refresh();
  }

  refresh() {
    clearTimeout(this.timer);
    this.client
      .workspace()
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: (workspace) => {
          if (!this.options()) {
            this.input = workspace.options.input;
            this.percent = Number((workspace.options.fraction * 100).toFixed(6));
            this.experiment = workspace.options.experiments[0] ?? '';
            if (workspace.job) this.tool = workspace.job.tool;
          }
          this.options.set(workspace.options);
          this.error.set('');
          this.update(workspace.job);
        },
        error: (e) => this.failed(e),
      });
  }

  launch() {
    if (this.busy() || this.job()?.state === 'RUNNING') return;
    let request: ToolRequest;
    if (this.tool === 'COMPLEXITY') {
      request = this.saved
        ? { tool: this.tool, run: this.run.trim(), properties: this.properties.trim() }
        : {
            tool: this.tool,
            input: this.input.trim(),
            experiment: this.experiment,
            repetitions: this.repetitions,
          };
    } else {
      request = { tool: this.tool, input: this.input.trim(), fraction: this.percent / 100 };
      if (this.tool === 'SCREEN') {
        request.sota = this.sota.trim();
        request.thresholdMillis = this.threshold;
      }
    }
    this.busy.set(true);
    this.error.set('');
    this.client
      .launch(request)
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: (job) => this.update(job),
        error: (e) => this.failed(e),
      });
  }

  cancel(job: ToolJob) {
    this.busy.set(true);
    clearTimeout(this.timer);
    this.client
      .cancel(job)
      .pipe(takeUntilDestroyed(this.destroy))
      .subscribe({
        next: (workspace) => this.update(workspace.job),
        error: (e) => this.failed(e),
      });
  }

  private update(job: ToolJob | null) {
    this.busy.set(false);
    this.job.set(job);
    this.report.set(null);
    this.preview.set('');
    clearTimeout(this.timer);
    if (!job) return;
    if (job.state === 'RUNNING') {
      this.timer = setTimeout(() => this.refresh(), 1500);
      return;
    }
    const filename =
      job.tool === 'COMPLEXITY'
        ? 'complexity.json'
        : job.tool === 'SCREEN'
          ? 'report.md'
          : 'selected_instances.index';
    const artifact = job.artifacts.find((item) => item.filename === filename);
    if (!artifact) return;
    if (job.tool === 'COMPLEXITY') {
      this.client
        .report(job, artifact.id)
        .pipe(takeUntilDestroyed(this.destroy))
        .subscribe({
          next: (report) => {
            if (this.job()?.id !== job.id) return;
            this.report.set(report);
          },
          error: (e) => this.failed(e),
        });
    } else if (artifact.size <= 5_000_000) {
      this.client
        .text(job, artifact.id)
        .pipe(takeUntilDestroyed(this.destroy))
        .subscribe({
          next: (text) => {
            if (this.job()?.id === job.id) this.preview.set(text);
          },
          error: (e) => this.failed(e),
        });
    }
  }

  private failed(error: { error?: { detail?: string }; message?: string }) {
    this.busy.set(false);
    this.error.set(error.error?.detail ?? error.message ?? 'Could not reach Mork Tools.');
  }

  approval(job: ToolJob) {
    const digest = job.proposalSha256;
    return digest
      ? 'java -jar MyProblem.jar --instance-screening-approve --instance-screening.output=' +
          job.directory +
          '/screening --instance-screening.review-sha256=' +
          digest +
          ' --autollm.execution.target=LOCAL --server.port=0'
      : '';
  }
}
