import { beforeEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import type { Gate } from './approvalsApi';
import { resolveRefusal } from './refusalApi';

const gate = { id: 'TEST-gate', version: 3, generation: 2, refusal: { attemptId: 'TEST-attempt', runId: 'TEST-run', step: 2, blocked: [] } } as unknown as Gate;
beforeEach(() => { vi.spyOn(auth, 'apiFetch').mockResolvedValue(new Response('{}')); });

it('binds the answer to the refused attempt', async () => {
  await resolveRefusal('deliver', gate, 'TEST-key', 'TEST-note');
  const [url, init] = vi.mocked(auth.apiFetch).mock.calls[0];
  expect(url).toBe('/api/approvals/TEST-gate/deliver-refusal');
  expect(JSON.parse(String(init?.body))).toEqual({ expectedVersion: 3, generation: 2, attemptId: 'TEST-attempt', idempotencyKey: 'TEST-key', note: 'TEST-note' });
});

// A Retry refused because the checkpoint is gone says so; it does not ask for a refresh of a current decision.
it.each([
  ['retry', 'step_checkpoint_lost', "This step's commits are gone"],
  ['retry', 'retry_exclusions_too_long', 'The blocked paths exceed the space available'],
  ['deliver', 'no_accepted_changes', 'No accepted step has made changes'],
  ['retry', 'retry_runs_short', 'one build run for each step that is left'],
  ['deliver', 'policy_cap_reached', 'A limit of this item is used up.'],
] as const)('explains a refused %s by the reason %s', async (action, reason, words) => {
  vi.mocked(auth.apiFetch).mockImplementation(async () => Response.json({ reason }, { status: 409 }));
  const refused = resolveRefusal(action, gate, 'TEST-key', '');
  await expect(refused).rejects.toThrow(words);
  await expect(resolveRefusal(action, gate, 'TEST-key', '')).rejects.not.toThrow('Refresh');
});

it('asks for a refresh only when the decision changed', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json({ reason: 'TEST-unknown' }, { status: 409 }));
  await expect(resolveRefusal('stop', gate, 'TEST-key', '')).rejects.toThrow('Refresh approvals before deciding again.');
});
