import type { RunCost } from '../../api';
import type { SeatCost } from '../../reviewPayers';

export interface WorkItemRun {
  runId: string;
  kind: string;
  cost: RunCost;
  listCost: RunCost | null;
  /** The known part of its cost, with the calls that have no price counted. Absent from an older server. */
  paid?: Pick<WorkItemCosts, 'costMillicents' | 'seatCost'>;
  /** Absent from an older server, like each fact below. */
  status?: string | null;
  generation?: number | null;
  /** The plan step it was dispatched for, counted from 0; null for a run of no plan step. */
  stepIndex?: number | null;
  startedAt?: string | null;
  endedAt?: string | null;
  /** Why it failed or was cancelled, in words. */
  failure?: string | null;
}

export interface WorkItemCosts {
  runs: WorkItemRun[];
  costMillicents: number;
  seatCost: SeatCost;
}

export interface WorkItemSummary {
  costs?: WorkItemCosts;
  id: string;
  sourceId: string;
  repositoryId: string;
  repository: string;
  issueKey: string;
  /** The ticket's title when the server last observed it; null until then, and absent from an older server. */
  title?: string | null;
  trackerUrl: string;
  generation: number;
  phase: string;
  workflowStatus: string;
  reason: string;
  postNextAttemptAt?: string | null;
  profile: { id: string; name: string; version: number } | null;
  revision: number;
  updatedAt: string;
}
