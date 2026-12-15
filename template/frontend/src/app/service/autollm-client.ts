import { Injectable, inject, DestroyRef } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { firstValueFrom, timeout } from 'rxjs';
import { ComparisonCurveRow } from '../util/comparison-chart-util';
import { environment } from '../../environments/environment';
import {
  DatasetEntry,
  DatasetReview,
  ObjectiveModes,
  DatasetSelection,
  CampaignReview,
  CampaignProposal,
  ReviewIdentity,
  FinalScope,
  CampaignReceipt,
  CampaignComparison,
  AutoLlmComparison,
  AutoLlmArtifact,
  AutoLlmCampaign,
  AutoLlmConfig,
  AutoLlmLog,
  AutoLlmLogPreview,
  AutoLlmProgress,
  AutoLlmRecovery,
  AutoLlmServer,
  ScreeningJob,
  ScreeningReview,
} from '../model/autollm';

@Injectable({ providedIn: 'root' })
export class AutoLlmClient {
  private readonly http = inject(HttpClient);
  private readonly destroy = inject(DestroyRef);
  private readonly base = `${environment.apiBaseUrl}/api/autollm`;
  private get<T>(
    path: string,
    params: Record<string, string | number> = {},
    timeoutMillis = 10000,
  ): Promise<T> {
    return firstValueFrom(
      this.http
        .get<T>(this.base + path, { params })
        .pipe(timeout(timeoutMillis), takeUntilDestroyed(this.destroy)),
    );
  }
  private post<T>(path: string, body: unknown = {}): Promise<T> {
    return firstValueFrom(
      this.http.post<T>(this.base + path, body).pipe(takeUntilDestroyed(this.destroy)),
    );
  }
  datasets(config: AutoLlmConfig): Promise<DatasetEntry[]> {
    return this.get('/datasets', {
      repository: config.project.repository,
      artifact: config.project.artifact,
    });
  }
  dataset(config: AutoLlmConfig, id: string): Promise<DatasetEntry> {
    return this.get(
      `/datasets/${encodeURIComponent(id)}`,
      {
        repository: config.project.repository,
        artifact: config.project.artifact,
      },
      120000,
    );
  }
  previewDataset(configuration: AutoLlmConfig, name: string): Promise<DatasetReview> {
    return this.post('/datasets/preview', { configuration, name });
  }
  publishDataset(
    configuration: AutoLlmConfig,
    name: string,
    digest: string,
  ): Promise<DatasetEntry> {
    return this.post('/datasets', { configuration, name, digest });
  }
  defaults(): Promise<AutoLlmConfig> {
    return this.get('/defaults');
  }
  objectives(): Promise<ObjectiveModes> {
    return this.get('/objectives');
  }
  validate(config: AutoLlmConfig): Promise<{ valid: boolean; errors: string[] }> {
    return this.post('/validate', config);
  }
  probeTarget(config: AutoLlmConfig): Promise<Record<string, unknown>> {
    return this.post('/targets/probe', config);
  }
  targetProbe(id: string): Promise<Record<string, unknown>> {
    return this.get(`/targets/probes/${encodeURIComponent(id)}`);
  }
  list(): Promise<{ active: string; campaigns: AutoLlmCampaign[] }> {
    return this.get('/campaigns');
  }
  picker(selected: string): Promise<{
    active: string;
    campaigns: Pick<AutoLlmCampaign, 'id' | 'createdAt' | 'status'>[];
    selected: AutoLlmCampaign | null;
  }> {
    return this.get(`/campaign-picker?selected=${encodeURIComponent(selected)}`);
  }
  detail(id: string): Promise<AutoLlmCampaign> {
    return this.get(`/campaigns/${encodeURIComponent(id)}`);
  }
  status(id: string): Promise<AutoLlmCampaign> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/status`);
  }
  campaignComparison(
    id: string,
    objective: string,
    mode: 'MINIMIZE' | 'MAXIMIZE',
  ): Promise<CampaignComparison> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/comparison`, {
      objective,
      mode,
      ranking: 'NONE',
    });
  }
  async create(config: AutoLlmConfig): Promise<AutoLlmCampaign> {
    const receipt = await this.post<{ id: string }>('/campaigns', config);
    return this.get(`/campaigns/${encodeURIComponent(receipt.id)}/status`);
  }
  private reviewQuery(previous?: ReviewIdentity): string {
    const params = new URLSearchParams({ view: 'review' });
    if (previous) {
      params.set('previousId', previous.id);
      params.set('previousDigest', previous.digest);
    }
    return params.toString();
  }
  proposal(id: string, targets: string[] = [], previous?: ReviewIdentity): Promise<CampaignReview> {
    const path = `/campaigns/${encodeURIComponent(id)}/proposal?${this.reviewQuery(previous)}`;
    // An empty POST is invalid. Inspect the saved selection with GET.
    return targets.length ? this.post(path, { targets }) : this.get(path, {}, 120000);
  }
  proposalDetails(
    { id, digest }: ReviewIdentity,
    previous?: ReviewIdentity,
  ): Promise<CampaignProposal> {
    const params: Record<string, string> = { digest };
    if (previous) {
      params['previousId'] = previous.id;
      params['previousDigest'] = previous.digest;
    }
    return this.get(`/campaigns/${encodeURIComponent(id)}/proposal`, params, 120000);
  }
  finalScope(id: string, includeTrivial: boolean): Promise<FinalScope> {
    return this.get(
      `/campaigns/${encodeURIComponent(id)}/final-scope`,
      { includeTrivial: String(includeTrivial) },
      120000,
    );
  }
  async applyFinalScope({ id, digest, includeTrivial }: FinalScope): Promise<AutoLlmCampaign> {
    const receipt = await firstValueFrom(
      this.http
        .put<CampaignReceipt>(`${this.base}/campaigns/${encodeURIComponent(id)}/final-scope`, {
          digest,
          includeTrivial,
        })
        .pipe(takeUntilDestroyed(this.destroy)),
    );
    return this.status(receipt.id);
  }
  async reviseDataset(id: string, selection: DatasetSelection): Promise<AutoLlmCampaign> {
    const receipt = await firstValueFrom(
      this.http
        .put<{ id: string }>(`${this.base}/campaigns/${encodeURIComponent(id)}/dataset`, selection)
        .pipe(takeUntilDestroyed(this.destroy)),
    );
    return this.get(`/campaigns/${encodeURIComponent(receipt.id)}/status`);
  }
  async editDraft(id: string, config: AutoLlmConfig): Promise<AutoLlmCampaign> {
    const receipt = await firstValueFrom(
      this.http
        .put<{ id: string }>(`${this.base}/campaigns/${encodeURIComponent(id)}/draft`, config)
        .pipe(takeUntilDestroyed(this.destroy)),
    );
    return this.get(`/campaigns/${encodeURIComponent(receipt.id)}/status`);
  }
  amendTrials(id: string, trials: number, previous?: ReviewIdentity): Promise<CampaignReview> {
    return this.post(
      `/campaigns/${encodeURIComponent(id)}/amend-trials?${this.reviewQuery(previous)}`,
      { trials },
    );
  }
  approve(id: string, digest: string): Promise<ReviewIdentity & { accepted: boolean }> {
    return this.post(`/campaigns/${encodeURIComponent(id)}/approve`, { digest });
  }
  baselineCheck(
    id: string,
    targets: string[] = [],
  ): Promise<{
    parameters: number;
    maxParameters: number;
    withinLimit: boolean;
    ready: boolean;
    qualifiedTargets: string[];
    failedTargets: string[];
    targets?: Record<string, { parameters: number | null; problem?: { message: string } }>;
    preparationProblem?: { message: string };
  }> {
    return this.post(`/campaigns/${encodeURIComponent(id)}/baseline-check`, { targets });
  }
  action(
    id: string,
    action: 'start' | 'resume' | 'cancel',
    targets: string[] = [],
    digest?: string,
  ): Promise<CampaignReceipt> {
    return this.post(
      `/campaigns/${encodeURIComponent(id)}/${action}`,
      action === 'start' ? { targets, digest } : {},
    );
  }
  reportStatus(
    id: string,
    requestId?: string,
  ): Promise<import('../model/autollm').AutoLlmReportStatus> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/report`, requestId ? { requestId } : {});
  }
  generateReport(
    id: string,
    selection: { objective: string; mode: 'MINIMIZE' | 'MAXIMIZE' } | null,
  ): Promise<import('../model/autollm').AutoLlmReportStatus> {
    return this.post(`/campaigns/${encodeURIComponent(id)}/report`, selection ?? {});
  }
  addTarget(id: string, server: AutoLlmServer): Promise<CampaignReceipt> {
    return firstValueFrom(
      this.http
        .put<CampaignReceipt>(
          `${this.base}/campaigns/${encodeURIComponent(id)}/targets/${encodeURIComponent(server.id)}`,
          server,
        )
        .pipe(takeUntilDestroyed(this.destroy)),
    );
  }
  targetAction(
    id: string,
    target: string,
    action: 'drain' | 'resume' | 'requalify' | 'remove',
  ): Promise<CampaignReceipt> {
    const path = `/campaigns/${encodeURIComponent(id)}/targets/${encodeURIComponent(target)}`;
    return action === 'remove'
      ? firstValueFrom(
          this.http
            .delete<CampaignReceipt>(this.base + path)
            .pipe(takeUntilDestroyed(this.destroy)),
        )
      : this.post(`${path}/${action}`);
  }
  observation(id: string): Promise<{
    trials: { number: number; progress: AutoLlmProgress }[];
    errors: Record<number, string>;
    recovery: AutoLlmRecovery;
  }> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/observation`);
  }
  progress(id: string, trial: number): Promise<AutoLlmProgress> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/progress`);
  }
  recovery(id: string): Promise<AutoLlmRecovery> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/recovery`);
  }
  resumeTrial(id: string, trial: number): Promise<CampaignReceipt> {
    return this.post(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/resume`);
  }
  failTrial(id: string, trial: number, reason: string): Promise<CampaignReceipt> {
    return this.post(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/fail`, { reason });
  }
  effective(config: AutoLlmConfig): Promise<import('../model/autollm').EffectiveConfiguration> {
    return this.post('/effective-config', config);
  }
  cleanupPlan(
    selection: import('../model/autollm').CleanupSelection,
  ): Promise<import('../model/autollm').CleanupPlan> {
    return this.post('/cleanup/plan', selection);
  }
  cleanupApply(digest: string): Promise<import('../model/autollm').CleanupReceipt> {
    return this.post('/cleanup/apply', { digest });
  }
  cleanupStatus(digest: string): Promise<import('../model/autollm').CleanupReceipt> {
    return this.get(`/cleanup/status?digest=${encodeURIComponent(digest)}`);
  }
  summary(id: string): Promise<Record<string, unknown>> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/summary`);
  }
  activity(id: string, trial: number, attempt: number, cursor: number): Promise<AutoLlmLog> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/activity`, {
      attempt,
      cursor,
    });
  }
  comparison(id: string, trial: number): Promise<AutoLlmComparison> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/comparison`);
  }
  curves(
    id: string,
    trial: number,
    instanceId: string,
  ): Promise<{ curves: ComparisonCurveRow[]; sampled: boolean }> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/trials/${trial}/curves`, { instanceId });
  }
  artifacts(id: string): Promise<AutoLlmArtifact[]> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/artifacts`);
  }
  preview(id: string, path: string, lines: number): Promise<AutoLlmLogPreview> {
    return this.get(`/campaigns/${encodeURIComponent(id)}/preview`, { path, lines });
  }
  artifactUrl(id: string, path: string): string {
    return `${this.base}/campaigns/${encodeURIComponent(id)}/artifact?${new URLSearchParams({ path })}`;
  }
  screenings(): Promise<{ active: string; jobs: ScreeningJob[] }> {
    return this.get('/screenings');
  }
  createScreening(
    config: AutoLlmConfig,
    inputPath: string,
    trainingFraction: number,
  ): Promise<ScreeningJob> {
    return this.post('/screenings', {
      config,
      inputPath,
      trainingFraction,
      settings: {
        sotaFile: config.sotaFile,
        python:
          config.execution.ssh?.servers.find(
            (server) => server.id === config.execution.ssh?.screeningServerId,
          )?.environment?.['MORK_SELECTOR_PYTHON'] ?? 'python3',
      },
    });
  }
  screeningAction(id: string, action: 'resume' | 'cancel'): Promise<ScreeningJob> {
    return this.post(`/screenings/${encodeURIComponent(id)}/${action}`, {});
  }
  screeningReview(id: string): Promise<ScreeningReview> {
    return this.get(`/screenings/${encodeURIComponent(id)}/review`);
  }
  screeningArtifactUrl(id: string, path: string): string {
    return `${this.base}/screenings/${encodeURIComponent(id)}/artifact?${new URLSearchParams({ path })}`;
  }
}
