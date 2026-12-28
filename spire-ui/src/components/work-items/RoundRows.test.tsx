import { QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { createQueryClient } from '../../queryClient';
import { queryWrapper } from '../../test/queryWrapper';
import ReviewFixRounds from './ReviewFixRounds';
import * as preparationApi from './workPreparationApi';
import type { ReviewFixView } from './workPreparationApi';
import type { WorkItemRun } from './workItemTypes';
import { workKeys } from './workQueries';

afterEach(cleanup);

const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
const round = (number: number, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-fix-${number}`, round: number, pullRequest: 901,
  reviewedHead: 'b'.repeat(40), fixedHead: null, state: 'done', targetKind: 'findings', reason: null, note: null,
  targets: [{ number: 1, key: 't:TEST-1', severity: 'BLOCKER', location: 'TEST-file:3', message: `TEST-target of ${number}`, threadRef: null, blocking: true }],
  left: [], stillOpen: 0, sameModel: false, createdAt: '1970-01-01T00:00:00Z', runId: `TEST-run-${number}`, verification: null, ...overrides });
const run = (number: number): WorkItemRun => ({ runId: `TEST-run-${number}`, kind: 'BUILD', cost: { millicents: 700 }, listCost: null,
  paid: { costMillicents: 700, seatCost: { apiCalls: 1, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 } },
  startedAt: '1970-01-01T00:00:00Z', endedAt: '1970-01-01T00:12:03Z' });

async function show(rounds: ReviewFixView[], runs: WorkItemRun[] = []) {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, rounds });
  const costs = { runs, costMillicents: 0, seatCost: { apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 } };
  render(<MemoryRouter><ReviewFixRounds item={{ id: 'TEST-item', generation: 1, events: [requested], costs }} /></MemoryRouter>, { wrapper: queryWrapper() });
  return screen.findByRole('table', { name: 'Review fix rounds' });
}
const numbers = () => screen.getAllByRole('button', { name: /^Round/ }).map(button => button.textContent?.trim());
const seventeen = Array.from({ length: 17 }, (_, index) => round(index + 1, { sameModel: true }));

it('shows the newest six rounds, then all of them', async () => {
  await show(seventeen);
  expect(numbers()).toEqual(['Round 17', 'Round 16', 'Round 15', 'Round 14', 'Round 13', 'Round 12']);
  fireEvent.click(screen.getByRole('button', { name: 'Show 11 earlier rounds' }));
  expect(numbers()).toHaveLength(17);
  expect(screen.queryByRole('button', { name: /earlier/ })).toBeNull();
});

it('says once that the fix and the review use the same model, and in how many rounds', async () => {
  await show(seventeen);
  expect(screen.getAllByText(/^The fix and the review use the same model/)).toHaveLength(1);
  cleanup();
  await show([round(1, { sameModel: true }), round(2)]);
  expect(screen.getByText(/^In 1 of 2 rounds: The fix and the review use the same model/)).toBeInTheDocument();
});

it('opens a round to its targets', async () => {
  const table = await show([round(1)]);
  expect(screen.getByText(/TEST-target of 1/)).not.toBeVisible();
  const button = within(table).getByRole('button', { name: 'Round 1' });
  expect(button).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(button);
  expect(button).toHaveAttribute('aria-expanded', 'true');
  expect(screen.getByText(/TEST-target of 1/)).toBeVisible();
  expect(document.getElementById(button.getAttribute('aria-controls')!)).toHaveTextContent('TEST-target of 1');
});

it('takes the time and the cost of a round from its run, and says nothing without one', async () => {
  const table = await show([round(1), round(2)], [run(1)]);
  const [without, , withRun] = Array.from(table.querySelectorAll('tbody tr'));
  expect(withRun).toHaveTextContent('12m 3s');
  expect(withRun).toHaveTextContent('$0.007');
  expect(Array.from(without.querySelectorAll('td')).slice(4, 6).map(cell => cell.textContent)).toEqual(['—', '—']);
});

it('keeps the table and the open round when a later read fails', async () => {
  const read = vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, rounds: [round(1)] });
  const client = createQueryClient();
  render(<QueryClientProvider client={client}><MemoryRouter>
    <ReviewFixRounds item={{ id: 'TEST-item', generation: 1, events: [requested] }} /></MemoryRouter></QueryClientProvider>);
  fireEvent.click(await screen.findByRole('button', { name: 'Round 1' }));
  read.mockRejectedValue(new Error('TEST-failed read'));
  await act(async () => { await client.invalidateQueries({ queryKey: workKeys.reviewFixesOf('TEST-item', 1) }); });
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-failed read');
  expect(screen.getByRole('button', { name: 'Round 1' })).toHaveAttribute('aria-expanded', 'true');
});

it('adds up the runs of a retried round, and gives no sum while one of them is not known', async () => {
  const retried = round(1, { runIds: ['TEST-run-1', 'TEST-run-2'], runId: 'TEST-run-2' });
  const cells = (table: HTMLElement) => Array.from(within(table).getByRole('button', { name: 'Round 1' }).closest('tr')!.cells).slice(5).map(cell => cell.textContent);
  expect(cells(await show([retried], [run(1), run(2)]))).toEqual(['24m 6s', '$0.014', 'TEST-run-1TEST-run-2']);
  cleanup();
  expect(cells(await show([retried], [run(2)]))).toEqual(['—', '—', 'TEST-run-1TEST-run-2']);
});

it('keeps an open round in the table when a new round starts', async () => {
  const read = vi.spyOn(preparationApi, 'workReviewFixes');
  const answer = (count: number) => ({ inProgress: false, handedOver: false, stoppable: false, rounds: Array.from({ length: count }, (_, index) => round(index + 1)) });
  read.mockResolvedValue(answer(6));
  const client = createQueryClient();
  render(<QueryClientProvider client={client}><MemoryRouter>
    <ReviewFixRounds item={{ id: 'TEST-item', generation: 1, events: [requested] }} /></MemoryRouter></QueryClientProvider>);
  fireEvent.click(await screen.findByRole('button', { name: 'Round 1' }));
  read.mockResolvedValue(answer(7));
  await act(async () => { await client.invalidateQueries({ queryKey: workKeys.reviewFixes('TEST-item') }); });
  expect(await screen.findByRole('button', { name: 'Round 7' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Round 1' })).toHaveAttribute('aria-expanded', 'true');
});

it('does not show the rounds of the attempt before, also when the new read fails', async () => {
  const read = vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, generation: 1, rounds: [round(1)] });
  const page = (generation: number) => <MemoryRouter><ReviewFixRounds item={{ id: 'TEST-item', generation, events: [requested, { ...requested, generation: 2 }] }} /></MemoryRouter>;
  const { rerender } = render(page(1), { wrapper: queryWrapper() });
  expect(await screen.findByRole('button', { name: 'Round 1' })).toBeInTheDocument();
  read.mockRejectedValue(new Error('TEST-failed read'));
  rerender(page(2));
  expect(await screen.findByRole('alert')).toHaveTextContent('TEST-failed read');
  expect(screen.queryByRole('button', { name: 'Round 1' })).toBeNull();
});
