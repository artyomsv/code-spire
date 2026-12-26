import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from '../../api';
import * as auth from '../../auth';
import { queryWrapper } from '../../test/queryWrapper';
import { numbers, planPreview, preview, stopped, used } from '../../test/raiseLimitsFixture';
import { SIGNED_IN } from '../../test/workItemsList';
import RaiseLimits from './RaiseLimits';
import type { LimitRaisePreview } from './raiseLimitsApi';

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
const builds = () => screen.getByRole('spinbutton', { name: /^More (builds|repairs) for this item only$/ });
const noteField = () => screen.getByRole('textbox', { name: 'Note' });
const writeNote = () => fireEvent.change(noteField(), { target: { value: 'TEST-note' } });
const cells = (limit: RegExp) => within(screen.getByRole('row', { name: limit })).getAllByRole('cell').map(cell => cell.textContent);

it('shows used, now and after before confirming', async () => {
  await open();
  expect(screen.getByText('This item stopped: repairs per item, 15 of 15 used.')).toBeInTheDocument();
  expect(screen.getByRole('spinbutton', { name: 'More repairs for this item only' })).toBeInTheDocument();
  expect(builds()).toHaveValue(5);
  expect(cells(/^Repairs per item/)).toEqual(['15', '15', '20 changed']);
  expect(cells(/^Builds of the plan/)).toEqual(['15', '15', '15']);
  // The used-up builds of the plan do not hold a repair, and no profile has a number for the repairs.
  expect(screen.queryByText(/used up/)).toBeNull();
  expect(screen.queryByText(/^The current profile and ceiling would not change/)).toBeNull();
  expect(cells(/^Cost/)).toEqual(['$1.00000', '$20.00000', '$20.00000']);
  expect(cells(/^Approval lifetime/)).toEqual(['—', '3600 seconds', '3600 seconds']);
  expect(sent).toEqual([]);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. The review is read again, and a repair starts if it is still needed.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: false, extraRuns: 0, extraRepairs: 5, note: 'TEST-note', newLimits: { ...numbers, maxRepairsPerItem: 20 } }]);
  expect(screen.queryByRole('dialog')).toBeNull();
});

it('gives more builds to a plan that used all its builds', async () => {
  reads = [planPreview()];
  await open();
  expect(screen.getByRole('spinbutton', { name: 'More builds for this item only' })).toHaveValue(5);
  expect(cells(/^Repairs per item/)).toEqual(['0', '15', '15']);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: false, extraRuns: 5, extraRepairs: 0, note: 'TEST-note', newLimits: { ...numbers, maxRunsPerItem: 20 } }]);
});

it('counts more builds from the used ones when a lower ceiling left fewer', async () => {
  reads = [planPreview({ now: { ...numbers, maxRunsPerItem: 10 }, adopted: { ...numbers, maxRunsPerItem: 10 } })];
  await open();
  expect(cells(/^Builds of the plan/)).toEqual(['15', '10', '20 changed']);
});

it('keeps a maximum of 0 at 0', async () => {
  reads = [preview({ limit: 'maxRunsPerItem', now: { ...numbers, maxRunsPerItem: 0 }, adopted: { ...numbers, maxRunsPerItem: 0 } })];
  await open();
  writeNote();
  expect(builds()).toHaveValue(0);
  expect(cells(/^Builds of the plan/)).toEqual(['15', '0', '0']);
  expect(screen.getByText(/^The limit for builds of the plan is 0, which stops every build, repairs too\. A profile, the ceiling or the limits at admission can hold it\./)).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
});

it('takes the limits of the profile when they end a maximum of 0', async () => {
  reads = [preview({ limit: 'maxRunsPerItem', now: { ...numbers, maxRunsPerItem: 0 }, used: { ...used, repairs: 3 } })];
  await open();
  expect(screen.getByRole('checkbox')).toBeChecked();
  expect(builds()).toHaveValue(0);
  expect(cells(/^Builds of the plan/)).toEqual(['15', '0', '15 changed']);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, extraRepairs: 0, note: 'TEST-note', newLimits: numbers }]);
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
  expect(screen.getByText(/^Cost is also used up\. A profile, the ceiling or the limits at admission can hold it\./)).toBeInTheDocument();
  expect(screen.getByText(/^The current profile and ceiling would not change the limits of this item\. A profile, the ceiling or the limits at admission can hold a limit\./)).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
});

it('takes the limits of the profile when more builds cannot help', async () => {
  const adopted = { ...numbers, maxCostMillicents: 4_000_000 };
  reads = [preview({ phase: 'land', limit: 'maxCostMillicents', used: { ...used, repairs: 3, costMillicents: 2_000_000 }, adopted })];
  await open();
  writeNote();
  expect(builds()).toHaveValue(0);
  const adopt = screen.getByRole('checkbox');
  expect(adopt).toBeChecked();
  fireEvent.click(adopt);
  expect(screen.getByText('Cost is used up. Use the limits of the profile and the ceiling above.')).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
  fireEvent.click(adopt);
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. Land waits for your decision.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, extraRepairs: 0, note: 'TEST-note', newLimits: adopted }]);
});

it('tells two costs apart that differ by one millicent', async () => {
  reads = [preview({ phase: 'land', limit: 'maxCostMillicents', used: { ...used, costMillicents: 2_000_000 }, adopted: { ...numbers, maxCostMillicents: 2_000_001 } })];
  await open();
  expect(cells(/^Cost/)).toEqual(['$20.00000', '$20.00000', '$20.00001 changed']);
});

it('goes on without a choice when the limits already allow it', async () => {
  reads = [planPreview({ limit: null, used: { ...used, runs: 3, repairs: 0 } })];
  await open({ ...stopped, limitStop: { limit: null, buildKeptUntil: null } });
  expect(screen.getByText('The limits already allow this item to go on.')).toBeInTheDocument();
  expect(screen.queryByRole('checkbox')).toBeNull();
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledWith('Limits raised. The item goes on.', 7));
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, extraRepairs: 0, note: 'TEST-note', newLimits: numbers }]);
});

it.each([['builds', planPreview], ['repairs', preview]])('leaves the limits of the profile off while more %s can help', async (_, stop) => {
  reads = [stop({ adopted: { ...numbers, maxRunsPerItem: 30 } })];
  await open();
  expect(screen.getByRole('checkbox', { name: /^Use the limits of profile TEST-large v4 and ceiling TEST-team v2\./ })).not.toBeChecked();
});

it('starts at the steps left and warns below them', async () => {
  reads = [planPreview({ stepsLeft: 7 })];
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
  reads = [preview(), preview({ revision: 142, used: { ...used, repairs: 16 } })];
  answers = [refusal(reason), () => Response.json({ reason: 'phase_started' })];
  await open();
  writeNote();
  fireEvent.click(confirm());
  expect(await screen.findByRole('alert')).toHaveTextContent('The numbers changed. Check them again.');
  expect(readCount).toBe(2);
  expect(changed).not.toHaveBeenCalled();
  expect(noteField()).toHaveValue('TEST-note');
  expect(cells(/^Repairs per item/)).toEqual(['16', '15', '21 changed']);
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent[1]).toEqual({ expectedRevision: 142, adoptLimits: false, extraRuns: 0, extraRepairs: 5, note: 'TEST-note', newLimits: { ...numbers, maxRepairsPerItem: 21 } });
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
