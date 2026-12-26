import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import * as api from './workPolicyApi';
import * as repositories from '../repositories/repositoriesApi';
import WorkPolicies from './WorkPolicies';
import { queryWrapper } from '../../test/queryWrapper';

const repository: repositories.Repository = { id: 'TEST-repository', scmType: 'github', forgeOrigin: 'https://github.example.test', workspace: 'TEST-owner', slug: 'TEST-repo', enabled: true, revision: 1, reviewer: null, factory: null, reviewerMayApprove: true, blockApprovalAt: 'BLOCKER', verdictLabels: false, reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null };
const profile: api.Profile = { id: 'TEST-profile', name: 'TEST-assisted', version: 3, precedence: 10,
  modes: { INTAKE: 'auto', SPEC: 'auto', PLAN: 'approve', BUILD: 'auto', VERIFY: 'auto', DELIVER: 'draft_pr', REVIEW: 'auto', LAND: 'approve' },
  limits: { gateTtlSeconds: 3600, maxRunsPerItem: 5, maxStepsPerPlan: 20, maxWallClockSeconds: 7200, maxCostMillicents: 2_000_000, maxCallsPerItem: 40, protectedPaths: ['TEST-sensitive/**'] } };
beforeEach(() => {
  openInfo = null;
  vi.spyOn(repositories, 'fetchRepositories').mockResolvedValue([repository]);
  vi.spyOn(api, 'profiles').mockResolvedValue([profile]);
  vi.spyOn(api, 'policy').mockResolvedValue({ revision: 7, ceiling: profile, mappings: { 'TEST-work': profile } });
  vi.spyOn(api, 'savePolicy').mockResolvedValue({ revision: 8, ceiling: profile, mappings: {} });
  vi.spyOn(api, 'saveProfile').mockResolvedValue({ ...profile, version: 4 });
  vi.spyOn(api, 'createVersion').mockResolvedValue({ profile: { ...profile, version: 4 }, moved: [] });
});
/** Save waits until every repository's policy was read. */
async function saveVersion() {
  const button = screen.getByRole('button', { name: 'Save as new version' });
  await waitFor(() => expect(button).toBeEnabled());
  fireEvent.click(button);
}
async function addProfile() {
  const button = await screen.findByRole('button', { name: 'Add profile' });
  await waitFor(() => expect(button).toBeEnabled());
  fireEvent.click(button);
}
/** A SettingField carries its explanation on an info control; focusing it reveals the tooltip. */
let openInfo: HTMLElement | null = null;
function hintOf(label: string, scope: string) {
  if (openInfo) fireEvent.blur(openInfo);
  const info = screen.getByRole('button', { name: `About ${label.toLowerCase()} — ${scope}` });
  fireEvent.focus(info);
  openInfo = info;
  return screen.getByRole('tooltip');
}
it('opens on visible profile versions with an Add action and no creation form', async () => {
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const table = await screen.findByRole('table', { name: 'Profile versions' });
  expect(within(table).getByRole('cell', { name: 'TEST-assisted' })).toBeInTheDocument();
  expect(within(table).getByRole('cell', { name: 'v3' })).toBeInTheDocument();
  expect(screen.queryByLabelText('Profile name', { selector: 'input,select,textarea' })).toBeNull();
  fireEvent.click(screen.getByRole('button', { name: 'Add profile' }));
  expect(screen.getByLabelText('Profile name', { selector: 'input,select,textarea' })).toHaveValue('');
});
it('shows a created profile immediately in the list and confirms its version', async () => {
  vi.mocked(api.profiles).mockResolvedValue([]);
  vi.mocked(api.saveProfile).mockResolvedValue({ ...profile, name: 'TEST-visible profile', version: 1 });
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  expect(await screen.findByText('No profiles yet')).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Add profile' }));
  fireEvent.change(screen.getByLabelText('Profile name', { selector: 'input,select,textarea' }), { target: { value: 'TEST-visible profile' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save as new version' }));
  const table = await screen.findByRole('table', { name: 'Profile versions' });
  expect(within(table).getByRole('cell', { name: 'TEST-visible profile' })).toBeInTheDocument();
  expect(within(table).getByRole('cell', { name: 'v1' })).toBeInTheDocument();
  expect(screen.getByRole('status')).toHaveTextContent('Profile TEST-visible profile v1 created.');
  expect(screen.queryByLabelText('Profile name', { selector: 'input,select,textarea' })).toBeNull();
});
it('opens an existing version from its row and locks every control during save', async () => {
  let finish!: (value: api.VersionResult) => void;
  vi.mocked(api.createVersion).mockReturnValue(new Promise(resolve => { finish = resolve; }));
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  fireEvent.click(await screen.findByRole('button', { name: 'New version of TEST-assisted v3' }));
  expect(screen.getByLabelText('Base profile', { selector: 'input,select,textarea' })).toHaveValue('TEST-profile:3');
  const group = screen.getByRole('group', { name: 'New version of TEST-assisted v3' });
  await saveVersion();
  for (const control of group.querySelectorAll('input,select,textarea,button')) expect(control).toBeDisabled();
  expect(screen.getByRole('button', { name: 'Saving…' })).toBeDisabled();
  expect(api.createVersion).toHaveBeenCalledTimes(1);
  await act(async () => finish({ profile: { ...profile, version: 4 }, moved: [] }));
  expect(within(screen.getByRole('table', { name: 'Profile versions' })).getByRole('cell', { name: 'v4' })).toBeInTheDocument();
});
it('marks required and optional profile fields and provides their help', async () => {
  render(<WorkPolicies />, { wrapper: queryWrapper() }); await addProfile();
  // The editor renders in the shared side panel, not inline beside the list it changes.
  expect(screen.getByRole('group', { name: 'Add profile' })).toHaveClass('panel-form');
  expect(hintOf('Profile name', 'profile')).toHaveTextContent('Required.');
  expect(hintOf('Base profile', 'profile')).toHaveTextContent('Optional.');
  expect(hintOf('verify mode', 'phase modes')).toHaveTextContent('Production verification is unavailable until M4.');
  expect(hintOf('land mode', 'phase modes')).toHaveTextContent('Production landing is unavailable until M4.');
});
it('creates a new immutable version with the full vector and limits', async () => {
  render(<WorkPolicies />, { wrapper: queryWrapper() });await addProfile();fireEvent.change(await screen.findByLabelText('Base profile', { selector: 'input,select,textarea' }), { target: { value: 'TEST-profile:3' } });
  expect(screen.getByLabelText('Profile name', { selector: 'input,select,textarea' })).toHaveAttribute('readonly');expect(screen.getByLabelText('Precedence', { selector: 'input,select,textarea' })).toHaveAttribute('readonly');
  fireEvent.change(screen.getByLabelText('plan mode', { selector: 'input,select,textarea' }), { target: { value: 'off' } });
  fireEvent.change(screen.getByLabelText('Maximum calls per item', { selector: 'input,select,textarea' }), { target: { value: '21' } });
  await saveVersion();
  await waitFor(() => expect(api.createVersion).toHaveBeenCalledWith({ ...profile, version: 4, modes: { ...profile.modes, PLAN: 'off' }, limits: { ...profile.limits, maxCallsPerItem: 21 } },
    [{ repositoryId: repository.id, revision: 7 }]));
  expect(api.saveProfile).not.toHaveBeenCalled();
});
it('names the repositories that pin each version, as ceiling and by label', async () => {
  vi.mocked(repositories.fetchRepositories).mockResolvedValue([repository, { ...repository, id: 'TEST-other', slug: 'TEST-other' }]);
  vi.mocked(api.policy).mockImplementation(async (id): Promise<api.Policy> => id === repository.id
    ? { revision: 7, ceiling: profile, mappings: { 'TEST-work': profile } }
    : { revision: 2, ceiling: null, mappings: {} });
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const row = within(await screen.findByRole('table', { name: 'Profile versions' })).getAllByRole('row')[1];
  expect(await within(row).findByText('TEST-owner/TEST-repo')).toBeInTheDocument();
  expect(within(row).getByText('ceiling · label TEST-work')).toBeInTheDocument();
  // A repository that pins nothing is not listed as a user.
  expect(within(row).queryByText('TEST-owner/TEST-other')).toBeNull();
});
it('names a repository whose policy could not be read, with no panel open', async () => {
  vi.mocked(repositories.fetchRepositories).mockResolvedValue([repository, { ...repository, id: 'TEST-other', slug: 'TEST-other' }]);
  vi.mocked(api.policy).mockImplementation(async (id): Promise<api.Policy> => {
    if (id === 'TEST-other') throw new Error('TEST-outage');
    return { revision: 7, ceiling: profile, mappings: {} };
  });
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  expect(await screen.findByText(/^Used by is not complete: TEST-owner\/TEST-other could not be read\./)).toBeInTheDocument();
  expect(screen.getByRole('table', { name: 'Profile versions' })).toBeInTheDocument();
});
it('shows one row per profile and says who is still on an older version', async () => {
  vi.mocked(api.profiles).mockResolvedValue([{ ...profile, version: 2 }, profile, { ...profile, version: 4 }]);
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const table = await screen.findByRole('table', { name: 'Profile versions' });
  expect(within(table).getAllByRole('row')).toHaveLength(2);
  const current = within(table).getAllByRole('row')[1];
  expect(within(current).getByText('v4')).toBeInTheDocument();
  expect(await within(current).findByText('TEST-owner/TEST-repo')).toBeInTheDocument();
  expect(within(current).getByText('still on v3')).toBeInTheDocument();
});
it('opens the older versions of one profile under its row, newest first, each with who uses it', async () => {
  vi.mocked(api.profiles).mockResolvedValue([{ ...profile, version: 2 }, profile, { ...profile, version: 4 },
    { ...profile, id: 'TEST-other-profile', name: 'TEST-other', version: 1, precedence: 20 }]);
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const table = await screen.findByRole('table', { name: 'Profile versions' });
  await within(table).findByText('TEST-owner/TEST-repo');
  // A profile with one version has nothing to open.
  expect(within(table).queryByRole('button', { name: /older versions? of TEST-other/ })).toBeNull();
  const toggle = within(table).getByRole('button', { name: '2 older versions of TEST-assisted' });
  expect(toggle).toHaveAttribute('aria-expanded', 'false');
  fireEvent.click(toggle);
  expect(toggle).toHaveAttribute('aria-expanded', 'true');
  const rows = within(table).getAllByRole('row').slice(1);
  expect(rows).toHaveLength(4);
  expect(within(rows[1]).getByText('v3')).toBeInTheDocument();
  expect(within(rows[1]).getByText('TEST-owner/TEST-repo')).toBeInTheDocument();
  expect(within(rows[2]).getByText('v2')).toBeInTheDocument();
  expect(within(rows[2]).getByText('—')).toBeInTheDocument();
  fireEvent.click(within(rows[2]).getByRole('button', { name: 'New version of TEST-assisted v2' }));
  // The older version the panel was opened from is offered beside the newest one; the other older one is not.
  const base = screen.getByLabelText('Base profile', { selector: 'select' });
  expect(base).toHaveValue('TEST-profile:2');
  expect(within(base).getAllByRole('option').map(option => option.textContent)).toEqual(
    ['New profile', 'TEST-assisted v4', 'TEST-assisted v2 (older)', 'TEST-other v1']);
  expect(await screen.findByRole('checkbox', { name: 'Use v5 in the repositories that use this profile' })).toBeInTheDocument();
});
it('files a slow repository policy under the repository it was asked about', async () => {
  vi.mocked(repositories.fetchRepositories).mockResolvedValue([repository, { ...repository, id: 'TEST-other', slug: 'TEST-other' }]);
  let resolve!: (policy: api.Policy) => void;
  vi.mocked(api.policy).mockReturnValueOnce(new Promise(done => { resolve = done; })).mockResolvedValue({ revision: 4, ceiling: profile, mappings: {} });
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const row = within(await screen.findByRole('table', { name: 'Profile versions' })).getAllByRole('row')[1];
  // The second repository answered first; the first is still outstanding.
  expect(await within(row).findByText('TEST-owner/TEST-other')).toBeInTheDocument();
  expect(within(row).queryByText('TEST-owner/TEST-repo')).toBeNull();
  await act(async () => { resolve({ revision: 9, ceiling: null, mappings: { 'TEST-late': profile } }); });
  const uses = (repo: string) => within(row).getByText(repo).parentElement!.querySelector('.prov-sub');
  expect(uses('TEST-owner/TEST-repo')).toHaveTextContent('label TEST-late');
  // The late answer must not have reached the repository that never asked for it.
  expect(uses('TEST-owner/TEST-other')).toHaveTextContent(/^ceiling$/);
});

// Step 6: Refresh used to empty every repository's policy first, so "Used by" showed nothing until each answered.
it('keeps who uses a profile on screen while Refresh reads again', async () => {
  render(<WorkPolicies />, { wrapper: queryWrapper() });
  const table = await screen.findByRole('table', { name: 'Profile versions' });
  expect(await within(table).findByText('TEST-owner/TEST-repo')).toBeInTheDocument();
  let resolve!: (policy: api.Policy) => void;
  vi.mocked(api.policy).mockReturnValueOnce(new Promise(done => { resolve = done; }));
  fireEvent.click(screen.getByRole('button', { name: 'Refresh profiles' }));
  await waitFor(() => expect(api.policy).toHaveBeenCalledTimes(2));
  expect(within(screen.getByRole('table', { name: 'Profile versions' })).getByText('TEST-owner/TEST-repo')).toBeInTheDocument();
  await act(async () => { resolve({ revision: 7, ceiling: profile, mappings: {} }); });
  expect(api.profiles).toHaveBeenCalledTimes(2);
});
