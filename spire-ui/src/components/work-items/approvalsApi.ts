import { apiFetch } from '../../auth';
import { workRefusal } from './workReasons';

export interface Gate {
  id: string; version: number; state: 'OPEN' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'SUPERSEDED';
  phase: string; generation: number; itemRevision: number; policyRevision: number; artifact: string | null;
  refusal?: { attemptId: string; runId: string; step: number; blocked: { path: string; kind: string }[] } | null;
  openedAt: string; expiresAt: string | null; resolver: string | null; channel: string | null; note: string | null;
}
export interface Freshness { gateId: string; version: number; changes: string[]; incomplete: boolean }
export interface Approval { freshness?: Freshness | null; workItemId: string; issueKey: string; gate: Gate; prReviewAvailable?: boolean; prReviewDetail?: string; trackerCommand?: string | null }
/** The open or the answered decisions; with `item`, only that work item's. */
export async function approvals(history = false, item?: string): Promise<Approval[]> {
  const response = await apiFetch(`/api/approvals?history=${history}${item ? `&item=${encodeURIComponent(item)}` : ''}`);
  if (!response.ok) throw new Error(`${response.status}: ${await response.text()}`);
  return response.json();
}
export class DecisionConflict extends Error {
  constructor(message: string, readonly reason: string, private readonly state?: 'open') {
    super(message);
  }

  get superseded() {
    if (this.state === 'open') return false;
    return this.reason.endsWith('_requires_new_decision') || ['gate_changed', 'gate_expired', 'item_not_active'].includes(this.reason);
  }
}

/** The item can already show a replacement gate. Only the answer response explains why, in the words of `explain`. */
export async function checkAnswer(response: Response, explain = workRefusal, action: 'answer' | 'refresh' = 'answer'): Promise<void> {
  if (response.ok) return;
  const body = await response.text();
  let reason = '', detail: string | null = null;
  try {
    const refusal = JSON.parse(body);
    if (typeof refusal?.reason === 'string') reason = refusal.reason;
    if (typeof refusal?.detail === 'string') detail = refusal.detail;
  } catch { /* A proxy may return plain text or HTML. */ }
  const message = explain(reason, detail);
  const known = message !== reason;
  if (response.status === 409) {
    if (action === 'refresh' && ['artifacts', 'item', 'generation', 'phase'].some(kind => reason === kind + '_changed_requires_new_decision')) {
      throw new DecisionConflict(message + ' This decision is still open. Check the current work item before trying again.', reason, 'open');
    }
    if (!known) throw new DecisionConflict('The decision changed or expired. Refresh approvals before deciding again.', reason);
    throw new DecisionConflict(detail ? 'The decision changed. ' + message : message, reason);
  }
  if (response.status === 503) {
    throw new Error(known ? message + ' No answer was recorded.'
      : 'Current evidence could not be confirmed. No approval was recorded; retry when the source is available.');
  }
  throw new Error(known ? message : 'The server refused the answer (HTTP ' + response.status + ').');
}

/** This endpoint cannot approve, even when the reported change disappeared. */
export async function refreshLand(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/refresh-land`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, note }) });
  return checkAnswer(response, workRefusal, 'refresh');
}

export async function answer(gate: Gate, idempotencyKey: string, approve: boolean, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/answer`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, approve, note }) });
  return checkAnswer(response);
}

/**
 * Accept unverified: the checks of this build did not run, and the operator lets it go on as it is. Only the dashboard
 * can do it, and only with a note; a refusal names its reason.
 */
export async function acceptUnverified(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/accept-unverified`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, note }) });
  return checkAnswer(response);
}

/**
 * Revise with a note (M4 slice 3): a specification or plan result gate goes back to its run with the note. Only the
 * dashboard can ask for it; a refusal names its reason, such as the three revisions being used.
 */
export async function revise(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/revise`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, note }) });
  return checkAnswer(response);
}
