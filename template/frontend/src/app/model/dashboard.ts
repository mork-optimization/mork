import type Highcharts from 'highcharts/esm/highcharts';
import { ResultView } from './normal-experiment';

export interface ChartViewModel {
  readonly viewKey?: string;
  readonly options: Highcharts.Options;
}

export interface InstanceDashboardModel {
  readonly selectedObjective: string;
  readonly referenceValue: number | null;
  readonly scoreChart: ChartViewModel;
  readonly convergenceChart: ChartViewModel;
  readonly bestSolution: ResultView | null;
}
