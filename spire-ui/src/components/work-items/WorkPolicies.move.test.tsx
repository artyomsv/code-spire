import { onlineManager } from '@tanstack/react-query';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from './workPolicyApi';
import * as repositories from '../repositories/repositoriesApi';
import WorkPolicies from './WorkPolicies';
import { list, repository, server, six, stored, stubProfileApis, version } from './profileVersionsTestSetup';
import { queryWrapper } from '../../test/queryWrapper';

const box = (number = 4) => screen.findByRole('checkbox', { name: `Use v${number} in the repositories that use this profile` });
const save = () => screen.getByRole('button', { name: 'Save as new version' });
async function openEditor() {
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'New version of TEST-assisted v3' }));
}

beforeEach(stubProfileApis);
afterEach(() => onlineManager.setOnline(true));

describe('a new version', () => {
  it('lists the repositories that change, moves both pins of a mixed one, and shows them on the new version', async () => {
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    expect(await box()).toBeChecked();
    expect(within(list()!).getAllByRole('listitem').map(line => line.textContent)).toEqual([
      'TEST-owner/TEST-oneceiling · TEST-workv2, v3 → v4', 'TEST-owner/TEST-twoceilingv3 → v4']);
    fireEvent.click(save());
    expect(await screen.findByText('Profile TEST-assisted v4 created. 2 repositories moved to it.')).toBeInTheDocument();
    expect(api.createVersion).toHaveBeenCalledWith(expect.objectContaining({ id: 'TEST-profile', version: 4 }),
      [{ repositoryId: 'TEST-one', revision: 7 }, { repositoryId: 'TEST-two', revision: 4 }]);
    // The moved ones too are read again: somebody may have changed one since the answer was made.
    await waitFor(() => expect(api.policy).toHaveBeenCalledTimes(4));
    const table = screen.getByRole('table', { name: 'Profile versions' });
    expect(within(table).getByText('TEST-owner/TEST-one')).toBeInTheDocument();
    expect(within(table).queryByText(/still on/)).toBeNull();
  });
  it('hides the list and names no repository when the box is off', async () => {
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    fireEvent.click(await box());
    expect(list()).toBeNull();
    expect(screen.getByText('The repositories stay on their current versions.')).toBeInTheDocument();
    fireEvent.click(save());
    await waitFor(() => expect(api.createVersion).toHaveBeenCalledWith(expect.objectContaining({ version: 4 }), []));
    expect(await screen.findByText('Profile TEST-assisted v4 created.')).toBeInTheDocument();
  });
  it('has no box for a new profile, nor for one no repository uses', async () => {
    vi.mocked(api.policy).mockResolvedValue({ revision: 1, ceiling: null, mappings: {} });
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    expect(screen.queryByRole('checkbox')).toBeNull();
    fireEvent.change(screen.getByLabelText('Base profile', { selector: 'select' }), { target: { value: '' } });
    expect(screen.queryByRole('checkbox')).toBeNull();
    fireEvent.change(screen.getByLabelText('Profile name', { selector: 'input' }), { target: { value: 'TEST-new' } });
    fireEvent.click(save());
    await waitFor(() => expect(api.saveProfile).toHaveBeenCalledWith(expect.objectContaining({ name: 'TEST-new', version: 1 })));
    expect(api.createVersion).not.toHaveBeenCalled();
  });
  it('waits for every policy before it can be saved', async () => {
    let answer!: (policy: api.Policy) => void;
    vi.mocked(api.policy).mockImplementation(id => id === 'TEST-two' ? new Promise(resolve => { answer = resolve; }) : Promise.resolve(stored[id]));
    await openEditor();
    expect(await box()).toBeDisabled();
    expect(save()).toBeDisabled();
    expect(list()).toBeNull();
    expect(screen.getByText('Reading which repositories use this profile…')).toBeInTheDocument();
    await act(async () => answer(stored['TEST-two']));
    expect(save()).toBeEnabled();
    expect(within(list()!).getAllByRole('listitem')).toHaveLength(2);
  });
  it('creates only the version when a policy cannot be read, and names the repository', async () => {
    vi.mocked(api.policy).mockImplementation(async id => { if (id === 'TEST-two') throw new Error('TEST-outage'); return stored[id]; });
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    expect(await box()).toBeDisabled();
    expect(await box()).not.toBeChecked();
    expect(list()).toBeNull();
    expect(screen.getByText(/The policy of TEST-owner\/TEST-two could not be read/)).toBeInTheDocument();
    fireEvent.click(save());
    await waitFor(() => expect(api.createVersion).toHaveBeenCalledWith(expect.objectContaining({ version: 4 }), []));
  });
  it('keeps the panel and its values after a refusal, and reads the list again', async () => {
    vi.mocked(api.createVersion).mockRejectedValueOnce(new Error('400: Policy changed; reload it'));
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    fireEvent.change(screen.getByLabelText('Maximum calls per item', { selector: 'input' }), { target: { value: '21' } });
    vi.mocked(api.policy).mockImplementation(async id => id === 'TEST-two' ? { ...stored[id], revision: 5 } : stored[id]);
    fireEvent.click(save());
    expect(await screen.findByRole('alert')).toHaveTextContent('400: Policy changed; reload it');
    await waitFor(() => expect(api.policy).toHaveBeenCalledTimes(4));
    await waitFor(() => expect(save()).toBeEnabled());
    expect(screen.getByLabelText('Maximum calls per item', { selector: 'input' })).toHaveValue(21);
    fireEvent.click(save());
    await waitFor(() => expect(api.createVersion).toHaveBeenLastCalledWith(expect.objectContaining({ version: 4 }),
      [{ repositoryId: 'TEST-one', revision: 7 }, { repositoryId: 'TEST-two', revision: 5 }]));
  });
  it('shows a repository that began to use the profile meanwhile as still on the older version', async () => {
    vi.mocked(api.policy).mockImplementation(async id => id === 'TEST-two' ? { revision: 4, ceiling: null, mappings: {} } : stored[id]);
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    vi.mocked(api.policy).mockImplementation(async id => id === 'TEST-two' ? { revision: 5, ceiling: version(3), mappings: {} } : server[id]);
    fireEvent.click(save());
    expect(await screen.findByText('Profile TEST-assisted v4 created. 1 repository moved to it.')).toBeInTheDocument();
    expect(await screen.findByText('still on v3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Move to v4 of TEST-assisted' })).toBeInTheDocument();
  });
  it('cannot be saved while a repository that would move is hidden', async () => {
    vi.mocked(repositories.fetchRepositories).mockResolvedValue(six.map(repository));
    for (const id of six) server[id] = { revision: 1, ceiling: version(3), mappings: {} };
    await openEditor();
    const showAll = await screen.findByRole('button', { name: 'Show all 6' });
    expect(save()).toBeDisabled();
    // Without the move nothing is hidden, so the version alone may be saved.
    fireEvent.click(await box());
    expect(save()).toBeEnabled();
    fireEvent.click(await box());
    expect(save()).toBeDisabled();
    expect(showAll).not.toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Show all 6' }));
    expect(within(list()!).getAllByRole('listitem')).toHaveLength(6);
    expect(save()).toBeEnabled();
  });
  it('must be looked through again when the list changed after a refusal', async () => {
    vi.mocked(repositories.fetchRepositories).mockResolvedValue([...six, 'TEST-7'].map(repository));
    for (const id of six) server[id] = { revision: 1, ceiling: version(3), mappings: {} };
    server['TEST-7'] = { revision: 1, ceiling: null, mappings: {} };
    vi.mocked(api.createVersion).mockRejectedValueOnce(new Error('400: Policy changed; reload it'));
    await openEditor();
    fireEvent.click(await screen.findByRole('button', { name: 'Show all 6' }));
    server['TEST-7'] = { revision: 2, ceiling: version(3), mappings: {} };
    fireEvent.click(save());
    expect(await screen.findByRole('button', { name: 'Show all 7' })).toBeInTheDocument();
    expect(await box()).toBeChecked();
    expect(save()).toBeDisabled();
  });
  it('does not take a read that waits for the network as an answer', async () => {
    // The list of repositories answers, and the browser is offline before their policies are asked for.
    vi.mocked(repositories.fetchRepositories).mockImplementation(async () => { onlineManager.setOnline(false); return [repository('TEST-one')]; });
    await openEditor();
    expect(api.policy).not.toHaveBeenCalled();
    expect(save()).toBeDisabled();
    expect(screen.getByText('Reading which repositories use this profile…')).toBeInTheDocument();
    vi.mocked(repositories.fetchRepositories).mockResolvedValue([repository('TEST-one')]);
    act(() => onlineManager.setOnline(true));
    await waitFor(() => expect(save()).toBeEnabled());
    expect(within(list()!).getAllByRole('listitem')).toHaveLength(1);
  });
  it('says that a newer version exists, not that this one does, when the number was skipped', async () => {
    vi.mocked(api.createVersion).mockRejectedValueOnce(new Error('400: A newer version of this profile exists; reload it'));
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    vi.mocked(api.profiles).mockResolvedValue([version(2), version(3), version(5)]);
    fireEvent.click(save());
    expect(await screen.findByText(/^A version newer than v4 exists now/)).toBeInTheDocument();
    expect(screen.queryByText(/^v4 exists now/)).toBeNull();
  });
  it('leaves the box off when the policies can be read again after a failure', async () => {
    vi.mocked(api.policy).mockImplementation(async id => { if (id === 'TEST-two') throw new Error('TEST-outage'); return server[id]; });
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    vi.mocked(api.policy).mockImplementation(async id => server[id]);
    fireEvent.click(screen.getByRole('button', { name: 'Refresh profiles' }));
    await waitFor(() => expect(screen.getByRole('checkbox')).toBeEnabled());
    expect(await box()).not.toBeChecked();
    expect(screen.getByText('The repositories stay on their current versions.')).toBeInTheDocument();
    // Moving is still possible, when the operator asks for it.
    fireEvent.click(await box());
    expect(within(list()!).getAllByRole('listitem')).toHaveLength(2);
  });
  it('leaves the box off after a refused save that was to create the version only', async () => {
    vi.mocked(api.policy).mockImplementation(async id => { if (id === 'TEST-two') throw new Error('TEST-outage'); return stored[id]; });
    vi.mocked(api.createVersion).mockRejectedValueOnce(new Error('400: TEST-refusal'));
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    expect(await box()).not.toBeChecked();
    vi.mocked(api.policy).mockImplementation(async id => stored[id]);
    fireEvent.click(save());
    expect(await screen.findByText('400: TEST-refusal')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('checkbox')).toBeEnabled());
    expect(await box()).not.toBeChecked();
    fireEvent.click(save());
    await waitFor(() => expect(api.createVersion).toHaveBeenCalledTimes(2));
    expect(api.createVersion).toHaveBeenLastCalledWith(expect.objectContaining({ version: 4 }), []);
  });
  it('sends the same version again when the answer to a save was lost, and a new one only from a new base', async () => {
    vi.mocked(api.createVersion).mockRejectedValueOnce(new Error('TEST-lost answer'))
      .mockRejectedValueOnce(new Error('400: Profile name, precedence or version already exists'));
    await openEditor();
    await waitFor(() => expect(save()).toBeEnabled());
    vi.mocked(api.profiles).mockResolvedValue([version(2), version(3), version(4)]);
    fireEvent.click(save());
    expect(await screen.findByText(/^v4 exists now/)).toBeInTheDocument();
    await waitFor(() => expect(save()).toBeEnabled());
    fireEvent.click(save());
    expect(await screen.findByText(/already exists/)).toBeInTheDocument();
    expect(api.createVersion).toHaveBeenCalledTimes(2);
    expect(api.createVersion).toHaveBeenLastCalledWith(expect.objectContaining({ version: 4 }), expect.anything());
    await waitFor(() => expect(save()).toBeEnabled());
    fireEvent.change(screen.getByLabelText('Base profile', { selector: 'select' }), { target: { value: 'TEST-profile:4' } });
    expect(await box(5)).toBeInTheDocument();
    expect(screen.queryByText(/exists now/)).toBeNull();
  });
});
