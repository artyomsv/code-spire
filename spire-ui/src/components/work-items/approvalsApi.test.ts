import { beforeEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { decisionConflicts } from '../../test/decisionConflicts';
import { acceptUnverified, answer, type Gate } from './approvalsApi';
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

it.each(decisionConflicts)('explains %s without detail on both answer endpoints', async (reason, words) => {
  vi.mocked(auth.apiFetch).mockImplementation(async () => Response.json({ reason }, { status: 409 }));
  await expect(answer(gate, 'TEST-key', false, '')).rejects.toThrow(words);
  await expect(acceptUnverified(gate, 'TEST-key', 'TEST-note')).rejects.toThrow(words);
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
