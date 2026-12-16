import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import type { PlotlyDataLayoutConfig } from 'plotly.js';
import { environment } from '../../environments/environment';

export type Tool = 'SELECT' | 'SCREEN' | 'COMPLEXITY';
export interface ToolRequest {
  tool: Tool;
  input?: string;
  fraction?: number;
  sota?: string;
  thresholdMillis?: number;
  experiment?: string;
  repetitions?: number;
  run?: string;
  properties?: string;
}
export interface ToolJob {
  id: string;
  tool: Tool;
  state: 'RUNNING' | 'FAILED' | 'SUCCEEDED' | 'READY_FOR_REVIEW' | 'CANCELLED';
  directory: string;
  recording?: string;
  proposalSha256?: string;
  log: string;
  artifacts: { id: string; filename: string; size: number }[];
}
export interface ToolWorkspace {
  options: { input: string; fraction: number; screening: boolean; experiments: string[] };
  job: ToolJob | null;
}
export interface SelectionInstance {
  id: string;
  path: string;
  cluster: number;
  coordinates: number[];
  distance: number;
  order: number | null;
  silhouette: number | null;
}
export interface SelectionReport {
  fraction: number;
  seed: number;
  varianceRatio: number;
  properties: string[];
  dropped: string[];
  correlation: (number | null)[][];
  pca: { ratios: number[]; cumulative: number[]; retained: number } | null;
  elbow: { k: number[]; distortion: number[]; selected: number | null } | null;
  meanSilhouette: number | null;
  centers: number[][];
  instances: SelectionInstance[];
}
export type Measurement = 'time' | 'time_exclusive' | 'time_count';
export interface ComplexityFit {
  formula: string;
  mathml: string;
  mse: number;
  features: string[];
  parameters: { term: string; mathml?: string; coefficient: number; error: number | null }[];
}
export type ComponentCharts = Record<Measurement, PlotlyDataLayoutConfig[]>;
export interface ComplexityReport {
  groups: {
    experiment: string;
    algorithm: string;
    treemap: PlotlyDataLayoutConfig;
    components: {
      path: string;
      instances: number;
      fits: Record<Measurement, ComplexityFit[]>;
      combined: string;
      combinedMathml: string;
      combinedMse: number | null;
    }[];
  }[];
}

@Injectable({ providedIn: 'root' })
export class ToolsClient {
  private readonly http = inject(HttpClient);
  private readonly base = environment.apiBaseUrl + '/api/tools';

  workspace() {
    return this.http.get<ToolWorkspace>(this.base);
  }
  launch(request: ToolRequest) {
    return this.http.post<ToolJob>(this.base + '/jobs', request);
  }
  cancel(job: ToolJob) {
    return this.http.post<ToolWorkspace>(this.base + '/jobs/' + job.id + '/cancel', {});
  }
  url(job: ToolJob, id: string) {
    return this.base + '/jobs/' + job.id + '/artifacts/' + id;
  }
  report(job: ToolJob, id: string) {
    return this.http.get<ComplexityReport>(this.url(job, id));
  }
  selection(job: ToolJob, id: string) {
    return this.http.get<SelectionReport>(this.url(job, id));
  }
  charts(job: ToolJob, group: number, component: number) {
    return this.http.get<ComponentCharts>(
      `${this.base}/jobs/${job.id}/charts/${group}/${component}`,
    );
  }
  text(job: ToolJob, id: string) {
    return this.http.get(this.url(job, id), { responseType: 'text' });
  }
}
