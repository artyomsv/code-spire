import { apiFetch } from '../../auth';
import { workRefusal } from './workReasons';

export interface Gate {
  id: string; version: number; state: 'OPEN' | 'APPROVED' | 'REJECTED' | 'EXPIRED' | 'SUPERSEDED';
  phase: string; generation: number; itemRevision: number; policyRevision: number; artifact: string | null;
  refusal?: { attemptId: string; runId: string; step: number; blocked: { path: string; kind: string }[] } | null;
  openedAt: string; expiresAt: string | null; resolver: string | null; channel: string | null; note: string | null;
}
export interface Approval { workItemId: string; issueKey: string; gate: Gate; prReviewAvailable?: boolean; prReviewDetail?: string; trackerCommand?: string | null }
export async function approvals(history = false): Promise<Approval[]> {
  const response = await apiFetch(`/api/approvals?history=${history}`);
  if (!response.ok) throw new Error(`${response.status}: ${await response.text()}`);
  return response.json();
}
export async function stopRefusal(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  return resolveRefusal('stop', gate, idempotencyKey, note);
}

export async function retryRefusal(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  return resolveRefusal('retry', gate, idempotencyKey, note);
}

export async function deliverRefusal(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  return resolveRefusal('deliver', gate, idempotencyKey, note);
}

async function resolveRefusal(action: 'retry' | 'deliver' | 'stop', gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  if (!gate.refusal) throw new Error('The refusal is no longer open.');
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/${action}-refusal`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, generation: gate.generation, attemptId: gate.refusal.attemptId, idempotencyKey, note }),
  });
  if (response.status === 409) {
    const refusal = await response.json().catch(() => null) as { reason?: string } | null;
    if (action === 'deliver' && refusal?.reason === 'step_checkpoint_lost')
      throw new Error('The bundle containing the accepted changes is unavailable.');
    if (action === 'deliver' && refusal?.reason === 'no_accepted_changes')
      throw new Error('No accepted step has made changes.');
    throw new Error('The decision changed. Refresh the work item before deciding again.');
  }
  if (!response.ok) throw new Error(`${response.status}: ${await response.text()}`);
}

export async function answer(gate: Gate, idempotencyKey: string, approve: boolean, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/answer`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, approve, note }) });
  if (!response.ok) {
    const detail = await response.text();
    // A superseded plan decision names the ticket that moved, which is what the approver re-reads.
    let refusal: { reason?: string; detail?: string } = {};
    try { refusal = JSON.parse(detail) as typeof refusal; } catch { /* not a refusal this API shaped */ }
    if (response.status === 409 && refusal.detail) throw new Error(`The decision changed. ${workRefusal(refusal.reason ?? '', refusal.detail)}`);
    if (response.status === 409) throw new Error(`The decision changed or expired. Refresh approvals before deciding again. ${detail}`);
    if (response.status === 503) throw new Error(`Current policy could not be confirmed. No approval was recorded; retry when the source is available. ${detail}`);
    throw new Error(`${response.status}: ${detail}`);
  }
}

/**
 * Accept unverified: the checks of this build did not run, and the operator lets it go on as it is. Only the dashboard
 * can do it, and only with a note; a refusal names its reason.
 */
export async function acceptUnverified(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/accept-unverified`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, note }) });
  if (response.ok) return;
  const detail = await response.text();
  let refusal: { reason?: string } = {};
  try { refusal = JSON.parse(detail) as typeof refusal; } catch { /* not a refusal this API shaped */ }
  throw new Error(refusal.reason ? workRefusal(refusal.reason, null) : `${response.status}: ${detail}`);
}

/**
 * Revise with a note (M4 slice 3): a specification or plan result gate goes back to its run with the note. Only the
 * dashboard can ask for it; a refusal names its reason, such as the three revisions being used.
 */
export async function revise(gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/revise`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, idempotencyKey, note }) });
  if (response.ok) return;
  const detail = await response.text();
  let refusal: { reason?: string } = {};
  try { refusal = JSON.parse(detail) as typeof refusal; } catch { /* not a refusal this API shaped */ }
  throw new Error(refusal.reason ? workRefusal(refusal.reason, null) : `${response.status}: ${detail}`);
}
