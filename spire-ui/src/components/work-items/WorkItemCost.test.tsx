import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { renderWithQuery } from '../../test/queryWrapper';
import WorkItems from './WorkItems';
import WorkItemDetail from './WorkItemDetail';

beforeEach(() => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-ticket', body: '', trackerStatus: 'closed' });
});

function item(costMillicents: number, counts: Partial<api.SeatCost>, usageUnknown = false): api.WorkItemDetail {
  return {
    id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repo', repository: 'TEST-owner/repo',
    issueKey: 'TEST-1', trackerUrl: 'https://example.test/1', generation: 1, phase: 'done',
    workflowStatus: 'completed', reason: 'completed', revision: 1, updatedAt: '2026-09-13T12:00:00Z',
    profile: null, ceiling: null, effectiveModes: {}, admittedModes: {}, policyReason: '',
    appliedLabels: [], ignoredLabels: [], events: [], progress: { costMillicents: 0, usageUnknown },
    costs: { costMillicents, seatCost: {
      apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0, ...counts,
    } },
  };
}

function expectAmount(title: string, text: string, tone: string) {
  const amount = screen.getByTitle(title);
  expect(amount.textContent).toBe(text);
  expect(amount).toHaveClass('cost', 'cost-' + tone);
}

describe.each(['list', 'detail'])('work item %s', surface => {
  async function show(initial: api.WorkItemDetail) {
    let current = initial;
    const list = vi.spyOn(api, 'getWorkItems').mockImplementation(async () => ({ items: [current], total: 1, offset: 0, limit: 50 }));
    const detail = vi.spyOn(api, 'getWorkItem').mockImplementation(async () => current);
    renderWithQuery(<MemoryRouter initialEntries={['/work-items/TEST-item']}>
      {surface === 'list' ? <WorkItems /> : <Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes>}
    </MemoryRouter>);
    await screen.findByText('TEST-ticket');
    return { read: surface === 'list' ? list : detail, update: (next: api.WorkItemDetail) => { current = next; } };
  }

  it('keeps a known seat price alongside the usage warning', async () => {
    await show(item(0, { seatCalls: 2, listCostMillicents: 69_000 }, true));
    expectAmount('Included in subscription. API price: $0.690', '$0.690', 'seat');
    expect(screen.queryByText('$0.000')).toBeNull();
    expect(screen.getByTitle('A run reported usage that has no price')).toHaveTextContent('unknown');
  });

  it.each([
    [500_000, '$5.000', 'plain'], [500_001, '$5.000', 'yellow'],
    [2_000_000, '$20.000', 'yellow'], [2_000_001, '$20.000', 'orange'],
    [5_000_000, '$50.000', 'orange'], [5_000_001, '$50.000', 'red'],
    [0, '$0.000', 'plain'],
  ] as const)('grades %i API millicents before rounding', async (amount, text, tone) => {
    await show(item(amount, { apiCalls: 1 }));
    expectAmount('Work item API spend', text, tone);
    expect(document.querySelector('.cost-pair-seat')).toBeNull();
  });

  it('stacks a large blue seat price under real spend', async () => {
    await show(item(600_000, { apiCalls: 1, seatCalls: 2, listCostMillicents: 6_000_000 }));
    expectAmount('Work item API spend', '$6.000', 'yellow');
    expectAmount('Included in subscription. API price: $60.000', '$60.000', 'seat');
    expect(document.querySelector('.cost-pair-seat')).toHaveTextContent('$60.000');
  });

  it('explains a missing API price independently of a partial seat price', async () => {
    await show(item(0, { apiCalls: 2, unpricedApiCalls: 2, seatCalls: 3, unlistedSeatCalls: 1, listCostMillicents: 20_000 }));
    expectAmount('2 call(s) could not be priced', '—', 'plain');
    expectAmount('Included in subscription. API price: $0.200; 1 call(s) could not be priced, so this is partial', '$0.200*', 'seat');
  });

  it('keeps a partial API subtotal when the seat price is unknown', async () => {
    await show(item(700_000, { apiCalls: 3, unpricedApiCalls: 1, seatCalls: 2, unlistedSeatCalls: 2 }));
    expectAmount('1 call(s) could not be priced — this total is partial', '$7.000*', 'yellow');
    expectAmount('Included in subscription. 2 call(s) could not be priced', '—', 'plain');
  });

  it('distinguishes no charges from a priced zero when the feed updates the cached item', async () => {
    const { read, update } = await show(item(0, {}));
    expectAmount('No charges recorded yet', '—', 'plain');
    FakeSocket.open();
    await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
    update(item(0, { seatCalls: 1 }));
    FakeSocket.push({ changed: ['TEST-item'] });
    await screen.findByText('$0.000');
    expectAmount('Included in subscription. API price: $0.000', '$0.000', 'seat');
    expect(screen.queryByTitle('No charges recorded yet')).toBeNull();
    expect(read).toHaveBeenCalledTimes(3);
  });
});
