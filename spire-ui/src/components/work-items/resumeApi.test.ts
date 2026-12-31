import { afterEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import type { WorkItemSummary } from './workItemTypes';
import { workReason } from './workReasons';
import { resumePreview, resumeSuspended, resumeWorkItem } from './resumeApi';

afterEach(() => { vi.restoreAllMocks(); });
const item = { id: 'TEST-item', revision: 12 } as WorkItemSummary;

it('keeps other readmission errors available to the shared API handler', async () => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response('TEST-policy changed', { status: 409 }));
  await expect(resumeWorkItem(item, true, undefined, true))
    .rejects.toThrow('TEST-policy changed');
});

it.each(['review_fix_already_made', 'review_fix_item_limit_reached'])('explains %s on ordinary Recheck', async reason => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response(JSON.stringify({ reason }), { status: 409 }));
  await expect(resumeWorkItem(item, false)).rejects.toMatchObject({ message: workReason(reason) });
});

it.each([
  '{"reason":"unknown_refusal"}', '{"reason":"key_budget_reached:TEST-private"}', '{"detail":"TEST-private"}',
  '{"reason":null}', '{"reason":42}', '{"reason":["review_fix_already_made"]}', 'null', '[]',
  '"review_fix_already_made"', '{"reason":', 'TEST-private', '<html>TEST-private</html>', '',
])('keeps invalid or unknown Recheck response %j out of the message', async body => {
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response(body, { status: 502 }));
  await expect(resumeWorkItem(item, false)).rejects.toMatchObject({ message: 'Could not recheck this item (HTTP 502).' });
});

it('returns the successful Recheck outcome unchanged', async () => {
  const outcome = { reason: 'phase_started' };
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response(JSON.stringify(outcome)));
  await expect(resumeWorkItem(item, false)).resolves.toEqual(outcome);
});

it('keeps the open-ticket explanation on readmission', async () => {
  const reason = 'readmission_requires_open_ticket';
  vi.spyOn(auth, 'apiFetch').mockResolvedValueOnce(new Response(JSON.stringify({ reason }), { status: 409 }));
  await expect(resumeWorkItem(item, true)).rejects.toThrow(workReason(reason));
});

it('keeps shared refusal wording for previews and suspended resume', async () => {
  const reason = 'competing_fix';
  vi.spyOn(auth, 'apiFetch').mockImplementation(async () => new Response(JSON.stringify({ reason }), { status: 409 }));
  await expect(resumePreview(item.id)).rejects.toThrow(workReason(reason));
  await expect(resumeSuspended(item.id, {
    expectedRevision: item.revision, binding: 'TEST-binding', choice: 'CONTINUE', note: 'TEST-note',
  })).rejects.toThrow(workReason(reason));
});
