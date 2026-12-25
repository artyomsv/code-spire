import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { item } from '../../test/decisionPanelFixture';
import { FakeSocket } from '../../test/fakeSocket';
import { queryWrapper } from '../../test/queryWrapper';
import { SIGNED_IN } from '../../test/workItemsList';
import RaiseLimits from './RaiseLimits';
import WorkItemDetail from './WorkItemDetail';
import type { LimitNumbers, LimitRaisePreview } from './raiseLimitsApi';

const numbers: LimitNumbers = { gateTtlSeconds: 3600, maxRunsPerItem: 15, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40 };
const used = { runs: 15, steps: 9, wallSeconds: 60, costMillicents: 100_000, calls: 4 };
const preview = (overrides: Partial<LimitRaisePreview> = {}): LimitRaisePreview => ({ revision: 141, phase: 'review', limit: 'maxRunsPerItem', extraRuns: 0, stepsLeft: 0,
  profiles: [{ name: 'TEST-large', version: 4 }], ceiling: { name: 'TEST-team', version: 2 }, admitted: { name: 'TEST-small', version: 3 },
  used, now: numbers, adopted: numbers, ...overrides });
const stopped: api.WorkItemDetail = { ...item, gate: null, phase: 'review', workflowStatus: 'awaiting_input', reason: 'review_fix_item_limit_reached',
  limitStop: { limit: 'maxRunsPerItem', buildKeptUntil: null } };

/** The reads and the answers to a raise, each in order; the last one repeats. */
let reads: LimitRaisePreview[], answers: (() => Response)[], sent: unknown[], readCount: number;
const next = <T,>(queue: T[]) => queue.length > 1 ? queue.shift()! : queue[0];
const refusal = (reason: string) => () => Response.json({ reason }, { status: 409 });

beforeEach(() => {
  reads = [preview()]; answers = [() => Response.json({ reason: 'phase_started' })]; sent = []; readCount = 0;
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
  vi.spyOn(auth, 'apiFetch').mockImplementation(async (url, init) => {
    expect(url).toBe('/api/work-items/TEST-item/limit-raise');
    if (init?.method !== 'POST') { readCount++; return Response.json(next(reads)); }
    sent.push(JSON.parse(String(init.body)));
    return next(answers)();
  });
});

const changed = vi.fn();
function show(value: api.WorkItemDetail = stopped) {
  changed.mockClear();
  return render(<RaiseLimits item={value} started={() => 7} changed={changed} />, { wrapper: queryWrapper() });
}
async function open(value?: api.WorkItemDetail) {
  const page = show(value);
  fireEvent.click(await screen.findByRole('button', { name: 'Raise limits' }));
  await screen.findByRole('table', { name: 'Limits' });
  return page;
}
const confirm = () => screen.getByRole('button', { name: 'Raise limits and continue' });
const builds = () => screen.getByRole('spinbutton', { name: 'More builds for this item only' });
const noteField = () => screen.getByRole('textbox', { name: 'Note' });
const writeNote = () => fireEvent.change(noteField(), { target: { value: 'TEST-note' } });
const cells = (limit: RegExp) => within(screen.getByRole('row', { name: limit })).getAllByRole('cell').map(cell => cell.textContent);

it('shows used, now and after before confirming', async () => {
  await open();
  expect(screen.getByText('This item stopped: runs per item, 15 of 15 used.')).toBeInTheDocument();
  expect(builds()).toHaveValue(5);
  expect(cells(/^Runs per item/)).toEqual(['15', '15', '20 changed']);
  expect(cells(/^Cost/)).toEqual(['$1.000', '$20.000', '$20.000']);
  expect(cells(/^Approval lifetime/)).toEqual(['—', '3600 seconds', '3600 seconds']);
  expect(sent).toEqual([]);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. The review is read again, and a repair starts if it is still needed.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: false, extraRuns: 5, note: 'TEST-note', newLimits: { ...numbers, maxRunsPerItem: 20 } }]);
  expect(screen.queryByRole('dialog')).toBeNull();
});

it('counts more builds from the used runs when a lower ceiling left fewer', async () => {
  reads = [preview({ now: { ...numbers, maxRunsPerItem: 10 }, adopted: { ...numbers, maxRunsPerItem: 10 } })];
  await open();
  expect(cells(/^Runs per item/)).toEqual(['15', '10', '20 changed']);
});

it('keeps a maximum of 0 at 0', async () => {
  reads = [preview({ now: { ...numbers, maxRunsPerItem: 0 }, adopted: { ...numbers, maxRunsPerItem: 0 } })];
  await open();
  writeNote();
  expect(cells(/^Runs per item/)).toEqual(['15', '0', '0']);
  expect(screen.getByText('Runs per item is used up. Raise it in the profile first.')).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
});

it('keeps the button off without a note', async () => {
  await open();
  expect(confirm()).toBeDisabled();
  fireEvent.change(noteField(), { target: { value: '   ' } });
  expect(confirm()).toBeDisabled();
  writeNote();
  expect(confirm()).toBeEnabled();
});

it('keeps the button off for a number of builds outside 0 to 50', async () => {
  await open();
  writeNote();
  for (const value of ['51', '-1', '1.5', '']) {
    fireEvent.change(builds(), { target: { value } });
    expect(confirm()).toBeDisabled();
  }
  fireEvent.change(builds(), { target: { value: '50' } });
  expect(confirm()).toBeEnabled();
});

it('says which limit still blocks', async () => {
  reads = [preview({ used: { ...used, costMillicents: 2_000_000 } })];
  await open();
  writeNote();
  expect(screen.getByText('Cost is also used up. Raise it in the profile first.')).toBeInTheDocument();
  expect(screen.getByText(/^The profile and the ceiling give the same limits\./)).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
});

it('takes the limits of the profile when more builds cannot help', async () => {
  const adopted = { ...numbers, maxCostMillicents: 4_000_000 };
  reads = [preview({ phase: 'land', limit: 'maxCostMillicents', used: { ...used, runs: 3, costMillicents: 2_000_000 }, adopted })];
  await open();
  writeNote();
  expect(builds()).toHaveValue(0);
  const adopt = screen.getByRole('checkbox');
  expect(adopt).toBeChecked();
  fireEvent.click(adopt);
  expect(screen.getByText('Cost is used up. Use the limits of the profile above.')).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
  fireEvent.click(adopt);
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. Land waits for your decision.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, note: 'TEST-note', newLimits: adopted }]);
});

it('goes on without a choice when the limits already allow it', async () => {
  reads = [preview({ phase: 'build', limit: null, used: { ...used, runs: 3 } })];
  await open({ ...stopped, limitStop: { limit: null, buildKeptUntil: null } });
  expect(screen.getByText('The limits already allow this item to go on.')).toBeInTheDocument();
  expect(screen.queryByRole('checkbox')).toBeNull();
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. The item goes on.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, note: 'TEST-note', newLimits: numbers }]);
});

it('names the profile, the ceiling and the admitted profile', async () => {
  const adopted = { ...numbers, maxRunsPerItem: 30 };
  reads = [preview({ adopted })];
  const first = await open();
  expect(screen.getByRole('checkbox', { name: 'Use the limits of profile TEST-large v4 and ceiling TEST-team v2. This item was admitted with TEST-small v3.' })).not.toBeChecked();
  first.unmount();
  reads = [preview({ adopted, admitted: { name: 'TEST-large', version: 4 } })];
  const second = await open();
  expect(screen.getByRole('checkbox', { name: 'Use the limits of profile TEST-large v4 and ceiling TEST-team v2.' })).toBeInTheDocument();
  second.unmount();
  reads = [preview({ adopted, profiles: [{ name: 'TEST-a', version: 1 }, { name: 'TEST-b', version: 2 }] })];
  await open();
  expect(screen.getByRole('checkbox', { name: /^Use the lowest limits of profiles TEST-a v1 and TEST-b v2, and of ceiling TEST-team v2\./ })).toBeInTheDocument();
});

it('starts at the steps left and warns below them', async () => {
  reads = [preview({ phase: 'build', stepsLeft: 7 })];
  await open();
  expect(builds()).toHaveValue(7);
  expect(screen.getByText('The plan has 7 steps left; each needs at least one build.')).toBeInTheDocument();
  expect(screen.queryByText(/free for/)).toBeNull();
  writeNote();
  fireEvent.change(builds(), { target: { value: '3' } });
  expect(screen.getByText(/Only 3 builds are free for 7 steps\./)).toBeInTheDocument();
  expect(confirm()).toBeEnabled();
});

async function sendsTheNewNumbersAfter(reason: string) {
  reads = [preview(), preview({ revision: 142, used: { ...used, runs: 16 } })];
  answers = [refusal(reason), () => Response.json({ reason: 'phase_started' })];
  await open();
  writeNote();
  fireEvent.click(confirm());
  expect(await screen.findByRole('alert')).toHaveTextContent('The numbers changed. Check them again.');
  expect(readCount).toBe(2);
  expect(changed).not.toHaveBeenCalled();
  expect(noteField()).toHaveValue('TEST-note');
  expect(cells(/^Runs per item/)).toEqual(['16', '15', '21 changed']);
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent[1]).toEqual({ expectedRevision: 142, adoptLimits: false, extraRuns: 5, note: 'TEST-note', newLimits: { ...numbers, maxRunsPerItem: 21 } });
}

it('reads again after limits_changed and keeps the note', () => sendsTheNewNumbersAfter('limits_changed'));

it('reads again after work_item_changed', () => sendsTheNewNumbersAfter('work_item_changed'));

it('names the limit of a refusal and does not read again', async () => {
  answers = [() => Response.json({ reason: 'limit_still_reached', detail: 'maxStepsPerPlan' }, { status: 409 })];
  await open();
  writeNote();
  fireEvent.click(confirm());
  expect(await screen.findByRole('alert')).toHaveTextContent('Limit reached: steps per plan.');
  expect(readCount).toBe(1);
});

it('sends one request for two clicks', async () => {
  await open();
  writeNote();
  const button = confirm();
  // Both clicks come before React can draw the disabled button.
  await act(async () => { button.click(); button.click(); });
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toHaveLength(1);
});

it('shows no button to a viewer or without a limit stop', async () => {
  const page = show({ ...stopped, limitStop: null });
  await act(async () => {});
  expect(screen.queryByRole('button')).toBeNull();
  page.unmount();
  vi.mocked(auth.fetchMe).mockResolvedValue({ ...SIGNED_IN, roles: ['spire-viewer'] });
  show();
  await act(async () => {});
  expect(screen.queryByRole('button')).toBeNull();
  expect(readCount).toBe(0);
});

it('keeps the panel and its note when a live update ends the limit stop', async () => {
  const page = await open();
  writeNote();
  page.rerender(<RaiseLimits item={{ ...stopped, revision: stopped.revision + 1, limitStop: null }} started={() => 7} changed={changed} />);
  expect(noteField()).toHaveValue('TEST-note');
});

it('says until when the build is kept', async () => {
  const page = await open({ ...stopped, limitStop: { limit: 'maxRunsPerItem', buildKeptUntil: '1970-01-15T12:00:00Z' } });
  expect(screen.getByText(/^The finished build is kept until \d{2}:\d{2} on .*1[456].*\. After that only Readmit can go on\.$/)).toBeInTheDocument();
  page.unmount();
  await open();
  expect(screen.queryByText(/The finished build is kept/)).toBeNull();
});

const buildStopped: api.WorkItemDetail = { ...stopped, phase: 'deliver', limitStop: { limit: 'maxRunsPerItem', buildKeptUntil: '1970-01-15T12:00:00Z' } };

it('offers no form and no kept build when the build was ended before the panel opened', async () => {
  vi.mocked(auth.apiFetch).mockImplementation(async () => refusal('limit_build_ended')());
  show(buildStopped);
  fireEvent.click(await screen.findByRole('button', { name: 'Raise limits' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('The finished build of this item is no longer kept');
  expect(screen.queryByText(/The finished build is kept until/)).toBeNull();
  expect(screen.queryByRole('textbox', { name: 'Note' })).toBeNull();
  expect(confirm()).toBeDisabled();
});

it('takes the kept build away when it ends while the panel is open', async () => {
  await open(buildStopped);
  expect(screen.getByText(/The finished build is kept until/)).toBeInTheDocument();
  writeNote();
  vi.mocked(auth.apiFetch).mockImplementation(async () => refusal('limit_build_ended')());
  fireEvent.click(confirm());
  expect(await screen.findByRole('alert')).toHaveTextContent('The finished build of this item is no longer kept');
  await waitFor(() => expect(screen.queryByText(/The finished build is kept until/)).toBeNull());
  expect(changed).not.toHaveBeenCalled();
});

it('names the operator, both numbers and the source of adopted limits in the history', async () => {
  const raised: api.WorkItemMilestone = { sequence: 4, type: 'LIMITS_RAISED', reason: 'review_fix_item_limit_reached', occurredAt: '1970-01-01T00:00:00Z',
    operator: 'TEST-subject', note: 'TEST-why', raise: { from: numbers, to: { ...numbers, maxRunsPerItem: 20 }, adopted: false, extraRuns: 5, profile: null, ceiling: null } };
  const adopted: api.WorkItemMilestone = { ...raised, sequence: 5, raise: { from: numbers, to: { ...numbers, maxCostMillicents: 4_000_000 }, adopted: true, extraRuns: 0,
    profile: { name: 'TEST-large', version: 4 }, ceiling: { name: 'TEST-team', version: 2 } } };
  FakeSocket.sockets = [];
  vi.stubGlobal('WebSocket', FakeSocket);
  vi.spyOn(api, 'getWorkItemTracker').mockResolvedValue({ title: 'TEST-title', body: '', trackerStatus: 'open' });
  vi.spyOn(api, 'getWorkItem').mockResolvedValue({ ...stopped, events: [raised, adopted],
    operators: [{ subject: 'TEST-subject', username: 'TEST-admin', displayName: 'TEST-Ada' }] });
  vi.mocked(auth.apiFetch).mockImplementation(async () => Response.json({ reason: 'TEST-no other reads' }, { status: 404 }));
  render(<MemoryRouter initialEntries={['/work-items/TEST-item']}><Routes>
    <Route path="/work-items/:id" element={<WorkItemDetail />} />
  </Routes></MemoryRouter>, { wrapper: queryWrapper() });
  expect(await screen.findByText('Limits raised by TEST-Ada: runs per item 15 to 20. TEST-why')).toBeInTheDocument();
  expect(screen.getByText('Limits raised by TEST-Ada: cost $20.000 to $40.000, with the limits of profile TEST-large v4 and ceiling TEST-team v2. TEST-why')).toBeInTheDocument();
  expect(await screen.findByRole('button', { name: 'Raise limits' })).toBeInTheDocument();
});
