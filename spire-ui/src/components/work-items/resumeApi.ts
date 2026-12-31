import { throwResponse } from '../../apiError';
import type { WorkItemSummary } from './workItemTypes';
import { apiFetch } from '../../auth';
import { workReason } from './workReasons';
import type { WorkItemOutcome } from '../../api';

export type ResumeChoice = 'CONTINUE' | 'BACK_TO_PLAN' | 'START_OVER';
/** One fact about a choice: what stays, what goes away, or what happens next. */
export interface ResumeEffect {
  aspect: 'PLAN' | 'STEPS' | 'PULL_REQUEST' | 'NEXT';
  kind: 'KEEP' | 'REMOVE' | 'NEXT';
  text: string;
}
export interface ResumeOption {
  choice: ResumeChoice;
  label: string;
  generation: number;
  consequence: string;
  /** Absent on a server from before the short facts. */
  effects?: ResumeEffect[];
  startHead: string | null;
  builds: { immediate: number; minimum: number | null; shortfall: boolean };
  available: boolean;
  refusals: string[];
}
interface Branch { name: string | null; head: string | null }
export interface ResumePreview {
  revision: number;
  binding: string;
  phase: string;
  generation: number;
  reservedRestart?: Exclude<ResumeChoice, 'CONTINUE'> | null;
  closeState?: 'closed' | 'uncertain' | 'unverified' | null;
  targets: {
    workBranch: Branch;
    configuredBase: Branch;
    preparedBase: Branch;
    preparedCommit: string | null;
    recordedHead: string | null;
    pullRequest: { number: number; url: string } | null;
  };
  retry?: {
    step: number;
    total: number;
    checkpointRun: string | null;
    head: string | null;
    refusal: string | null;
  } | null;
  runs: { spent: number; maxRunsPerItem: number; remaining: number };
  costNote: string;
  repairs?: { spent: number; maximum: number };
  choices: ResumeOption[];
}

async function recheckMessage(response: Response): Promise<string> {
  const body: unknown = await response.json().catch(() => null);
  const fallback = `Could not recheck this item (HTTP ${response.status}).`;
  if (!body || typeof body !== 'object' || !('reason' in body)) return fallback;
  const { reason } = body;
  // Only pass bare codes. Some workReason formatters include a server-supplied payload.
  if (typeof reason !== 'string' || !/^[a-z0-9_]+$/.test(reason)) return fallback;
  const message = workReason(reason);
  return message === reason ? fallback : message;
}

/** Leave other error bodies intact for the standard API error handler. */
async function checkReadmission(response: Response): Promise<void> {
  if (response.status !== 409) return;
  const refusal = await response.clone().json().catch(() => null);
  if (refusal?.reason === 'readmission_requires_open_ticket') throw new Error(workReason(refusal.reason));
}

/** `regenerate` with `readmit` writes a generated item's specification and plan again instead of reusing them (M4 slice 3, A7). */
export async function resumeWorkItem(item: WorkItemSummary, readmit: boolean, note?: string, regenerate?: boolean): Promise<WorkItemOutcome> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(item.id)}/resume`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedRevision: item.revision, readmit, note, regenerate }) });
  if (response.ok) return response.json();
  if (!readmit) throw new Error(await recheckMessage(response));
  await checkReadmission(response);
  return throwResponse(response, 'The work item could not continue; refresh its current policy');
}

async function read<T>(response: Response): Promise<T> {
  if (response.ok) return response.json();
  const body = await response.json().catch(() => null) as { reason?: string } | null;
  throw new Error(body?.reason ? workReason(body.reason) : `Could not recheck this item (HTTP ${response.status}).`);
}

export async function resumePreview(id: string): Promise<ResumePreview> {
  return read(await apiFetch(`/api/work-items/${encodeURIComponent(id)}/resume-preview`, { cache: 'no-store' }));
}

export async function resumeSuspended(id: string, request: {
  expectedRevision: number; binding: string; choice: ResumeChoice; note: string;
}): Promise<WorkItemOutcome> {
  return read(await apiFetch(`/api/work-items/${encodeURIComponent(id)}/resume`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ...request, note: request.note.trim() }),
  }));
}
