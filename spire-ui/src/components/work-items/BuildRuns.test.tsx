import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it } from 'vitest';
import BuildRuns from './BuildRuns';
import { groupRuns } from './runGroups';
import type { WorkItemRun } from './workItemTypes';

afterEach(cleanup);

const run = (runId: string, overrides: Partial<WorkItemRun> = {}): WorkItemRun => ({ runId, kind: 'BUILD', cost: { millicents: 700 }, listCost: null, status: 'succeeded',
  paid: { costMillicents: 700, seatCost: { apiCalls: 1, seatCalls: 0, listCostMillicents: 0, unlistedSeatCalls: 0, unpricedApiCalls: 0 } }, generation: 1, stepIndex: 0, startedAt: '1970-01-01T00:00:00Z', endedAt: '1970-01-01T00:12:03Z', failure: null, ...overrides });
const page = (runs: WorkItemRun[]) => <MemoryRouter><BuildRuns groups={groupRuns({ runs, generation: 1, steps: [], rounds: [], repairsFrom: null })} /></MemoryRouter>;
const show = (runs: WorkItemRun[]) => render(page(runs));
const cells = (runId: string) => Array.from(screen.getByRole('link', { name: runId }).closest('tr')!.cells).map(cell => cell.textContent);

it('shows what each run was for, how it ended, how long it took and what it cost', () => {
  show([run('work:TEST-attempt:1'), run('TEST-2', { stepIndex: 1, status: 'failed', failure: 'TEST-the agent stopped [TEST]' })]);
  const [id, type, purpose, status, , time, cost] = cells('TEST-attempt:1');
  expect([id, type, purpose, status, time, cost]).toEqual(['TEST-attempt:1', 'Build step', 'Step 1', 'Passed', '12 min', '$0.007']);
  const link = screen.getByRole('link', { name: 'TEST-attempt:1' });
  expect(link).toHaveAttribute('href', '/runs/work%3ATEST-attempt%3A1');
  expect(link).toHaveAttribute('title', 'work:TEST-attempt:1');
  expect(cells('TEST-2')[3]).toBe('FailedTEST-the agent stopped [TEST]');
});

it('shows a dash for each fact that an older server does not send', () => {
  show([{ runId: 'TEST-old', kind: 'BUILD', cost: { millicents: null }, listCost: null }]);
  expect(cells('TEST-old')).toEqual(['TEST-old', 'Build', '—', '—', '—', '—', '—']);
});

it('gives no time to a run that has not ended', () => {
  show([run('TEST-running', { status: 'running', endedAt: null })]);
  expect(cells('TEST-running')[5]).toBe('—');
});

const group = (name: string) => screen.getByRole('table', { name }).closest('details')!;

it('opens the first group only, and gives each group its count and cost', () => {
  show([run('TEST-1'), run('TEST-2', { stepIndex: 1 }), run('TEST-spec', { kind: 'SPEC', stepIndex: null })]);
  expect(group('Plan steps').open).toBe(true);
  expect(group('Plan steps').querySelector('summary')).toHaveTextContent('Plan steps2 runs, all passed$0.01');
  expect(group('Specification and plan').open).toBe(false);
  expect(group('Specification and plan').querySelector('summary')).toHaveTextContent('1 run');
});

it('says that all passed only when they did', () => {
  show([run('TEST-1'), run('TEST-2', { stepIndex: 1, status: 'failed' })]);
  expect(group('Plan steps').querySelector('summary')).not.toHaveTextContent('all passed');
});

it('keeps the group that a person reads open when the first build appears above it', () => {
  const spec = run('TEST-spec', { kind: 'SPEC', stepIndex: null });
  const { rerender } = show([spec]);
  rerender(page([spec, run('TEST-1')]));
  expect(group('Specification and plan').open).toBe(true);
  expect(group('Plan steps').open).toBe(true);
});

it('shows nothing without a run', () => {
  expect(show([]).container).toBeEmptyDOMElement();
});
