import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import type { WorkItemSummary } from '../../api';
import * as approvalsApi from './approvalsApi';
import * as sourcesApi from './workSourcesApi';
import WorkItems from './WorkItems';
import { queryWrapper } from '../../test/queryWrapper';
import { item, detail, showDetail } from './workItemTestFixture';

function source(id: string, enabled = true): sourcesApi.WorkSource {
  return { id, name: `${id} name`, type: 'GITHUB', origin: 'https://github.example.test', projectId: 'TEST-project', scope: 'TEST-owner/TEST-repo',
    repositoryId: 'TEST-repository', accountId: 'TEST-account', enabled, configuredEnabled: enabled, version: { source: 1, account: 1, repository: 1 },
    cursor: null, health: 'healthy', allowedPeople: [], repository: { workspace: 'TEST-owner', slug: 'TEST-repo' } };
}
async function showAsAdmin() {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText(/when you press Refresh/);
  await screen.findByText('TEST-0');
}

// A source is re-read every 5 minutes; without a requested scan a new ticket waits that long.
it('requests a scan of each enabled source and re-reads the list when refreshed', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a'), source('TEST-source-off', false), source('TEST-source-b')]);
  vi.spyOn(sourcesApi, 'rescanWorkSource').mockResolvedValue(undefined);
  await showAsAdmin();
  fireEvent.click(screen.getByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledTimes(2);
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-a');
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-b');
  expect(screen.getByRole('status')).toHaveTextContent('Tracker scan requested.');
});

it('re-reads the list and says so when a scan request fails', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a'), source('TEST-source-b')]);
  vi.spyOn(sourcesApi, 'rescanWorkSource').mockImplementation(async id => { if (id === 'TEST-source-a') throw new Error('TEST-scan refused'); });
  await showAsAdmin();
  fireEvent.click(screen.getByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.rescanWorkSource).toHaveBeenCalledWith('TEST-source-b');
  expect(await screen.findByRole('status')).toHaveTextContent('Could not request a tracker scan of TEST-source-a name.');
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
});

// A viewer may not request a scan, so Refresh re-reads the list without asking for one.
it('only re-reads the list for a viewer', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(sourcesApi, 'fetchWorkSources').mockResolvedValue([source('TEST-source-a')]);
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenCalledTimes(2));
  expect(sourcesApi.fetchWorkSources).not.toHaveBeenCalled();
});

// A read with no visible progress reads as a dead button; the label carries the state.
it('says it is refreshing while the list reloads', async () => {
  let release!: (page: { items: WorkItemSummary[]; total: number; offset: number; limit: number }) => void;
  vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce({ items: [item()], total: 1, offset: 0, limit: 50 })
    .mockReturnValueOnce(new Promise(resolve => { release = resolve; }));
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  expect(await screen.findByRole('button', { name: 'Refreshing…' })).toBeDisabled();
  // The rows stay while the list re-reads; blanking them would lose the place of the reader.
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(document.querySelector('[aria-busy="true"]')).not.toBeNull();
  await act(async () => release({ items: [item()], total: 1, offset: 0, limit: 50 }));
  expect(await screen.findByRole('button', { name: 'Refresh work items' })).toBeEnabled();
});

// The ticket key is a bare number on GitHub. The title says what the work is.
it('heads the detail with the ticket title and keeps the key beside it', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-headline', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();
  expect(await screen.findByRole('heading', { level: 2, name: 'TEST-headline' })).toBeInTheDocument();
  expect(screen.getByText((_text, node) => node?.textContent === 'TEST-0 · TEST-owner/TEST-repo')).toBeTruthy();
});

// The tracker read fails on its own, and the item must stay readable when it does.
it('heads the detail with the key while the tracker read is unavailable', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockRejectedValue(new Error('TEST-forge read failed'));
  showDetail();
  expect(await screen.findByRole('heading', { level: 2, name: 'TEST-0' })).toBeInTheDocument();
});

// A label carries a stable provider id. Shown alone it reads as "actor 900123", which names nobody.
it('shows who applied a label by the handle the tracker knows', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(),
    people: [{ providerUserId: '900123', handle: 'TEST-person', displayName: 'TEST Person' }] });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();
  expect(await screen.findByText(/added by @TEST-person/)).toHaveTextContent('900123');
});

it('says the applier is unknown rather than showing a bare id as a name', async () => {
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...detail(), people: [] });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  showDetail();
  expect(await screen.findByText(/added by an unknown person/)).toBeInTheDocument();
});

// A recheck stopped by a moved ticket said only "artifacts changed"; the operator had to guess which.
it('names the rule that stopped a recheck and keeps it after the page re-reads', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  vi.spyOn(api, 'resumeWorkItem').mockResolvedValue({ reason: 'artifacts_changed', detail: 'plan_changed' });
  showDetail();
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  expect(await screen.findByText('The plan ticket changed after it was checked. Check the references again.')).toBeInTheDocument();
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  expect(screen.getByText('The plan ticket changed after it was checked. Check the references again.')).toBeInTheDocument();
});

it('adds no notice when a recheck names no rule', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  vi.spyOn(api, 'resumeWorkItem').mockResolvedValue({ reason: 'phase_started' });
  showDetail();
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(2));
  expect(screen.queryByText(/changed after it was checked/)).toBeNull();
});

// The band says how many items wait on a person across every page, and takes the reader to them.
it('counts the items that need a person and shows them on request', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 4, offset: 0, limit: 50, counts: { waiting_approval: 1, awaiting_input: 2, active: 1 } });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByRole('region', { name: 'Needs you' })).toHaveTextContent('3 items need you');
  expect(screen.getByRole('button', { name: /^Needs you/ })).toHaveTextContent('3');
  expect(screen.getByRole('button', { name: /^All/ })).toHaveTextContent('4');
  fireEvent.click(screen.getByRole('button', { name: 'Show them' }));
  await waitFor(() => expect(api.getWorkItems).toHaveBeenLastCalledWith(0, 50, ['waiting_approval', 'awaiting_input', 'suspended']));
});
it('shows no band when nobody is needed', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50, counts: { active: 1 } });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
  expect(screen.queryByRole('region', { name: 'Needs you' })).toBeNull();
});
// A decision opens beside the list, from the row that needs it; approving never needs a second page.
it('opens an open decision from its row in a side panel', async () => {
  const waiting = { ...item(), workflowStatus: 'waiting_approval', phase: 'plan', gate: { id: 'TEST-gate', version: 1, state: 'OPEN' as const, phase: 'plan', generation: 1,
    itemRevision: 1, policyRevision: 1, artifact: null, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z', resolver: null, channel: null, note: null } };
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [waiting], total: 1, offset: 0, limit: 50 });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByRole('link', { name: 'Review the plan decision' })).toHaveAttribute('href', '/work-items?filter=needs-you&decide=TEST-item-0');
});
it('renders the decision panel named by the address', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([]);
  render(<MemoryRouter initialEntries={['/work-items?filter=needs-you&decide=TEST-item-0']}><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByRole('dialog', { name: 'Decision' })).toHaveTextContent('This item has no open decision.');
});
it('says the list is stale when a re-read fails, and keeps the rows', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValueOnce({ items: [item()], total: 1, offset: 0, limit: 50 }).mockRejectedValueOnce(new Error('TEST-list outage'));
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh work items' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-list outage');
  expect(screen.getByText('TEST-0')).toBeInTheDocument();
  expect(screen.getByText(/^Not updated since /)).toBeInTheDocument();
});
it('heads a row with its ticket title once the tracker answers', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item()], total: 1, offset: 0, limit: 50 });
  vi.mocked(api.getWorkItemTracker).mockResolvedValue({ title: 'TEST-row title', body: 'TEST-body', trackerStatus: 'open' });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByRole('link', { name: 'TEST-row title' })).toHaveAttribute('href', '/work-items/TEST-item-0');
  expect(screen.getByText('TEST-0 · TEST-owner/TEST-repo')).toBeInTheDocument();
});
it('says a cost is unknown rather than showing the priced part as the total', async () => {
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [{ ...item(), progress: { costMillicents: 9521, usageUnknown: true } }], total: 1, offset: 0, limit: 50 });
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByText('unknown')).toBeInTheDocument();
  expect(screen.queryByText('$0.095')).toBeNull();
});

// Review finding: a rule from an earlier recheck stayed beside later, different outcomes.
it('clears the rule notice when the page is refreshed or a later action starts', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  vi.spyOn(api, 'resumeWorkItem').mockResolvedValueOnce({ reason: 'artifacts_changed', detail: 'plan_changed' })
    .mockReturnValueOnce(new Promise(() => {}));
  showDetail();
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  const notice = 'The plan ticket changed after it was checked. Check the references again.';
  expect(await screen.findByText(notice)).toBeInTheDocument();
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  await waitFor(() => expect(screen.queryByText(notice)).toBeNull());
});
it('clears the rule notice on a manual refresh', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue(detail());
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: 'TEST-body', trackerStatus: 'open' });
  vi.spyOn(api, 'resumeWorkItem').mockResolvedValue({ reason: 'artifacts_changed', detail: 'plan_changed' });
  showDetail();
  fireEvent.click(await screen.findByRole('button', { name: 'Recheck and resume' }));
  const notice = 'The plan ticket changed after it was checked. Check the references again.';
  expect(await screen.findByText(notice)).toBeInTheDocument();
  const reads = vi.mocked(api.getWorkItem).mock.calls.length;
  fireEvent.click(await screen.findByRole('button', { name: 'Refresh workflow' }));
  // Judge the page after the re-read lands; during it the whole item is a loading line.
  await waitFor(() => expect(api.getWorkItem).toHaveBeenCalledTimes(reads + 1));
  expect(await screen.findByRole('button', { name: 'Refresh workflow' })).toBeInTheDocument();
  expect(screen.queryByText(notice)).toBeNull();
});

// Review finding: each page turn started three more title reads while the old page's kept going.
it('keeps the tracker read limit across page turns', async () => {
  vi.mocked(api.getWorkItemTracker).mockReturnValue(new Promise(() => {}));
  vi.spyOn(api, 'getWorkItems').mockImplementation(async (offset = 0) => ({
    items: Array.from({ length: 5 }, (_, index) => item(offset + index)), total: 100, offset, limit: 50 }));
  render(<MemoryRouter><WorkItems /></MemoryRouter>, { wrapper: queryWrapper() });
  await screen.findByText('TEST-0');
  await waitFor(() => expect(api.getWorkItemTracker).toHaveBeenCalledTimes(3));
  fireEvent.click(screen.getByRole('button', { name: 'Next page' }));
  await screen.findByText('TEST-50');
  await act(async () => {});
  expect(api.getWorkItemTracker).toHaveBeenCalledTimes(3);
});
// Review finding: moving the address from one decision to another kept the first decision's note and answer.
it('starts a fresh decision when the address names another item', async () => {
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-admin', roles: ['spire-admin'] });
  vi.spyOn(api, 'getWorkItems').mockResolvedValue({ items: [item(0), item(1)], total: 2, offset: 0, limit: 50 });
  vi.spyOn(api, 'getWorkItem').mockImplementation(async id => ({ ...detail(), id, issueKey: id, phase: 'plan', workflowStatus: 'waiting_approval', gate: open(id).gate }));
  const open = (id: string) => ({ workItemId: id, issueKey: id, gate: { id: `${id}-gate`, version: 1, state: 'OPEN' as const, phase: 'plan', generation: 1,
    itemRevision: 1, policyRevision: 1, artifact: null, openedAt: '2026-09-13T12:00:00Z', expiresAt: '2999-01-01T00:00:00Z', resolver: null, channel: null, note: null } });
  vi.spyOn(approvalsApi, 'approvals').mockResolvedValue([open('TEST-item-0'), open('TEST-item-1')]);
  render(<MemoryRouter initialEntries={['/work-items?decide=TEST-item-0']}><Link to="/work-items?decide=TEST-item-1">TEST-next decision</Link><Routes>
    <Route path="/work-items" element={<WorkItems />} /></Routes></MemoryRouter>, { wrapper: queryWrapper() });
  fireEvent.change(await screen.findByLabelText('Decision note', { selector: 'textarea' }), { target: { value: 'TEST-note for the first item' } });
  fireEvent.click(screen.getByRole('link', { name: 'TEST-next decision' }));
  await waitFor(() => expect(api.getWorkItem).toHaveBeenLastCalledWith('TEST-item-1'));
  expect(await screen.findByLabelText('Decision note', { selector: 'textarea' })).toHaveValue('');
});
