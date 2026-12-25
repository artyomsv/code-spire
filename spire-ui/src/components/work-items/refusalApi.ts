import { apiFetch } from '../../auth';
import { checkAnswer, type Gate } from './approvalsApi';
import { protectedPathRefusal } from './workReasons';

/** The answers to a protected-path refusal (artyomsv/code-spire#629). Each is bound to the refused attempt. */
export type RefusalAction = 'retry' | 'deliver' | 'stop';

/** What the work item API says about an open refusal: the accepted steps, the runs left, and why an answer is unavailable. */
export interface RefusalDecision {
  totalSteps: number;
  acceptedSteps: number[];
  remainingBuildRuns: number;
  actions: string[];
  retryUnavailableReason?: string | null;
  deliveryUnavailableReason?: string | null;
}

/**
 * Sends one answer. A refusal is explained in the server's own reason (a lost checkpoint, no accepted change), and
 * only a decision that changed asks for a refresh.
 */
export async function resolveRefusal(action: RefusalAction, gate: Gate, idempotencyKey: string, note: string): Promise<void> {
  if (!gate.refusal) throw new Error('The refusal is no longer open.');
  const response = await apiFetch(`/api/approvals/${encodeURIComponent(gate.id)}/${action}-refusal`, {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ expectedVersion: gate.version, generation: gate.generation, attemptId: gate.refusal.attemptId, idempotencyKey, note }),
  });
  return checkAnswer(response, protectedPathRefusal);
}
