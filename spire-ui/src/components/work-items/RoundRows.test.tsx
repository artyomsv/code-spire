import { QueryClientProvider } from '@tanstack/react-query';
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { createQueryClient } from '../../queryClient';
import { queryWrapper } from '../../test/queryWrapper';
import ReviewFixRounds from './ReviewFixRounds';
import * as preparationApi from './workPreparationApi';
import type { ReviewFixView } from './workPreparationApi';
import type { DeliveredPush } from './workItemDetailTypes';
import type { WorkItemRun } from './workItemTypes';
import { workKeys } from './workQueries';

afterEach(cleanup);

const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
const round = (number: number, overrides: Partial<ReviewFixView> = {}): ReviewFixView => ({ id: `TEST-fix-${number}`, round: number, pullRequest: 901,
  reviewedHead: 'b'.repeat(40), fixedHead: null, state: 'done', targetKind: 'findings', reason: null, note: null,
  targets: [{ number: 1, key: 't:TEST-1', severity: 'BLOCKER', location: 'TEST-file:3', message: `TEST-target of ${number}`, threadRef: null, blocking: true }],
  left: [], stillOpen: 0, sameModel: false, createdAt: '1970-01-01T00:00:00Z', runId: `TEST-run-${number}`, runIds: [`TEST-run-${number}`], verification: null, ...overrides });
const run = (number: number): WorkItemRun => ({ runId: `TEST-run-${number}`, kind: 'BUILD', cost: { millicents: 700 }, listCost: null,
  paid: { costMillicents: 700, seatCost: { apiCalls: 1, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 } },
  startedAt: '1970-01-01T00:00:00Z', endedAt: '1970-01-01T00:12:03Z' });

const push = (number: number): DeliveredPush => ({ head: 'e'.repeat(40), runId: `TEST-run-${number}`, kind: 'REVIEW_FIX', request: `TEST-fix-${number}`, at: '1970-01-01T00:20:00Z', landFix: null });

async function show(rounds: ReviewFixView[], runs: WorkItemRun[] = [], pushes?: DeliveredPush[]) {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ inProgress: false, handedOver: false, stoppable: false, rounds });
  const costs = { runs, costMillicents: 0, seatCost: { apiCalls: 0, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 } };
  render(<MemoryRouter><ReviewFixRounds item={{ id: 'TEST-item', generation: 1, events: [requested], costs, pushes }} /></MemoryRouter>, { wrapper: queryWrapper() });
  const table = await screen.findByRole('table', { name: 'Review fix rounds' });
  document.querySelectorAll<HTMLDetailsElement>('details.fold').forEach(fold => { fold.open = true; });
  return table;
}
const numbers = () => screen.getAllByRole('button', { name: /^Round/ }).map(button => button.getAttribute('aria-label'));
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
  expect(screen.getAllByText(/^The fixer and the reviewer use the same model/)).toHaveLength(1);
  cleanup();
  await show([round(1, { sameModel: true }), round(2)]);
  expect(screen.getByText(/^In 1 of 2 rounds: The fixer and the reviewer use the same model/)).toBeInTheDocument();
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
  expect(withRun).toHaveTextContent('12 min');
  expect(withRun).toHaveTextContent('$0.007');
  expect(Array.from(without.querySelectorAll('td')).slice(4, 6).map(cell => cell.textContent)).toEqual(['—', '—']);
});

it('names the targets that the fixer left', async () => {
  const table = await show([round(1, { state: 'handed', left: [{ number: 1, reason: 'TEST-reason' }] })]);
  expect(table).toHaveTextContent('1 of 1 finding not fixed: T1');
});

it('counts the rounds and adds up their cost only when every run is known', async () => {
  await show([round(1, { state: 'ci_failed', fixedHead: 'c'.repeat(40) }), round(2, { state: 'handed' })], [run(1), run(2)], []);
  const numbers = document.querySelector('.numbers');
  expect(numbers).toHaveTextContent('2 repair rounds');
  expect(numbers).toHaveTextContent('1 ended with failed CI');
  expect(numbers).toHaveTextContent('1 handed to younothing was pushed');
  expect(numbers).toHaveTextContent('$0.01');
  cleanup();
  await show([round(1), round(2)], [run(1)]);
  expect(document.querySelector('.numbers')).not.toHaveTextContent('$');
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
  expect(cells(await show([retried], [run(1), run(2)]))).toEqual(['24 min', '$0.01', 'RunRun 2']);
  cleanup();
  expect(cells(await show([retried], [run(2)]))).toEqual(['—', '—', 'RunRun 2']);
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

it('says that nothing was pushed only when the history of the item says so', async () => {
  const handed = [round(1, { state: 'handed' })];
  await show(handed, [], [push(1)]);
  expect(document.querySelector('.numbers')).toHaveTextContent('1 handed to you');
  expect(document.querySelector('.numbers')).not.toHaveTextContent('nothing was pushed');
  cleanup();
  await show(handed);
  expect(document.querySelector('.numbers')).not.toHaveTextContent('nothing was pushed');
});

it('says that a round waits for the review once the history has its push', async () => {
  const table = await show([round(1, { state: 'fixing' })], [], [push(1)]);
  expect(table).toHaveTextContent('Pushed, waits for the review');
  expect(table).toHaveTextContent('bbbbbbb → eeeeeee');
  cleanup();
  expect(await show([round(1, { state: 'fixing' })], [], [push(2)])).toHaveTextContent('Fixing');
});

it('gives no cost when an older server names only the last run of a round', async () => {
  const table = await show([round(1, { runIds: undefined })], [run(1)]);
  expect(document.querySelector('.numbers')).not.toHaveTextContent('$');
  expect(table).not.toHaveTextContent('$');
});
