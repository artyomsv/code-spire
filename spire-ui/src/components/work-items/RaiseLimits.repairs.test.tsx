import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as auth from '../../auth';
import { queryWrapper } from '../../test/queryWrapper';
import { numbers, planPreview, preview, stopped, used } from '../../test/raiseLimitsFixture';
import { builds, cells, confirm, writeNote } from '../../test/raiseLimitsPanel';
import { SIGNED_IN } from '../../test/workItemsList';
import RaiseLimits from './RaiseLimits';
import type { LimitRaisePreview } from './raiseLimitsApi';

// artyomsv/code-spire#767: builds of the plan and repairs of its pull request are two limits, and a raise gives more of one.
let sent: unknown[];
const changed = vi.fn();

beforeEach(() => {
  sent = [];
  changed.mockClear();
  vi.spyOn(auth, 'fetchMe').mockResolvedValue(SIGNED_IN);
});

/** Opens the panel on what the server says about the limits. */
async function open(limits: LimitRaisePreview) {
  vi.spyOn(auth, 'apiFetch').mockImplementation(async (url, init) => {
    expect(url).toBe('/api/work-items/TEST-item/limit-raise');
    if (init?.method !== 'POST') return Response.json(limits);
    sent.push(JSON.parse(String(init.body)));
    return Response.json({ reason: 'phase_started' });
  });
  render(<RaiseLimits item={stopped} started={() => 7} changed={changed} />, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'Raise limits' }));
  await screen.findByRole('table', { name: 'Limits' });
}

it('gives more builds to a plan that used all its builds', async () => {
  await open(planPreview());
  expect(screen.getByRole('spinbutton', { name: 'More builds for this item only' })).toHaveValue(5);
  expect(cells(/^Repairs per item/)).toEqual(['0', '15', '15']);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: false, extraRuns: 5, extraRepairs: 0, note: 'TEST-note', newLimits: { ...numbers, maxRunsPerItem: 20 } }]);
});

it('takes the limits of the profile when they end a maximum of 0', async () => {
  await open(preview({ limit: 'maxRunsPerItem', now: { ...numbers, maxRunsPerItem: 0 }, used: { ...used, repairs: 3 } }));
  expect(screen.getByRole('checkbox')).toBeChecked();
  expect(builds()).toHaveValue(0);
  expect(cells(/^Builds of the plan/)).toEqual(['15', '0', '15 changed']);
  writeNote();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 0, extraRepairs: 0, note: 'TEST-note', newLimits: numbers }]);
});

it('still names used-up steps when a plan gets more builds', async () => {
  await open(planPreview({ used: { ...used, repairs: 0, steps: 20 } }));
  writeNote();
  expect(builds()).toHaveValue(5);
  expect(cells(/^Builds of the plan/)).toEqual(['15', '15', '20 changed']);
  expect(screen.getByText(/^Steps per plan are also used up\. A profile, the ceiling or the limits at admission can hold it\./)).toBeInTheDocument();
  expect(screen.queryByText(/^Builds of the plan are .*used up/)).toBeNull();
  expect(confirm()).toBeDisabled();
});

it('goes on with more builds and the steps of the profile', async () => {
  const adopted = { ...numbers, maxStepsPerPlan: 30 };
  await open(planPreview({ used: { ...used, repairs: 0, steps: 20 }, adopted }));
  writeNote();
  expect(screen.getByText('Steps per plan are also used up. Use the limits of the profile and the ceiling above.')).toBeInTheDocument();
  expect(confirm()).toBeDisabled();
  fireEvent.click(screen.getByRole('checkbox'));
  expect(screen.queryByText(/used up/)).toBeNull();
  fireEvent.click(confirm());
  await waitFor(() => expect(changed).toHaveBeenCalledOnce());
  expect(sent).toEqual([{ expectedRevision: 141, adoptLimits: true, extraRuns: 5, extraRepairs: 0, note: 'TEST-note', newLimits: { ...adopted, maxRunsPerItem: 20 } }]);
});

it('does not hold a repair on used-up steps', async () => {
  await open(preview({ used: { ...used, steps: 20 } }));
  writeNote();
  expect(cells(/^Steps per plan/)).toEqual(['20', '20', '20']);
  expect(screen.queryByText(/used up/)).toBeNull();
  expect(confirm()).toBeEnabled();
});
