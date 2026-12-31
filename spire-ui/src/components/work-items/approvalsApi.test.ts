import { beforeEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { decisionConflicts } from '../../test/decisionConflicts';
import { acceptUnverified, answer, approvals, DecisionConflict, refreshLand, revise, type Gate } from './approvalsApi';
const gate = { id: 'TEST-gate', version: 11 } as Gate;
beforeEach(() => { vi.spyOn(auth, 'apiFetch').mockResolvedValue(new Response('{}')); });
it('sends the expected version and stable answer key', async () => {
  await answer(gate, 'TEST-key', false, 'TEST-note');
  expect(JSON.parse(String(vi.mocked(auth.apiFetch).mock.calls[0][1]?.body))).toEqual({ expectedVersion: 11, idempotencyKey: 'TEST-key', approve: false, note: 'TEST-note' });
});
it('explains a conflicting or expired answer', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(new Response('TEST-conflict', { status: 409 }));
  await expect(answer(gate, 'TEST-key', true, '')).rejects.toThrow('The decision changed or expired. Refresh approvals before deciding again.');
});
it('explains unavailable current policy without claiming an approval', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(new Response('TEST-outage', { status: 503 }));
  await expect(answer(gate, 'TEST-key', true, '')).rejects.toThrow('No approval was recorded; retry when the source is available.');
});

it.each(decisionConflicts)('explains %s without detail on every answer endpoint', async (reason, words) => {
  vi.mocked(auth.apiFetch).mockImplementation(async () => Response.json({ reason }, { status: 409 }));
  await expect(answer(gate, 'TEST-key', false, '')).rejects.toThrow(words);
  await expect(acceptUnverified(gate, 'TEST-key', 'TEST-note')).rejects.toThrow(words);
  await expect(revise(gate, 'TEST-key', 'TEST-note')).rejects.toThrow(words);
});

// A refused Revise is a conflict like any other answer, so the panel re-reads the item and its decisions.
it('reports a refused Revise as a decision conflict', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json({ reason: 'gate_changed' }, { status: 409 }));
  await expect(revise(gate, 'TEST-key', 'TEST-note')).rejects.toBeInstanceOf(DecisionConflict);
});

it('says that Retry build waits for the build store and that the decision is still open', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json({ reason: 'build_store_silent' }, { status: 503 }));
  const refused = answer(gate, 'TEST-key', true, '');
  await expect(refused).rejects.toThrow(/build store .* gives no answer\. This decision stays open.*No answer was recorded/);
  await expect(refused).rejects.not.toBeInstanceOf(DecisionConflict);
});

it('asks for one item\'s decisions by its id', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json([]));
  await approvals(false, 'TEST-item/1');
  expect(vi.mocked(auth.apiFetch).mock.calls[0][0]).toBe('/api/approvals?history=false&item=TEST-item%2F1');
});

it.each([
  [409, { reason: 'artifacts_changed_requires_new_decision', detail: 'plan_changed' }, 'The plan ticket changed'],
  [409, { reason: 'gate_expired' }, 'decision expired'],
  [409, { reason: 'TEST-unknown' }, 'decision changed or expired'],
  [409, null, 'decision changed or expired'],
  [409, { reason: 'accept_requires_unverified_result' }, 'A failed check cannot'],
  [503, { reason: 'authority_changed_during_read' }, 'Settings changed'],
  [503, { reason: 'TEST-unknown' }, 'No approval was recorded'],
] as const)('handles HTTP %s with %j on acceptance', async (status, body, words) => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json(body, { status }));
  await expect(acceptUnverified(gate, 'TEST-key', 'TEST-note')).rejects.toThrow(words);
});

it('requests land replacement without sending approval even if the warning is obsolete', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValue(Response.json({ reason: 'land_refresh_unavailable' }, { status: 409 }));
  await expect(refreshLand(gate, 'TEST-key', 'TEST-note')).rejects.toThrow(/Nothing was approved/);
  const [path, request] = vi.mocked(auth.apiFetch).mock.calls[0];
  expect(path).toBe('/api/approvals/TEST-gate/refresh-land');
  expect(JSON.parse(String(request?.body))).toEqual({ expectedVersion: 11, idempotencyKey: 'TEST-key', note: 'TEST-note' });
});

it('keeps a failed refresh open with the artifact detail while a conflicting approval supersedes', async () => {
  const body = { reason: 'artifacts_changed_requires_new_decision', detail: 'specification_changed' };
  vi.mocked(auth.apiFetch).mockImplementation(async () => Response.json(body, { status: 409 }));
  await expect(refreshLand(gate, 'TEST-refresh', '')).rejects.toMatchObject({
    superseded: false, message: expect.stringMatching(/specification ticket changed.*still open/),
  });
  await expect(answer(gate, 'TEST-answer', true, '')).rejects.toMatchObject({ superseded: true });
});
