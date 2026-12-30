import { beforeEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { resumeWorkItem, getWorkItems, type WorkItemSummary } from '../../api';
beforeEach(() => { vi.spyOn(auth, 'apiFetch').mockResolvedValue(new Response('{}')); });
it('binds resume to the displayed revision and explicit readmission choice', async () => {
  await resumeWorkItem({ id: 'TEST-item', revision: 11 } as WorkItemSummary, true);
  expect(JSON.parse(String(vi.mocked(auth.apiFetch).mock.calls[0][1]?.body))).toEqual({ expectedRevision: 11, readmit: true });
});
it('explains why a closed ticket cannot be re-admitted', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValueOnce(Response.json({ reason: 'readmission_requires_open_ticket' }, { status: 409 }));
  await expect(resumeWorkItem({ id: 'TEST-item', revision: 12 } as WorkItemSummary, true))
    .rejects.toThrow('The tracker must confirm that the ticket is open before you can re-admit it.');
});
it('keeps other readmission errors available to the shared API handler', async () => {
  vi.mocked(auth.apiFetch).mockResolvedValueOnce(new Response('TEST-policy changed', { status: 409 }));
  await expect(resumeWorkItem({ id: 'TEST-item', revision: 12 } as WorkItemSummary, true, undefined, true))
    .rejects.toThrow('TEST-policy changed');
});
it('passes the workflow filter to the server that calculates page totals', async () => {
  await getWorkItems({ offset: 50, limit: 25, statuses: ['waiting_approval'] });
  expect(auth.apiFetch).toHaveBeenCalledWith('/api/work-items?offset=50&limit=25&status=waiting_approval');
});
// "Needs you" is several statuses; the server must receive all of them, not the first.
it('sends every status of a grouped filter in one request', async () => {
  await getWorkItems({ statuses: ['waiting_approval', 'awaiting_input', 'suspended'] });
  expect(auth.apiFetch).toHaveBeenCalledWith('/api/work-items?offset=0&limit=50&status=waiting_approval%2Cawaiting_input%2Csuspended');
});
it('omits status for All so the server excludes ineligible items', async () => {
  await getWorkItems({ repo: '' });
  expect(auth.apiFetch).toHaveBeenCalledWith('/api/work-items?offset=0&limit=50');
});
it('sends a search in the body, with the filter and the repository, so its words are in no address', async () => {
  await getWorkItems({ statuses: ['active', 'preparing'], repo: 'TEST-a', q: '50% & more' });
  const [address, request] = vi.mocked(auth.apiFetch).mock.calls[0];
  expect(address).toBe('/api/work-items/search');
  expect(request).toMatchObject({ method: 'POST', headers: { 'Content-Type': 'application/json' } });
  expect(JSON.parse(String(request?.body))).toEqual({ offset: '0', limit: '50', status: 'active,preparing', repo: 'TEST-a', q: '50% & more' });
});
it('encodes the repository as a single parameter alongside the status', async () => {
  await getWorkItems({ statuses: ['active'], repo: 'TEST-a&b+c' });
  expect(auth.apiFetch).toHaveBeenCalledWith('/api/work-items?offset=0&limit=50&status=active&repo=TEST-a%26b%2Bc');
});
