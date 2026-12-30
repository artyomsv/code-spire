import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import ReviewFixRounds from './ReviewFixRounds';
import * as preparationApi from './workPreparationApi';
import type { ReviewFixView, ReviewFixesView } from './workPreparationApi';
import { queryWrapper } from '../../test/queryWrapper';
import { FakeSocket } from '../../test/fakeSocket';
import { useWorkItemChanges } from './useWorkItemChanges';

afterEach(cleanup);
type Item = Parameters<typeof ReviewFixRounds>[0]['item'];
const requested = { sequence: 9, type: 'REVIEW_FIX_REQUESTED', reason: 'review_fix_requested', occurredAt: '1970-01-01T00:00:00Z', generation: 1 };
function item(events: Item['events']): Item { return { id: 'TEST-item', generation: 1, events }; }
function round(overrides: Partial<ReviewFixView> = {}): ReviewFixView {
  return { id: 'TEST-fix-1', round: 1, pullRequest: 901, reviewedHead: 'b'.repeat(40), fixedHead: null, state: 'fixing', targetKind: 'findings', reason: null, note: null,
    targets: [{ number: 1, key: 't:TEST-thread-1', severity: 'BLOCKER', location: 'TEST-file:3', message: 'TEST unresolved blocker', threadRef: null, blocking: true },
      { number: 2, key: 'l:TEST-other-file:4', severity: 'MINOR', location: 'TEST-other-file:4', message: 'TEST lesser finding', threadRef: null, blocking: false }],
    left: [], stillOpen: null, sameModel: false, createdAt: '1970-01-01T00:00:00Z', runId: 'TEST-run-1', verification: null, ...overrides };
}
function view(...rounds: ReviewFixView[]): ReviewFixesView { return { inProgress: false, handedOver: false, stoppable: false, rounds }; }
function show(value: Item) {
  return render(<MemoryRouter><ReviewFixRounds item={value} /></MemoryRouter>, { wrapper: queryWrapper() });
}

it('asks the server nothing for an attempt without a review fix', () => {
  const read = vi.spyOn(preparationApi, 'workReviewFixes');
  const { container } = show(item([{ ...requested, generation: 0 }]));
  expect(read).not.toHaveBeenCalled();
  expect(container).toBeEmptyDOMElement();
});

it('shows each round with its heads, run, verify and what is still blocking', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'done', fixedHead: 'f'.repeat(40), stillOpen: 1, verification: 'PASSED' }),
    round({ id: 'TEST-fix-2', round: 2, reviewedHead: 'f'.repeat(40), runId: null, state: 'ended', reason: 'pr_closed_by_human' }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(screen.getByRole('button', { name: 'Round 1' })).toBeInTheDocument();
  expect(rounds).toHaveTextContent('bbbbbbb → fffffff');
  expect(rounds).toHaveTextContent('Verify: passed');
  expect(rounds).toHaveTextContent('1 of 2 still open');
  expect(rounds).toHaveTextContent(/2\s*2 findings\s*Ended with the item/);
  expect(screen.getAllByRole('link', { name: 'Run' })).toHaveLength(1);
  expect(screen.getAllByText('TEST unresolved blocker', { exact: false })).toHaveLength(2);
  // Every open finding is fixed; the blocking one says so.
  expect(screen.getAllByText('TEST lesser finding', { exact: false })).toHaveLength(2);
  expect(rounds).toHaveTextContent('T1 · blocker · blocks approval');
  expect(rounds).toHaveTextContent('T2 · minor · TEST-other-file:4');
});

it('tells a merge conflict from the failed checks repaired in the same run', async () => {
  const conflict = { number: 1, key: 'conflict', severity: 'BLOCKER', location: 'main', message: 'Merge conflict', threadRef: null, blocking: true };
  const check = { number: 1, key: 'check:1', severity: 'BLOCKER', location: 'Check 1', message: 'Check failed', threadRef: null, blocking: true };
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'conflicted', targetKind: 'conflict', targets: [conflict], fixedHead: 'f'.repeat(40) }),
    round({ id: 'TEST-fix-2', round: 2, targetKind: 'checks', targets: [check, { ...conflict, number: 2 }] }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('Pushed, then conflicted');
  expect(rounds).toHaveTextContent('1 conflict');
  expect(rounds).toHaveTextContent('1 failed check, 1 conflict');
  expect(rounds).toHaveTextContent('T1 · failed check');
  expect(rounds).toHaveTextContent('T2 · merge conflict');
});

it('names the hand-off, the findings the fixer left and a shared model', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(round({ state: 'handed', reason: 'review_fix_findings_left', sameModel: true,
    left: [{ number: 1, reason: 'TEST <b>the reviewer misread the caller</b>' }] })));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('Handed to you');
  expect(rounds).toHaveTextContent('The fixer judged a finding that blocks approval wrong');
  expect(rounds).toHaveTextContent('The fixer left one finding');
  // Agent-written text is text, never markup.
  expect(rounds).toHaveTextContent('T1: TEST <b>the reviewer misread the caller</b>');
  expect(rounds.querySelector('b')).toBeNull();
  expect(screen.getByText(/use the same model/)).toBeInTheDocument();
});

it('identifies the push that failed CI without claiming the findings were resolved', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(round({ state: 'ci_failed', fixedHead: 'f'.repeat(40), verification: 'PASSED' })));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('Pushed, CI failed');
  expect(rounds).toHaveTextContent('bbbbbbb → fffffff');
  expect(rounds).toHaveTextContent('2 findings');
  expect(rounds).not.toHaveTextContent('every target resolved');
  expect(screen.getByRole('link', { name: 'Run' })).toHaveAttribute('href', '/runs/TEST-run-1');
});

it('names failed checks and leftovers without rendering job diagnostics as findings', async () => {
  const target = { number: 1, key: 'check:1', severity: 'BLOCKER', location: 'Check 1',
    message: 'TEST-private-log', threadRef: null, blocking: true };
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ targetKind: 'checks', state: 'handed', targets: [target], left: [{ number: 1, reason: 'Check unresolved' }] }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('Handed to you');
  expect(rounds).toHaveTextContent('1 failed check');
  expect(rounds).toHaveTextContent('T1 · failed check');
  expect(rounds).toHaveTextContent('The fixer left one check');
  expect(rounds).not.toHaveTextContent(/finding|TEST-private-log|blocks approval/);
});

it('does not claim that a reviewed check repair resolved every check', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ targetKind: 'checks', state: 'done', fixedHead: 'f'.repeat(40), stillOpen: null }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('remaining check count unknown');
  expect(rounds).not.toHaveTextContent('every target resolved');
});

it('says in words why the run of a round was refused', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason: 'review_fix_run_failed', note: 'key_budget_reached:2027-01-01', runId: null }),
  ));
  show(item([{ ...requested, type: 'REVIEW_FIX_HANDED', reason: 'review_fix_run_failed' }]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('The first budget starts again on 2027-01-01 (UTC).');
  expect(rounds).not.toHaveTextContent('key_budget_reached');
});

it('says which round a later one replaced', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason: 'review_fix_checks_left', superseded: true }),
    round({ id: 'TEST-fix-2', round: 2, targetKind: 'conflict', superseded: false }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  // Newest first; a round is a row and its detail.
  const [newest, oldest] = [1, 3].map(index => rounds.querySelectorAll('tbody tr')[index]);
  expect(oldest).toHaveTextContent('A later round replaced this one');
  expect(newest).not.toHaveTextContent('A later round replaced this one');
});

it('names no later round while a set-aside round has none', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason: 'review_fix_conflict_run_failed', superseded: true }),
    round({ id: 'TEST-fix-2', round: 2, reviewedHead: 'f'.repeat(40), superseded: false }),
  ));
  show(item([requested]));
  expect(await screen.findByRole('table', { name: 'Review fix rounds' })).not.toHaveTextContent('A later round replaced this one');
});

it('says in words why a repair stopped', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason: 'review_fix_stopped', note: 'gate_rejected' }),
  ));
  show(item([requested]));
  expect(await screen.findByRole('table', { name: 'Review fix rounds' })).toHaveTextContent('The verify gate was rejected. The repair stopped.');
});

it.each([
  ['review_fix_checks_unreported', 'did not report which failed checks'],
  ['review_fix_checks_left', 'left a failed check unresolved'],
  ['review_fix_run_failed', 'repair run failed'],
  ['review_fix_merge_missing', 'did not finish the merge'],
  ['review_fix_protected_paths', 'changed protected files'],
  ['review_fix_stopped', 'repair stopped'],
  ['review_fix_item_limit_reached', 'Limit reached: repairs per item.'],
])('explains %s in the check round', async (reason, message) => {
  const limit = reason === 'review_fix_item_limit_reached';
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ targetKind: 'checks', state: 'handed', reason, note: limit ? 'maxRepairsPerItem' : null, runId: limit ? null : 'TEST-run' }),
  ));
  show(item([{ ...requested, type: 'REVIEW_FIX_HANDED', reason }]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent(message);
  if (reason === 'review_fix_checks_left') expect(rounds).toHaveTextContent('Recheck and resume');
  expect(rounds).not.toHaveTextContent(/finding|maxRunsPerItem/);
  if (limit) expect(screen.queryByRole('link')).toBeNull();
});

it('warns about CI logs over the limit, also for a hand-off that made no round', async () => {
  const notice = { head: 'b'.repeat(40), limitKib: 256, logs: 7, oversized: 1, largestBytes: 1_861_737 };
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ ...view(), logNotice: notice });
  show(item([{ ...requested, type: 'REVIEW_FIX_HANDED', reason: 'review_fix_checks_unlocated' }]));
  const warning = await screen.findByText(/longer than the CI log limit/);
  expect(warning).toHaveTextContent('1 of 7 CI job logs on bbbbbbb is longer than the CI log limit of 256 KiB. The largest is 1.8 MiB.');
  expect(warning).not.toHaveTextContent('not used at any limit');
  expect(screen.queryByRole('table', { name: 'Review fix rounds' })).toBeNull();
});

it('says so when the real size is not known', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ ...view(round()),
    logNotice: { head: 'b'.repeat(40), limitKib: 512, logs: 3, oversized: 2, largestBytes: null } });
  show(item([requested]));
  const warning = await screen.findByText(/longer than the CI log limit/);
  expect(warning).toHaveTextContent('over 16 MiB; its exact size is not known');
  expect(warning).toHaveTextContent('A log over 16 MiB is not used at any limit.');
  expect(screen.getByRole('table', { name: 'Review fix rounds' })).toBeInTheDocument();
});

it.each([
  [256, 5_242_880, 'raise the limit in Settings → General', 'highest limit'],
  [4096, 5_242_880, 'This is the highest limit. Open the job', 'raise the limit'],
  [256, 20_971_520, 'could not use this log, because it is over 16 MiB', 'read only the end'],
])('at %i KiB and %i bytes says what helps', async (limitKib, largestBytes, said, unsaid) => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue({ ...view(),
    logNotice: { head: 'b'.repeat(40), limitKib, logs: 1, oversized: 1, largestBytes } });
  show(item([requested]));
  const warning = await screen.findByText(/longer than the CI log limit/);
  expect(warning).toHaveTextContent(said);
  expect(warning).not.toHaveTextContent(unsaid);
});

it.each([
  ['POLICY', 'Branch policy'],
  ['ACCESS', 'Write access denied'],
  ['INTERNAL', 'Internal forge error'],
  ['CHECKPOINT_MISSING', 'The finished repair is no longer available'],
  ['refs/heads/TEST-secret', 'The forge refused the repair push'],
])('renders only recognized publication categories for %s', async (note, message) => {
  const reason = 'review_fix_forge_refused';
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(round({ state: 'handed', reason, note })));
  show(item([{ ...requested, type: 'REVIEW_FIX_HANDED', reason }]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent('The forge refused the repair push');
  expect(rounds).toHaveTextContent(message);
  expect(rounds).not.toHaveTextContent(/TEST-secret|repair stopped|refs\/heads/);
});

it.each([false, true])('explains an old publication failure with superseded=%s', async superseded => {
  const reason = 'review_fix_stopped';
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason, note: 'publication_failed', superseded }),
  ));
  show(item([{ ...requested, type: 'REVIEW_FIX_HANDED', reason }]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent(superseded ? 'The forge refused the repair push' : 'Publication failed. Recheck and resume');
  expect(rounds).not.toHaveTextContent(/repair stopped|publication_failed/);
  if (!superseded) expect(rounds).not.toHaveTextContent('The forge refused');
});

it('keeps both runs on the same head and marks only the superseded round', async () => {
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', superseded: true, reason: 'review_fix_forge_refused', note: 'INTERNAL' }),
    round({ id: 'TEST-fix-2', round: 2, runId: 'TEST-run-2', superseded: false }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).toHaveTextContent(/1\s*2 findings\s*Superseded by Recheck/);
  expect(rounds).toHaveTextContent('Internal forge error');
  expect(rounds).toHaveTextContent(/2\s*2 findings\s*Fixing/);
  expect(screen.getAllByRole('link').map(link => link.getAttribute('href'))).toEqual(['/runs/TEST-run-2', '/runs/TEST-run-1']);
});

it('keeps legacy publisher diagnostics out of a stopped round', async () => {
  const reason = 'review_fix_stopped';
  vi.spyOn(preparationApi, 'workReviewFixes').mockResolvedValue(view(
    round({ state: 'handed', reason, note: 'PUSH_REJECTED: PushRefusedException: refs/heads/TEST-secret' }),
  ));
  show(item([requested]));
  const rounds = await screen.findByRole('table', { name: 'Review fix rounds' });
  expect(rounds).not.toHaveTextContent(/TEST-secret|refs\/heads|PushRefusedException/);
});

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
