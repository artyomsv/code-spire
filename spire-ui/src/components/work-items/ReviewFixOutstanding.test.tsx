import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import ReviewFixRounds from './ReviewFixRounds';
import * as preparationApi from './workPreparationApi';
import type { ReviewFixesView } from './workPreparationApi';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';
import { useWorkItemChanges } from './useWorkItemChanges';
import { item, requested, round, show, view } from './reviewFixRoundsFixture';

afterEach(cleanup);

const handed = { ...requested, type: 'REVIEW_FIX_HANDED', reason: 'review_fix_checks_external' };
const download = { number: 1, name: 'Plugin scan', cause: 'DEPENDENCY_TRANSFER', explanation: 'TEST-private-log' };
const handoff = { ...view(), sequence: 9, generation: 1, handedOver: true, handoff: { head: 'a'.repeat(40), checks: [download] } };

it('names outstanding checks without a round and withholds unsafe names and unknown prose', async () => {
  const checks = [download, { number: 2, name: 'Bearer TEST-private', cause: 'RUNNER_LOST' },
    { number: 3, name: '<script>TEST-private</script>', cause: 'TIME_LIMIT' },
    { number: 4, name: 'TEST-private' }, { number: 5, name: 'x'.repeat(161), cause: 'CODE' }];
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ ...handoff, handoff: { ...handoff.handoff, checks } });
  const { container } = show(item([handed]));
  await screen.findByText('Plugin scan');
  expect(container).toHaveTextContent('Waiting for you on aaaaaaa');
  expect(container).toHaveTextContent('Plugin scan · A dependency download failed during transfer.');
  expect(container).toHaveTextContent('Check 2 · The CI runner lost its connection.');
  expect(container).toHaveTextContent('Check 3 · The CI job exceeded its execution time limit.');
  expect(container).toHaveTextContent('Check 4 · The cause is unknown.');
  expect(container).toHaveTextContent('Check 5 · A test or source check failed.');
  expect(container).not.toHaveTextContent(/TEST-private|Repair rounds/);
});

it('keeps LEFT details on the reviewed head while the delivered head waits for CI', async () => {
  const repair = round({ targetKind: 'checks', waitingHead: 'f'.repeat(40), outstanding: [download],
    left: [{ number: 1, reason: 'TEST-private-left' }, { number: 2, reason: 'TEST-private-old' }] });
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ ...view(repair), generation: 1, sequence: 9, inProgress: true });
  const { container, rerender } = show(item([requested]));
  await screen.findByText(/Waiting for fresh CI/);
  expect(container).toHaveTextContent('Round 1 pushed fffffff');
  expect(container).toHaveTextContent('bbbbbbb → fffffff');
  expect(container).not.toHaveTextContent('Fixing');
  expect(container).toHaveTextContent('Outstanding on reviewed commit bbbbbbb');
  expect(container).toHaveTextContent('T1: Plugin scan · A dependency download failed during transfer.');
  expect(container).toHaveTextContent('T2: Check 2 · The cause is unknown.');
  expect(container).not.toHaveTextContent(/TEST-private|Waiting for you/);
  rerender(<MemoryRouter><ReviewFixRounds item={item([requested, { ...handed, sequence: 10 }])} /></MemoryRouter>);
  expect(container).not.toHaveTextContent('Waiting for fresh CI');
  expect(container).toHaveTextContent('Plugin scan');
});

function LiveRounds() {
  useWorkItemChanges();
  return <ReviewFixRounds item={item([handed])} />;
}

it('drops a delayed hand-off after a notice and refreshes on reconnect', async () => {
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  let finish!: (value: ReviewFixesView) => void;
  const pending = new Promise<ReviewFixesView>(resolve => { finish = resolve; });
  const read = vi.spyOn(preparationApi, 'workReviewFixes').mockReturnValueOnce(pending).mockResolvedValue(view());
  const { container } = render(<MemoryRouter><LiveRounds /></MemoryRouter>, { wrapper: queryWrapper() });
  FakeSocket.push({ changed: ['TEST-item'] });
  await act(async () => { finish(handoff); });
  await waitFor(() => expect(container).toBeEmptyDOMElement());
  expect(read).toHaveBeenCalledTimes(2);
  read.mockResolvedValue(handoff);
  FakeSocket.open();
  await screen.findByText('Plugin scan');
  read.mockResolvedValue({ ...handoff, sequence: 8 });
  FakeSocket.push({ changed: ['TEST-item'] });
  await waitFor(() => expect(read).toHaveBeenCalledTimes(4));
  await waitFor(() => expect(container).toBeEmptyDOMElement());
  vi.unstubAllGlobals();
});
