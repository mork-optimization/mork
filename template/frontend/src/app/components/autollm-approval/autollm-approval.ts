import { DatePipe, DecimalPipe, JsonPipe } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatPaginatorModule } from '@angular/material/paginator';
import { DatasetSelection, ReviewLocation } from '../../model/autollm';
import { AutoLlmStore } from '../../store/autollm-store';
import { AutoLlmDatasetEditor } from '../autollm-editors/dataset-editor';

@Component({
  selector: 'app-autollm-approval',
  imports: [
    DatePipe,
    DecimalPipe,
    JsonPipe,
    MatButtonModule,
    MatCardModule,
    MatPaginatorModule,
    AutoLlmDatasetEditor,
  ],
  templateUrl: './autollm-approval.html',
  styleUrl: './autollm-approval.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AutoLlmApproval {
  readonly store = inject(AutoLlmStore);
  readonly settingsDirty = input(false);
  readonly edit = output<void>();
  readonly saved = output<void>();
  readonly search = signal('');
  readonly showEvidence = signal(false);
  readonly page = signal(0);
  readonly editing = signal(false);
  readonly dirty = signal(false);
  readonly hosts = computed(() => Object.entries(this.store.proposal()?.targets ?? {}));
  readonly selected = computed(() => this.hosts().filter(([, host]) => host.selected));
  readonly hostGroups = computed(() => {
    const groups = new Map<string, { ids: string[]; description: string }>();
    for (const [id, host] of this.selected()) {
      const state = host.ready ? 'Ready' : 'Unqualified';
      const description = [
        state,
        host.draining ? 'Draining' : '',
        (host.workers ?? 'Unknown') + ' workers',
        (host.heap || 'Unknown') + ' heap',
      ]
        .filter(Boolean)
        .join(' · ');
      const group = groups.get(description);
      if (group) group.ids.push(id);
      else groups.set(description, { ids: [id], description });
    }
    return [...groups.values()];
  });
  readonly blocked = computed(() => {
    const review = this.store.proposal();
    if (!review) return '';
    if (this.store.reviewProblem()) return this.store.reviewProblem();
    if (this.settingsDirty()) return 'Save or cancel your settings changes before approval.';
    if (this.dirty()) return 'Validate the revised dataset before launching or cancel the edit.';
    if (this.store.scopePreview()) return 'Apply or dismiss the preview to continue.';
    if (!review.amendment && this.store.active())
      return 'A campaign is already active. Check its status before launching.';
    if (review.amendment && this.store.active() !== review.id)
      return 'This campaign is no longer active. Check its status before approving.';
    if (!review.ready || !review.generation.ready)
      return 'Resolve the blockers above and review again.';
    return '';
  });
  readonly selection = computed<DatasetSelection>(() => {
    const details = this.store.proposalDetails();
    const screening = details?.screening;
    const excluded = {
      ...(screening?.selection?.excluded ??
        screening?.screening?.excluded ??
        screening?.excluded ??
        {}),
    };
    const training = details?.training ?? [],
      testing = details?.testing ?? [];
    const accounted = new Set([...training, ...testing]);
    for (const path of screening?.originalPool ?? screening?.screening?.originalPool ?? []) {
      if (!accounted.has(path) && !(path in excluded)) excluded[path] = '';
    }
    return { training, testing, excluded };
  });
  readonly membership = computed(() => {
    const selection = this.selection();
    const training = new Map(selection.training.map((id, i) => [id, i + 1]));
    const testing = new Map(selection.testing.map((id, i) => [id, i + 1]));
    return [
      ...new Set([...testing.keys(), ...training.keys(), ...Object.keys(selection.excluded)]),
    ].map((path) => ({
      path,
      training: training.get(path),
      testing: testing.get(path),
      reason: selection.excluded[path] ?? '',
    }));
  });
  readonly matches = computed(() => {
    const query = this.search().toLowerCase();
    return this.membership().filter(
      (row) => !query || (row.path + ' ' + row.reason).toLowerCase().includes(query),
    );
  });
  constructor() {
    effect(() => {
      this.store.proposal();
      this.search.set('');
      this.showEvidence.set(false);
      this.page.set(0);
      this.cancelDataset();
    });
  }
  cancelDataset(): void {
    this.editing.set(false);
    this.dirty.set(false);
  }
  async reviseDataset(selection: DatasetSelection): Promise<void> {
    await this.store.reviseDataset(selection);
    this.saved.emit();
  }
  async applyScope(): Promise<void> {
    await this.store.applyScope();
    this.saved.emit();
  }
  disk(location: ReviewLocation): string {
    const gib = (n: number) =>
      (n / 1073741824).toLocaleString('en-US', { maximumFractionDigits: 2 });
    const free = location.capacity.availableBytes;
    return (
      gib(location.additionalPeak.lowBytes) +
      '–' +
      gib(location.additionalPeak.highBytes) +
      ' GiB extra · ' +
      (free == null ? 'free space unknown' : gib(free) + ' GiB free')
    );
  }
}
