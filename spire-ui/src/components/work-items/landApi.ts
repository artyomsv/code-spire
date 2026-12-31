import { apiFetch } from '../../auth';
import type { WorkItemOutcome } from '../../api';
import type { WorkItemSummary } from './workItemTypes';
import { workReason } from './workReasons';

/**
 * Land commands are audited, so each carries a note,
 * and a refusal such as "the pull request moved" is said in words.
 */
async function landCommand(item: WorkItemSummary, action: 'retry-land' | 'recover-land' | 'stop-land', note: string): Promise<WorkItemOutcome> {
  const response = await apiFetch(`/api/work-items/${encodeURIComponent(item.id)}/${action}`, { method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedRevision: item.revision, note }) });
  if (!response.ok) {
    const body = await response.text();
    let reason: string | undefined;
    try { reason = (JSON.parse(body) as { reason?: string }).reason; } catch { /* not a refusal the API shaped */ }
    throw new Error(reason ? workReason(reason) : `${response.status}: ${body}`);
  }
  return response.json();
}

/** A fresh land gate on the head that was verified and reviewed; refused when the pull request moved since. */
export async function retryLand(item: WorkItemSummary, note: string): Promise<WorkItemOutcome> {
  return landCommand(item, 'retry-land', note);
}

/** Recheck a historical stop without approving or restarting the work. */
export async function recoverLand(item: WorkItemSummary, note: string): Promise<WorkItemOutcome> {
  return landCommand(item, 'recover-land', note);
}

/** Stops work locally without closing a pull request or recalling a sent merge. */
export async function stopLand(item: WorkItemSummary, note: string): Promise<WorkItemOutcome> {
  return landCommand(item, 'stop-land', note);
}
