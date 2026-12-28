import { screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { FakeSocket } from '../../test/fakeSocket';
import { mockFeedAndQueue } from '../../test/workItemFeed';
import { renderWithQuery } from '../../test/queryWrapper';
import type { WorkItemRun } from './workItemTypes';
import WorkItems from './WorkItems';
import WorkItemDetail from './WorkItemDetail';

beforeEach(() => {
  mockFeedAndQueue();
  vi.spyOn(api, 'getWorkItemRepositories').mockResolvedValue([]);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue({ authEnabled: true, authenticated: true, user: 'TEST-viewer', roles: ['spire-viewer'] });
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-ticket', body: '', trackerStatus: 'closed' });
});

interface ItemOptions {
  costMillicents?: number;
  counts?: Partial<api.SeatCost>;
  usageUnknown?: boolean;
  runs?: WorkItemRun[];
}

function item({ costMillicents = 0, counts = {}, usageUnknown = false, runs = [] }: ItemOptions): api.WorkItemDetail {
  return {
    id: 'TEST-item', sourceId: 'TEST-source', repositoryId: 'TEST-repo', repository: 'TEST-owner/repo',
    issueKey: 'TEST-1', title: 'TEST-ticket', trackerUrl: 'https://example.test/1', generation: 1, phase: 'done',
    workflowStatus: 'completed', reason: 'completed', revision: 1, updatedAt: '2026-09-13T12:00:00Z',
    profile: null, ceiling: null, effectiveModes: {}, admittedModes: {}, policyReason: '',
    appliedLabels: [], ignoredLabels: [], events: [], progress: { costMillicents: 0, usageUnknown },
    costs: { runs, costMillicents, seatCost: {
      apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0, ...counts,
    } },
  };
}

function expectAmount(title: string, text: string, tone: string) {
  const amount = screen.getByTitle(title);
  expect(amount.textContent).toBe(text);
  expect(amount).toHaveClass('cost', 'cost-' + tone);
}

async function renderItem(surface: string, initial: api.WorkItemDetail, search = '') {
  let current = initial;
  const list = vi.spyOn(api, 'getWorkItems').mockImplementation(async () => ({ items: [current], total: 1, offset: 0, limit: 50 }));
  const detail = vi.spyOn(api, 'getWorkItem').mockImplementation(async () => current);
  renderWithQuery(<MemoryRouter initialEntries={['/work-items/TEST-item' + search]}>
    {surface === 'list' ? <WorkItems /> : <Routes><Route path="/work-items/:id" element={<WorkItemDetail />} /></Routes>}
  </MemoryRouter>);
  await screen.findByText('TEST-ticket');
  return { read: surface === 'list' ? list : detail, update: (next: api.WorkItemDetail) => { current = next; } };
}

describe.each(['list', 'detail'])('work item %s', surface => {
  const show = (initial: api.WorkItemDetail) => renderItem(surface, initial);
  // The page rounds to the cent, and its tooltip has the exact amount.
  const shown = (text: string) => surface === 'detail' ? text.replace(/0(\*?)$/, '$1') : text;
  const titled = (title: string, exact: string) => surface !== 'detail' ? title : title.includes('$') ? title.replace(/\$\d+\.\d{3}/, () => exact) : `${title}: ${exact}`;

  it('keeps a known seat price alongside the usage warning', async () => {
    await show(item({ counts: { seatCalls: 2, listCostMillicents: 69_000 }, usageUnknown: true }));
    expectAmount(titled('Included in subscription. API price: $0.690', '$0.69'), shown('$0.690'), 'seat');
    expect(screen.queryByText(shown('$0.000'))).toBeNull();
    expect(screen.getByTitle('A run reported usage that has no price')).toHaveTextContent('unknown');
  });

  it.each([
    [500_000, '$5.000', '$5.00', 'plain'], [500_001, '$5.000', '$5.00001', 'yellow'],
    [2_000_000, '$20.000', '$20.00', 'yellow'], [2_000_001, '$20.000', '$20.00001', 'orange'],
    [5_000_000, '$50.000', '$50.00', 'orange'], [5_000_001, '$50.000', '$50.00001', 'red'],
    [0, '$0.000', '$0.00', 'plain'],
  ] as const)('grades %i API millicents before rounding', async (amount, text, exact, tone) => {
    await show(item({ costMillicents: amount, counts: { apiCalls: 1 } }));
    expectAmount(titled('Work item API spend', exact), shown(text), tone);
    expect(document.querySelector('.cost-pair-seat')).toBeNull();
  });

  it('stacks a large blue seat price under real spend', async () => {
    await show(item({ costMillicents: 600_000, counts: { apiCalls: 1, seatCalls: 2, listCostMillicents: 6_000_000 } }));
    expectAmount(titled('Work item API spend', '$6.00'), shown('$6.000'), 'yellow');
    expectAmount(titled('Included in subscription. API price: $60.000', '$60.00'), shown('$60.000'), 'seat');
    expect(document.querySelector('.cost-pair-seat')).toHaveTextContent(shown('$60.000'));
  });

  it('explains a missing API price independently of a partial seat price', async () => {
    await show(item({ counts: { apiCalls: 2, unpricedApiCalls: 2, seatCalls: 3, unlistedSeatCalls: 1, listCostMillicents: 20_000 } }));
    expectAmount('2 call(s) could not be priced', '—', 'plain');
    expectAmount(titled('Included in subscription. API price: $0.200; 1 call(s) could not be priced, so this is partial', '$0.20'), shown('$0.200*'), 'seat');
  });

  it('keeps a partial API subtotal when the seat price is unknown', async () => {
    await show(item({ costMillicents: 700_000, counts: { apiCalls: 3, unpricedApiCalls: 1, seatCalls: 2, unlistedSeatCalls: 2 } }));
    expectAmount(titled('1 call(s) could not be priced — this total is partial', '$7.00'), shown('$7.000*'), 'yellow');
    expectAmount('Included in subscription. 2 call(s) could not be priced', '—', 'plain');
  });

  it('distinguishes no charges from a priced zero when the feed updates the cached item', async () => {
    const { read, update } = await show(item({}));
    expectAmount('No charges recorded yet', '—', 'plain');
    FakeSocket.open();
    await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
    update(item({ counts: { seatCalls: 1 } }));
    FakeSocket.push({ changed: ['TEST-item'] });
    await screen.findByText(shown('$0.000'));
    expectAmount(titled('Included in subscription. API price: $0.000', '$0.00'), shown('$0.000'), 'seat');
    expect(screen.queryByTitle('No charges recorded yet')).toBeNull();
    expect(read).toHaveBeenCalledTimes(3);
  });
});

interface ExpectedRun {
  kind: string;
  amount: string;
  tone: string;
  title: string;
}

function expectRun(id: string, { kind, amount, tone, title }: ExpectedRun) {
  const link = screen.getByRole('link', { name: id });
  expect(link).toHaveAttribute('href', '/runs/' + encodeURIComponent(id));
  const row = within(link.closest('tr')!);
  expect(row.getByText(kind)).toBeInTheDocument();
  const price = row.getByTitle(title);
  expect(price.textContent).toBe(amount);
  expect(price).toHaveClass('cost', 'cost-' + tone);
}

it('prices runs across attempts while keeping only current dispatches in the build step', async () => {
  const detail = item({ costMillicents: 2_100_000, counts: { apiCalls: 2, seatCalls: 2, listCostMillicents: 69_000 }, runs: [
    { runId: 'TEST-spec', kind: 'SPEC', cost: { millicents: 0 }, listCost: { millicents: 20_000 } },
    { runId: 'TEST-plan', kind: 'PLAN', cost: { millicents: 0 }, listCost: null },
    { runId: 'TEST-old', kind: 'BUILD', generation: 1, cost: { millicents: 2_100_000 }, listCost: null },
    { runId: 'TEST-retry', kind: 'BUILD', cost: { millicents: null }, listCost: null },
    { runId: 'TEST/build', kind: 'BUILD', cost: { millicents: 0 }, listCost: { millicents: 49_000 } },
  ] });
  detail.generation = 2;
  detail.builds = [
    { generation: 1, attemptId: 'old', runId: 'TEST-old', state: 'FAILED', reason: null },
    { generation: 2, attemptId: 'held', runId: 'TEST/build', state: 'HELD', reason: null },
    { generation: 2, attemptId: 'pending', runId: null, state: 'PENDING', reason: null },
  ];
  await renderItem('detail', detail, '?step=build');
  expectAmount('Included in subscription. API price: $0.69', '$0.69', 'seat');
  expectRun('TEST-spec', { kind: 'Specification', amount: '$0.20', tone: 'seat', title: 'Included in subscription. API price: $0.20' });
  expectRun('TEST-plan', { kind: 'Plan', amount: '$0.00', tone: 'plain', title: 'Run cost: $0.00' });
  expectRun('TEST-old', { kind: 'Build', amount: '$21.00', tone: 'orange', title: 'Run cost: $21.00' });
  expectRun('TEST-retry', { kind: 'Build', amount: '—', tone: 'plain', title: 'Cost not known' });
  expectRun('TEST/build', { kind: 'Build', amount: '$0.49', tone: 'seat', title: 'Included in subscription. API price: $0.49' });
  const links = screen.getAllByRole('table').flatMap(table => within(table).queryAllByRole('link'));
  expect(links.map(link => link.textContent)).toEqual(['TEST-retry', 'TEST/build', 'TEST-spec', 'TEST-plan', 'TEST-old']);
  // Only the build that the table cannot hold is listed beside it.
  const dispatches = within(screen.getByRole('list', { name: 'Build dispatches' })).getAllByRole('listitem');
  expect(dispatches).toHaveLength(1);
  expect(dispatches[0]).toHaveTextContent(/^Build dispatch pending · PENDING$/);
});

it('refreshes an unlisted build and its item subtotal together on a work-item notice', async () => {
  function snapshot(price: number | null) {
    return item({ counts: { seatCalls: 2, unlistedSeatCalls: price === null ? 1 : 0, listCostMillicents: 20_000 + (price ?? 0) }, runs: [
      { runId: 'TEST-spec', kind: 'SPEC', cost: { millicents: 0 }, listCost: { millicents: 20_000 } },
      { runId: 'TEST-build', kind: 'BUILD', cost: { millicents: 0 }, listCost: { millicents: price } },
    ] });
  }
  const { read, update } = await renderItem('detail', snapshot(null), '?step=build');
  expectRun('TEST-build', { kind: 'Build', amount: '—', tone: 'plain', title: 'Included in subscription. API price not known' });
  expectAmount('Included in subscription. API price: $0.20; 1 call(s) could not be priced, so this is partial', '$0.20*', 'seat');
  FakeSocket.open();
  await waitFor(() => expect(read).toHaveBeenCalledTimes(2));
  update(snapshot(49_000));
  FakeSocket.push({ changed: ['TEST-item'] });
  await screen.findByText('$0.69');
  expectAmount('Included in subscription. API price: $0.69', '$0.69', 'seat');
  expectRun('TEST-build', { kind: 'Build', amount: '$0.49', tone: 'seat', title: 'Included in subscription. API price: $0.49' });
  expect(read).toHaveBeenCalledTimes(3);
});
