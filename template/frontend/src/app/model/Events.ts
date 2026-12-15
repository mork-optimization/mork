/** Live events signal when to refresh REST snapshots. The client also accepts unknown event types. */
export interface MorkEventEnvelope {
  readonly eventLogId: string;
  readonly eventId: number;
  readonly type: string;
  readonly timestamp: number;
  readonly workerName: string;
  readonly payload: unknown;
}
