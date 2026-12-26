import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import * as api from './workPolicyApi';
import * as repositories from '../repositories/repositoriesApi';
import WorkPolicies from './WorkPolicies';
import { list, repository, server, six, stored, stubProfileApis, version } from './profileVersionsTestSetup';
import { queryWrapper } from '../../test/queryWrapper';

beforeEach(stubProfileApis);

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
  it('cannot be confirmed while a repository that would move is hidden', async () => {
    vi.mocked(repositories.fetchRepositories).mockResolvedValue(six.map(repository));
    for (const id of six) server[id] = { revision: 1, ceiling: version(2), mappings: {} };
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    fireEvent.click(await moveButton());
    const showAll = await screen.findByRole('button', { name: 'Show all 6' });
    expect(screen.getByRole('button', { name: 'Move repositories' })).toBeDisabled();
    fireEvent.click(showAll);
    expect(screen.getByRole('button', { name: 'Move repositories' })).toBeEnabled();
  });
  it('folds the list again when a re-read adds a repository to it', async () => {
    vi.mocked(repositories.fetchRepositories).mockResolvedValue([...six, 'TEST-7'].map(repository));
    for (const id of six) server[id] = { revision: 1, ceiling: version(2), mappings: {} };
    server['TEST-7'] = { revision: 1, ceiling: version(3), mappings: {} };
    vi.mocked(api.moveToVersion).mockRejectedValueOnce(new Error('400: Policy changed; reload it'));
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    fireEvent.click(await moveButton());
    fireEvent.click(await screen.findByRole('button', { name: 'Show all 6' }));
    server['TEST-7'] = { revision: 2, ceiling: version(2), mappings: {} };
    fireEvent.click(screen.getByRole('button', { name: 'Move repositories' }));
    const showAll = await screen.findByRole('button', { name: 'Show all 7' });
    expect(screen.getByRole('button', { name: 'Move repositories' })).toBeDisabled();
    fireEvent.click(showAll);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Move repositories' })).toBeEnabled());
  });
  it('keeps the list open when a re-read changes nothing in it', async () => {
    vi.mocked(repositories.fetchRepositories).mockResolvedValue(six.map(repository));
    for (const id of six) server[id] = { revision: 1, ceiling: version(2), mappings: {} };
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    fireEvent.click(await moveButton());
    fireEvent.click(await screen.findByRole('button', { name: 'Show all 6' }));
    fireEvent.click(screen.getByRole('button', { name: 'Refresh profiles' }));
    await waitFor(() => expect(api.policy).toHaveBeenCalledTimes(12));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Move repositories' })).toBeEnabled());
    expect(within(list()!).getAllByRole('listitem')).toHaveLength(6);
  });
  it('does not put a late answer over a policy that was read after it', async () => {
    let answer!: (result: api.VersionResult) => void;
    vi.mocked(api.moveToVersion).mockReturnValue(new Promise(resolve => { answer = resolve; }));
    const confirm = await openMove();
    fireEvent.click(confirm);
    // The move was stored as revision 8. Somebody then went back to v2 as revision 9, and that is read first.
    server['TEST-one'] = { revision: 9, ceiling: version(2), mappings: { 'TEST-later': version(2) } };
    fireEvent.click(screen.getByRole('button', { name: 'Refresh profiles' }));
    expect(await screen.findByText('ceiling · label TEST-later')).toBeInTheDocument();
    // The read that follows the answer never ends, so only the comparison can keep revision 9 on screen.
    vi.mocked(api.policy).mockReturnValue(new Promise(() => {}));
    await act(async () => answer({ profile: version(3), moved: [{ repositoryId: 'TEST-one', policy: { revision: 8, ceiling: version(3), mappings: {} } }] }));
    expect(screen.getByText('1 repository moved to TEST-assisted v3.')).toBeInTheDocument();
    expect(screen.getByText('ceiling · label TEST-later')).toBeInTheDocument();
    expect(screen.getByText('still on v2')).toBeInTheDocument();
  });
  it('is not offered when every repository uses the newest version', async () => {
    vi.mocked(api.policy).mockResolvedValue({ revision: 1, ceiling: version(3), mappings: {} });
    render(<WorkPolicies />, { wrapper: queryWrapper() });
    await screen.findByText('TEST-owner/TEST-two');
    expect(screen.queryByRole('button', { name: /^Move to/ })).toBeNull();
  });
});
