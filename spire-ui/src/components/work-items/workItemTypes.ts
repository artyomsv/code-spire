import type { RunCost } from '../../api';
import type { SeatCost } from '../../reviewPayers';

export interface WorkItemRun {
  runId: string;
  kind: string;
  cost: RunCost;
  listCost: RunCost | null;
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
