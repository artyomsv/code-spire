import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { act } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from './workPolicyApi';
import * as repositories from '../repositories/repositoriesApi';
import WorkPolicies from './WorkPolicies';
import { queryWrapper } from '../../test/queryWrapper';

const repository = (id: string): repositories.Repository => ({ id, scmType: 'github', forgeOrigin: 'https://github.example.test', workspace: 'TEST-owner', slug: id,
  enabled: true, revision: 1, reviewer: null, factory: null, reviewerMayApprove: true, blockApprovalAt: 'BLOCKER', verdictLabels: false,
  reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null });
const version = (number: number): api.Profile => ({ id: 'TEST-profile', name: 'TEST-assisted', version: number, precedence: 10,
  modes: { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' },
  limits: { gateTtlSeconds: 3600, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: [] } });
/** Repository one uses v2 as its ceiling and v3 under a label; repository two uses v3. */
const stored: Record<string, api.Policy> = {
  'TEST-one': { revision: 7, ceiling: version(2), mappings: { 'TEST-work': version(3) } },
  'TEST-two': { revision: 4, ceiling: version(3), mappings: {} },
};
const box = (number = 4) => screen.findByRole('checkbox', { name: `Use v${number} in the repositories that use this profile` });
const list = () => screen.queryByRole('list', { name: 'Repositories that will change' });
const save = () => screen.getByRole('button', { name: 'Save as new version' });
async function openEditor() {
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'New version of TEST-assisted v3' }));
}

beforeEach(() => {
  vi.spyOn(repositories, 'fetchRepositories').mockResolvedValue([repository('TEST-one'), repository('TEST-two')]);
  vi.spyOn(api, 'profiles').mockResolvedValue([version(2), version(3)]);
  vi.spyOn(api, 'policy').mockImplementation(async id => stored[id]);
  vi.spyOn(api, 'saveProfile').mockImplementation(async profile => profile);
  vi.spyOn(api, 'createVersion').mockImplementation(async (profile, targets) => ({ profile,
    moved: targets.map(({ repositoryId, revision }) => ({ repositoryId, policy: { revision: revision + 1, ceiling: profile, mappings: {} } })) }));
  vi.spyOn(api, 'moveToVersion').mockImplementation(async (_id, number, targets) => ({ profile: version(number),
    moved: targets.map(({ repositoryId, revision }) => ({ repositoryId, policy: { revision: revision + 1, ceiling: version(number), mappings: {} } })) }));
});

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
    // From the answer alone: no policy was read again.
    expect(api.policy).toHaveBeenCalledTimes(2);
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
    vi.mocked(api.policy).mockImplementation(async id => id === 'TEST-two' ? { revision: 5, ceiling: version(3), mappings: {} } : stored[id]);
    fireEvent.click(save());
    expect(await screen.findByText('Profile TEST-assisted v4 created. 1 repository moved to it.')).toBeInTheDocument();
    expect(await screen.findByText('still on v3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Move to v4 of TEST-assisted' })).toBeInTheDocument();
    // The moved repository is shown from the answer; only the other one was read again.
    expect(api.policy).toHaveBeenCalledTimes(3);
    expect(api.policy).toHaveBeenLastCalledWith('TEST-two');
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

describe('Move to the newest version', () => {
  const moveButton = () => screen.findByRole('button', { name: 'Move to v3 of TEST-assisted' });
  async function openMove() {
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    fireEvent.click(await moveButton());
    const confirm = screen.getByRole('button', { name: 'Move repositories' });
    await waitFor(() => expect(confirm).toBeEnabled());
    return confirm;
  }
  it('confirms and moves only the repositories that are behind', async () => {
    const confirm = await openMove();
    expect(within(list()!).getAllByRole('listitem').map(line => line.textContent)).toEqual(['TEST-owner/TEST-oneceilingv2 → v3']);
    fireEvent.click(confirm);
    expect(await screen.findByText('1 repository moved to TEST-assisted v3.')).toBeInTheDocument();
    expect(api.moveToVersion).toHaveBeenCalledWith('TEST-profile', 3, [{ repositoryId: 'TEST-one', revision: 7 }]);
    expect(screen.queryByRole('button', { name: 'Move to v3 of TEST-assisted' })).toBeNull();
    expect(screen.queryByText(/still on/)).toBeNull();
  });
  it('keeps the panel after a refusal and shows what is stored now', async () => {
    vi.mocked(api.moveToVersion).mockRejectedValueOnce(new Error('400: Policy changed; reload it'));
    const confirm = await openMove();
    vi.mocked(api.policy).mockImplementation(async id => id === 'TEST-one' ? { revision: 8, ceiling: version(3), mappings: {} } : stored[id]);
    fireEvent.click(confirm);
    expect(await screen.findByRole('alert')).toHaveTextContent('Policy changed; reload it');
    expect(await screen.findByText(/No repository is on an older version/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Move repositories' })).toBeDisabled();
  });
  it('is not offered when every repository uses the newest version', async () => {
    vi.mocked(api.policy).mockResolvedValue({ revision: 1, ceiling: version(3), mappings: {} });
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    await screen.findByText('TEST-owner/TEST-two');
    expect(screen.queryByRole('button', { name: /^Move to/ })).toBeNull();
  });
});
