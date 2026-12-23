import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { Link, MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import * as auth from '../auth';
import { RunSocket, runPage, runView } from '../test/liveRuns';
import { queryWrapper } from '../test/queryWrapper';
import RunDetail from './RunDetail';
import Runs from './Runs';

beforeEach(() => {
  RunSocket.sockets = [];
  vi.stubGlobal('WebSocket', RunSocket);
  vi.spyOn(api, 'getRun').mockResolvedValue(runView());
  vi.spyOn(api, 'getRuns').mockResolvedValue(runPage([runView()]));
  vi.spyOn(api, 'getRunTranscript').mockResolvedValue([]);
  vi.spyOn(auth, 'isLeavingForAuth').mockReturnValue(false);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(null);
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); vi.useRealTimers(); });

function show(run = runView()) {
  vi.mocked(api.getRun).mockResolvedValue(run);
  return render(<MemoryRouter initialEntries={[`/runs/${encodeURIComponent(run.runId)}`]}>
    <Routes><Route path="/runs/*" element={<RunDetail />} /></Routes>
  </MemoryRouter>, { wrapper: queryWrapper() });
}

async function loaded() {
  await screen.findByRole('region', { name: 'Runtime' });
}

function pushRun(value: unknown) {
  const socket = [...RunSocket.sockets].reverse().find((socket) => socket.url.endsWith('/api/ws/runs'));
  act(() => socket?.onmessage?.({ data: JSON.stringify(value) }));
}

it('opens the encoded list link for an id containing slashes and colons', async () => {
  render(<MemoryRouter initialEntries={['/runs']}><Routes>
    <Route path="/runs" element={<Runs />} /><Route path="/runs/*" element={<RunDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
  const link = await screen.findByRole('link', { name: 'task:1' });
  expect(link).toHaveAttribute('href', `/runs/${encodeURIComponent(runView().runId)}`);
  fireEvent.click(link);
  await loaded();
  expect(api.getRun).toHaveBeenCalledExactlyOnceWith(runView().runId);
  expect(screen.getByRole('heading', { level: 2 })).toHaveTextContent(runView().runId);
});

it('does not decode an already-decoded literal percent sequence a second time', async () => {
  const run = runView({ runId: 'run::github:TEST-WS/app:literal-%41:1' });
  show(run);
  await loaded();
  expect(api.getRun).toHaveBeenCalledExactlyOnceWith(run.runId);
});

it('reports an unknown id as no such run', async () => {
  show();
  vi.mocked(api.getRun).mockResolvedValue(null);
  pushRun(runView());
  expect(await screen.findByText('No such run')).toBeInTheDocument();
});

it('shows two unrecorded phases for a queued run', async () => {
  show();
  await loaded();
  const strip = screen.getByRole('list', { name: 'Run phases' });
  expect(within(strip).getAllByRole('listitem')).toHaveLength(3);
  expect(within(strip).getAllByText('not recorded')).toHaveLength(2);
});

it('shows the retained checkpoint and stopped compute while publication waits', async () => {
  show(runView({ status: 'awaiting_delivery', pushedRef: null, endedAt: null,
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: '2026-09-14T02:00:00Z', activeWallSeconds: 17 } }));
  await loaded();
  const checkpoint = screen.getByRole('region', { name: 'Build checkpoint' });
  expect(checkpoint).toHaveTextContent('Compute has stopped; the workspace is retained');
  expect(checkpoint).toHaveTextContent('a'.repeat(40));
  expect(checkpoint).toHaveTextContent('17 seconds');
  expect(within(checkpoint).getByRole('link', { name: 'Work item' })).toHaveAttribute('href', '/work-items/TEST-work');
  const ready = within(screen.getByRole('list', { name: 'Run phases' })).getByText('Build ready').closest('li');
  expect(ready?.querySelector('time')).toHaveAttribute('dateTime', '2026-09-14T02:00:00Z');
  expect(screen.queryByText('Succeeded')).toBeNull();
});

// A plan step's run says which step it built (M4 slice 3, §6.9).
it('names the plan step a run built', async () => {
  show(runView({ status: 'awaiting_delivery', pushedRef: null, endedAt: null,
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: '2026-09-14T02:00:00Z', activeWallSeconds: 17, stepIndex: 1, stepTotal: 4 } }));
  await loaded();
  expect(screen.getByRole('region', { name: 'Build checkpoint' })).toHaveTextContent('Plan step 2 of 4');
});
it('says why a finished build is on a disk although S3 was selected', async () => {
  show(runView({ status: 'awaiting_delivery', pushedRef: null, endedAt: null,
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: null, activeWallSeconds: null, heldIn: 'DISK', heldWhy: 'access_denied' } }));
  await loaded();
  expect(screen.getByRole('region', { name: 'Build checkpoint' }))
    .toHaveTextContent('Disk, although S3 was selected: the store refused the keys');
});
it('names no plan step for a build that is none', async () => {
  show(runView({ status: 'awaiting_delivery', pushedRef: null, endedAt: null,
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: null, activeWallSeconds: null, stepIndex: null, stepTotal: null } }));
  await loaded();
  expect(screen.getByRole('region', { name: 'Build checkpoint' })).not.toHaveTextContent('Plan step');
});

it('does not invent an agent start for an older finished run', async () => {
  show(runView({ status: 'succeeded', endedAt: '2026-09-11T10:03:00Z' }));
  await loaded();
  const phases = within(screen.getByRole('list', { name: 'Run phases' })).getAllByRole('listitem');
  expect(phases[1]).toHaveTextContent('not recorded');
  expect(phases[1].querySelector('time')).toBeNull();
});

it('renders unknown total cost as a dash and keeps a partial subtotal separate', async () => {
  show(runView({ spend: { priced: 7000, unpricedLines: 1, tokensByType: { INPUT: 400, OUTPUT: 20 } } }));
  await loaded();
  const spend = screen.getByRole('region', { name: 'Spend' });
  expect(within(spend).getByLabelText('Total cost')).toHaveTextContent(/^—$/);
  expect(within(spend).getByText(/\$0.070 priced · 1 unpriced charge lines/)).toBeInTheDocument();
  expect(within(spend).queryByText('$0.000')).toBeNull();
  expect(within(spend).getByText('400')).toBeInTheDocument();
  expect(within(spend).getByText('20')).toBeInTheDocument();
});

it('renders a real zero as free and exposes every recorded token type', async () => {
  show(runView({ cost: { millicents: 0 }, spend: { priced: 0, unpricedLines: 0,
    tokensByType: { INPUT: 10, CACHED_INPUT: 20, CACHE_WRITE: 30, OUTPUT: 40, REASONING: 50, TOTAL: 60 } } }));
  await loaded();
  const spend = screen.getByRole('region', { name: 'Spend' });
  expect(within(spend).getByLabelText('Total cost')).toHaveTextContent('$0.000');
  for (const [label, count] of [['Input', 10], ['Cached input', 20], ['Cache write', 30], ['Output', 40], ['Reasoning', 50], ['Unsplit total', 60]]) {
    expect(within(spend).getByText(label).nextElementSibling).toHaveTextContent(String(count));
  }
});

it('warns on an unknown status and does not start an elapsed clock', async () => {
  vi.useFakeTimers();
  // The clock is RunDefinitionCard's setInterval. React Query keeps a timer of its own (it drops an unused cache
  // entry after five minutes), so counting every timer no longer isolates the clock.
  const intervals = vi.spyOn(globalThis, 'setInterval');
  show(runView({ status: 'unexpected' as api.RunStatus }));
  await act(async () => {});
  expect(screen.getByText('Unknown (unexpected)')).toHaveClass('refused');
  const definition = screen.getByRole('region', { name: 'Run definition' });
  expect(within(definition).getByText('Elapsed').nextElementSibling).toHaveTextContent(/^—$/);
  expect(intervals).not.toHaveBeenCalled();
});

it('lists every blocked path and shows failure details only for a failed run', async () => {
  show(runView({ status: 'push_gate_refused', blocked: [
    { path: 'secrets/a.txt', kind: 'TEST-secret' }, { path: 'config/b.txt', kind: 'TEST-policy' },
  ], failureCause: 'TEST-stale-cause', failureDetail: 'TEST-stale-detail' }));
  await loaded();
  const blocked = screen.getByRole('region', { name: 'Blocked paths' });
  expect(within(blocked).getAllByRole('listitem')).toHaveLength(2);
  expect(within(blocked).getByText('secrets/a.txt')).toBeInTheDocument();
  expect(within(blocked).getByText('config/b.txt')).toBeInTheDocument();
  expect(screen.queryByRole('region', { name: 'Failure' })).toBeNull();
});

it('shows runtime, definition, delivery and the task summary with a working copy button', async () => {
  const clipboard = vi.fn().mockResolvedValue(undefined);
  vi.stubGlobal('navigator', Object.create(navigator, {
    clipboard: { value: { writeText: clipboard } },
  }));
  show(runView({ status: 'failed', failureCause: 'TEST-cause', failureDetail: 'TEST-detail',
    reviewId: 'review::TEST-WS/app#42', kind: 'FIX', unitId: 'TEST-unit',
    prUrl: 'https://example.invalid/pr/42', taskSummary: 'TEST copy me' }));
  await loaded();
  expect(screen.getByRole('region', { name: 'Failure' })).toHaveTextContent('TEST-cause');
  expect(screen.getByRole('region', { name: 'Failure' })).toHaveTextContent('TEST-detail');
  expect(screen.getByRole('region', { name: 'Runtime' })).toHaveTextContent('TEST-base-sha');
  expect(screen.getByRole('region', { name: 'Runtime' })).toHaveTextContent('TEST-unit');
  expect(screen.getByRole('link', { name: '#42' })).toHaveAttribute('href', 'https://example.invalid/pr/42');
  expect(screen.getByRole('link', { name: 'review::TEST-WS/app#42' })).toHaveAttribute('href', '/r/TEST-WS/app/42');
  fireEvent.click(within(screen.getByRole('region', { name: 'Task' })).getByRole('button', { name: 'Copy' }));
  await screen.findByRole('button', { name: 'Copied' });
  expect(clipboard).toHaveBeenCalledExactlyOnceWith('TEST copy me');
});

it('refetches exactly once for this runs push and never for another run', async () => {
  show();
  await loaded();
  expect(api.getRuns).not.toHaveBeenCalled();
  pushRun(runView({ runId: 'other-run' }));
  expect(api.getRun).toHaveBeenCalledTimes(1);
  vi.mocked(api.getRun).mockResolvedValue(runView({ status: 'running' }));
  pushRun(runView({ status: 'running' }));
  await screen.findByText('Running');
  expect(api.getRun).toHaveBeenCalledTimes(2);
  expect(RunSocket.sockets.filter((socket) => socket.url.endsWith('/api/ws/runs'))).toHaveLength(1);
});

// The feed sends nothing on open, and a socket that was down missed its rows: every open re-reads the run.
it('re-reads the run on every socket open', async () => {
  show();
  await loaded();
  const socket = [...RunSocket.sockets].reverse().find((candidate) => candidate.url.endsWith('/api/ws/runs'));
  act(() => socket?.onopen?.());
  await waitFor(() => expect(api.getRun).toHaveBeenCalledTimes(2));
});

// Each run is read under its own key: neither a late REST answer nor a push for the run the operator left may reach
// the one on screen.
it('keeps the run on screen when the run left behind answers late or is pushed', async () => {
  const first = runView({ runId: 'TEST-run-a', status: 'running' });
  const second = runView({ runId: 'TEST-run-b', status: 'succeeded' });
  let answerFirst: (run: api.RunView) => void = () => {};
  vi.mocked(api.getRun).mockImplementation((id) => id === first.runId
    ? new Promise((resolve) => { answerFirst = resolve; })
    : Promise.resolve(second));
  render(<MemoryRouter initialEntries={[`/runs/${encodeURIComponent(first.runId)}`]}>
    <Link to={`/runs/${encodeURIComponent(second.runId)}`}>TEST-next run</Link>
    <Routes><Route path="/runs/*" element={<RunDetail />} /></Routes>
  </MemoryRouter>, { wrapper: queryWrapper() });
  await waitFor(() => expect(api.getRun).toHaveBeenCalledWith(first.runId));
  fireEvent.click(screen.getByRole('link', { name: 'TEST-next run' }));
  expect(await screen.findByRole('heading', { name: second.runId })).toBeInTheDocument();

  await act(async () => answerFirst(first));
  const reads = vi.mocked(api.getRun).mock.calls.length;
  pushRun({ ...first, status: 'failed' });
  await act(async () => {});

  expect(api.getRun).toHaveBeenCalledTimes(reads);
  expect(screen.getByRole('heading', { name: second.runId })).toBeInTheDocument();
  expect(screen.getByText('Succeeded')).toBeInTheDocument();
  expect(screen.queryByText('Running')).toBeNull();
  expect(document.querySelector('.run-heading .pill')).toHaveTextContent(/^Succeeded$/);
  expect(screen.queryByRole('heading', { name: first.runId })).toBeNull();
});

it('ignores an older detail response arriving after a newer push response', async () => {
  let resolveOld!: (run: api.RunView) => void;
  show();
  await loaded();
  vi.mocked(api.getRun).mockReturnValueOnce(new Promise((resolve) => { resolveOld = resolve; }))
    .mockResolvedValueOnce(runView({ status: 'succeeded' }));
  pushRun(runView({ status: 'running' }));
  pushRun(runView({ status: 'succeeded' }));
  await screen.findByText('Succeeded');
  await act(async () => resolveOld(runView({ status: 'running' })));
  expect(screen.getByText('Succeeded')).toBeInTheDocument();
  expect(screen.queryByText('Running')).toBeNull();
});

// "Was this my API key or a subscription?" had no answer on the screen that spent the money.
it('names the key a run was billed to', async () => {
  show(runView({ credentialLabel: 'TEST-factory-key', credentialType: 'openai' }));
  expect(await screen.findByText('Billed to')).toBeInTheDocument();
  expect(screen.getByText('API key TEST-factory-key · openai, billed per token')).toBeInTheDocument();
});

// A seat's run is not billed per token; calling it an API key would answer the question wrongly.
it('names a subscription seat as a subscription, not as a key billed per token', async () => {
  show(runView({ credentialLabel: 'TEST-factory-seat', credentialType: 'codex', credentialAuthMode: 'SUBSCRIPTION' }));
  expect(await screen.findByText('Subscription TEST-factory-seat · codex, no per-token price')).toBeInTheDocument();
  expect(screen.queryByText(/API key/)).toBeNull();
});

// An unrecorded key reads as unknown, never as a run nobody paid for.
it('shows no key rather than inventing one when a run recorded none', async () => {
  show(runView({ credentialLabel: null, credentialType: null }));
  const card = await screen.findByRole('region', { name: 'Run definition' });
  expect(within(card).getByText('Billed to').parentElement).toHaveTextContent('—');
  expect(within(card).queryByText(/API key/)).toBeNull();
});

// Harness reviews, step 5: a review run is named for the review call it answers, not by its wire kind.
it('run detail labels a review run Review', async () => {
  show(runView({ kind: 'REVIEW', reviewId: 'review::TEST-WS/app#7' }));
  const card = await screen.findByRole('region', { name: 'Run definition' });
  expect(within(card).getByText('Kind').nextElementSibling).toHaveTextContent(/^Review$/);
  expect(within(card).queryByText('REVIEW')).toBeNull();
});

// Its spend is the review's one charge: shown here, and named so that a reader does not count one call twice.
it('run detail shows a review run its cost and says it is charged under its review', async () => {
  show(runView({ kind: 'REVIEW', reviewId: 'review::TEST-WS/app#7', cost: { millicents: 69_000 },
    spend: { priced: 69_000, unpricedLines: 0, tokensByType: { INPUT: 10 } } }));
  await loaded();
  const spend = screen.getByRole('region', { name: 'Spend' });
  expect(within(spend).getByText('Charged under its review')).toBeInTheDocument();
  expect(within(spend).getByLabelText('Total cost')).toHaveTextContent(/^\$0\.690$/);
  expect(within(spend).queryByText(/Included in subscription/)).toBeNull();
});

it('run detail shows a seat run its API price and says the subscription includes it', async () => {
  show(runView({ cost: { millicents: 0 },
    spend: { priced: 0, unpricedLines: 0, tokensByType: { INPUT: 10 }, listCost: { millicents: 69_000 } } }));
  await loaded();
  const spend = screen.getByRole('region', { name: 'Spend' });
  expect(within(spend).getByText('$0.690')).toHaveClass('cost-seat');
  expect(within(spend).getByText(/Included in subscription, not billed per token/)).toBeInTheDocument();
  expect(within(spend).queryByText('$0.000')).toBeNull();
});
