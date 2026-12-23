import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import * as auth from '../auth';
import { RunSocket, runView } from '../test/liveRuns';
import { queryWrapper } from '../test/queryWrapper';
import RunDetail from './RunDetail';

beforeEach(() => {
  RunSocket.sockets = [];
  vi.stubGlobal('WebSocket', RunSocket);
  vi.spyOn(api, 'getRunTranscript').mockResolvedValue([]);
  vi.spyOn(auth, 'isLeavingForAuth').mockReturnValue(false);
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(null);
});

afterEach(() => { cleanup(); vi.unstubAllGlobals(); });

function show(run: ReturnType<typeof runView>) {
  vi.spyOn(api, 'getRun').mockResolvedValue(run);
  return render(<MemoryRouter initialEntries={[`/runs/${encodeURIComponent(run.runId)}`]}>
    <Routes><Route path="/runs/*" element={<RunDetail />} /></Routes>
  </MemoryRouter>, { wrapper: queryWrapper() });
}

async function loaded() {
  await screen.findByRole('region', { name: 'Runtime' });
}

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

// Delivery deletes the build from its disk and its store, and nobody writes the place again.
it('says of a delivered build where it was kept, not where it is', async () => {
  show(runView({ status: 'succeeded',
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: null, activeWallSeconds: null, heldIn: 'STORE', heldWhy: null } }));
  await loaded();
  const label = within(screen.getByRole('region', { name: 'Build checkpoint' })).getByText('Kept in when finished');
  expect(label.nextElementSibling).toHaveTextContent('S3 build store, and a copy on disk');
});

it('names no plan step for a build that is none', async () => {
  show(runView({ status: 'awaiting_delivery', pushedRef: null, endedAt: null,
    publication: { workItemId: 'TEST-work', checkpointHead: 'a'.repeat(40), readyAt: null, activeWallSeconds: null, stepIndex: null, stepTotal: null } }));
  await loaded();
  expect(screen.getByRole('region', { name: 'Build checkpoint' })).not.toHaveTextContent('Plan step');
});
