import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as policies from '../../work-items/workPolicyApi';
import { policy, profile, repository } from './factoryFixtures';
import { field, renderFactory, step, stubFactoryApis } from './factoryTestSetup';

/** The repository is on v3; the profile also has v2, v4 and v5, and there is a second profile. */
beforeEach(() => {
  stubFactoryApis();
  vi.mocked(policies.profiles).mockResolvedValue([{ ...profile, version: 2 }, profile, { ...profile, version: 4 }, { ...profile, version: 5 },
    { ...profile, id: 'TEST-second', name: 'TEST-second', version: 1, precedence: 20 }]);
});
const options = (select: HTMLElement) => within(select).getAllByRole('option').map(option => option.textContent);
const offered = ['Select a version', 'TEST-assisted v5', 'TEST-assisted v3 (older)', 'TEST-second v1'];
async function openLabels() {
  renderFactory();
  fireEvent.click(within(await step(4)).getByRole('button', { name: 'Edit labels' }));
  return within(screen.getByRole('group', { name: 'Edit label mappings' }));
}

it('offers each profile once in the ceiling, and keeps the saved older version', async () => {
  renderFactory();
  fireEvent.click(within(await step(3)).getByRole('button', { name: 'Change' }));
  const select = screen.getByLabelText('Repository ceiling', field);
  expect(select).toHaveValue('TEST-profile:3');
  expect(options(select)).toEqual(offered);
  // Trying the newest one does not take the saved one away.
  fireEvent.change(select, { target: { value: 'TEST-profile:5' } });
  expect(options(select)).toEqual(offered);
});
it('starts again from the saved ceiling after a choice was cancelled', async () => {
  vi.mocked(policies.savePolicy).mockRejectedValueOnce(new Error('TEST-refusal'));
  renderFactory();
  const change = async () => fireEvent.click(within(await step(3)).getByRole('button', { name: 'Change' }));
  await change();
  fireEvent.change(screen.getByLabelText('Repository ceiling', field), { target: { value: 'TEST-profile:5' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save ceiling' }));
  expect(await screen.findByText('TEST-refusal')).toBeInTheDocument();
  fireEvent.click(within(screen.getByRole('group', { name: 'Choose the ceiling' })).getByRole('button', { name: 'Cancel' }));
  await change();
  expect(screen.getByLabelText('Repository ceiling', field)).toHaveValue('TEST-profile:3');
  expect(screen.queryByText('TEST-refusal')).toBeNull();
});
it('keeps a label row its own older version, and offers a new row the newest ones only', async () => {
  const form = await openLabels();
  const first = form.getByLabelText('Label profile 1', field);
  expect(first).toHaveValue('TEST-profile:3');
  fireEvent.change(first, { target: { value: 'TEST-second:1' } });
  expect(options(first)).toEqual(offered);
  fireEvent.click(form.getByRole('button', { name: 'Add label mapping' }));
  expect(options(form.getByLabelText('Label profile 2', field))).toEqual(['Select a version', 'TEST-assisted v5', 'TEST-second v1']);
});
it('saves an older pin unchanged when the form is saved for another reason', async () => {
  vi.mocked(policies.policy).mockResolvedValue(policy({ mappings: { 'TEST-work': { ...profile, version: 2 } } }));
  const form = await openLabels();
  fireEvent.change(form.getByLabelText('Label 1', field), { target: { value: 'TEST-renamed' } });
  fireEvent.click(form.getByRole('button', { name: 'Save labels' }));
  await waitFor(() => expect(policies.savePolicy).toHaveBeenCalledWith(repository.id, { revision: 7, ceiling: { id: profile.id, version: 3 },
    mappings: { 'TEST-renamed': { id: profile.id, version: 2 } } }));
});
