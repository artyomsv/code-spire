import type { WorkItemOutcome } from '../../api';
import { apiFetch } from '../../auth';
import { LIMITS } from './workJourney';
import { workReason } from './workReasons';

/** The numbers a raise can change: the six limits, named as the policy names them, and the repairs, which no policy holds. */
export interface LimitNumbers {
  gateTtlSeconds: number;
  /** The builds of the plan. A maximum of 0 stops the repairs too. */
  maxRunsPerItem: number;
  maxRepairsPerItem: number;
  maxStepsPerPlan: number;
  maxWallClockSeconds: number;
  maxCostMillicents: number;
  maxCallsPerItem: number;
}

export interface LimitRef { name: string; version: number }

export interface LimitUse { runs: number; repairs: number; steps: number; wallSeconds: number; costMillicents: number; calls: number }

/** What a raise would do now (artyomsv/code-spire#755). The server reads the ticket's labels for it and decides nothing. */
export interface LimitRaisePreview {
  revision: number;
  phase: string;
  /** The limit reached, or null when the limits already allow the item to go on. */
  limit: string | null;
  /** Whether a repair of the pull request comes next, so that more builds are more repairs; else they are builds of the plan. */
  repairs: boolean;
  /** The builds of the plan that earlier raises granted; they are inside `now` and `adopted`. */
  extraRuns: number;
  /** The repairs that earlier raises granted; they are inside `now` and `adopted`. */
  extraRepairs: number;
  stepsLeft: number;
  /** Every profile the ticket's labels select now. */
  profiles: LimitRef[];
  ceiling: LimitRef;
  admitted: LimitRef | null;
  used: LimitUse;
  now: LimitNumbers;
  adopted: LimitNumbers;
}

export interface LimitRaiseInput {
  expectedRevision: number;
  adoptLimits: boolean;
  extraRuns: number;
  extraRepairs: number;
  note: string;
  /** What the admin saw and confirmed; the server refuses when it computes other numbers. */
  newLimits: LimitNumbers;
}

export class LimitRaiseRefused extends Error {
  constructor(message: string, readonly reason: string) {
    super(message);
  }
}

/** Outside `workKeys.all`: the read asks the forge for the labels, so no change notice may repeat it. */
export const limitRaiseKey = (id: string) => ['work-limit-raise', id] as const;

async function answered<T>(response: Response): Promise<T> {
  if (response.ok) return response.json();
  const body = await response.text();
  let reason = '', detail: string | null = null;
  try {
    const refusal = JSON.parse(body);
    if (typeof refusal?.reason === 'string') reason = refusal.reason;
    if (typeof refusal?.detail === 'string') detail = refusal.detail;
  } catch { /* A proxy may return plain text or HTML. */ }
  if (!reason) throw new Error(`${response.status}: ${body}`);
  const limit = reason === 'limit_still_reached' && detail ? LIMITS[detail] : undefined;
  throw new LimitRaiseRefused(limit ? `${workReason(reason)} Limit reached: ${limit}.` : workReason(reason), reason);
}

const path = (id: string) => `/api/work-items/${encodeURIComponent(id)}/limit-raise`;

export async function readLimitRaise(id: string): Promise<LimitRaisePreview> {
  return answered(await apiFetch(path(id)));
}

/** Records the decision and continues the item. A refusal records nothing. */
export async function raiseLimits(item: { id: string }, input: LimitRaiseInput): Promise<WorkItemOutcome> {
  return answered(await apiFetch(path(item.id), { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(input) }));
}
