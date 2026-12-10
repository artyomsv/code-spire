import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import * as accounts from '../../api';
import * as api from './repositoriesApi';
import RepositorySwitches from './RepositorySwitches';
import RepositorySettings from './RepositorySettings';
import { queryWrapper } from '../../test/queryWrapper';

const LABEL = 'Only Major and above block from round';

const fields = (majorBlocksFromRound?: number): api.RepositoryInput => ({
  scmType: 'github', forgeOrigin: 'https://forge.example.test', workspace: 'TEST-owner', slug: 'TEST-repo',
  enabled: true, reviewerAccountId: null, factoryAccountId: null, reviewerMayApprove: true, blockApprovalAt: 'MINOR',
  majorBlocksFromRound, verdictLabels: false, reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null,
});

const github: api.Repository = {
  id: 'TEST-repo-id', scmType: 'github', forgeOrigin: 'https://forge.example.test', workspace: 'TEST-owner',
  slug: 'TEST-repo', enabled: true, revision: 3, reviewer: null, factory: null, reviewerMayApprove: true,
  blockApprovalAt: 'MINOR', majorBlocksFromRound: 3, verdictLabels: false, reviewLlmProviderId: null,
  reviewLlmModel: null, reviewHarness: null,
};

/** V134 "Only Major and above block from round" (round-aware re-review): round 3 by default, Never and 2 to 6. */
describe('Only Major and above block from round', () => {
  beforeEach(() => {
    vi.spyOn(accounts, 'fetchLlmProviders').mockResolvedValue([]);
    vi.spyOn(accounts, 'fetchLlmModels').mockResolvedValue([]);
    vi.spyOn(accounts, 'fetchLlmDefaultModel').mockResolvedValue({ provider: null, model: null });
    vi.spyOn(api, 'saveRepository').mockResolvedValue({ ...github, majorBlocksFromRound: 0, revision: 4 });
  });

  it('shows the stored round and offers Never and rounds 2 to 6', () => {
    render(<RepositorySwitches fields={fields(3)} onChange={vi.fn()} />);

    const select = screen.getByRole("combobox", { name: LABEL }) as HTMLSelectElement;
    expect(select.selectedOptions[0].textContent).toBe('Round 3');
    expect(Array.from(select.options).map(option => option.textContent))
      .toEqual(['Never', 'Round 2', 'Round 3', 'Round 4', 'Round 5', 'Round 6']);
    expect(screen.getByText('From this round a finding below Major is still posted but does not hold the pull request.'))
      .toBeInTheDocument();
  });

  it('shows round 3 for a repository from an older server, which sends no field', () => {
    render(<RepositorySwitches fields={fields(undefined)} onChange={vi.fn()} />);

    expect((screen.getByRole("combobox", { name: LABEL }) as HTMLSelectElement).selectedOptions[0].textContent).toBe('Round 3');
  });

  it('sends the chosen round as a number', () => {
    const onChange = vi.fn();
    render(<RepositorySwitches fields={fields(3)} onChange={onChange} />);

    fireEvent.change(screen.getByRole("combobox", { name: LABEL }), { target: { value: '0' } });

    expect(onChange).toHaveBeenCalledWith({ majorBlocksFromRound: 0 });
  });

  it('is saved from the Settings tab', async () => {
    render(<RepositorySettings repository={github} providers={[]} hidden={false} onSaved={vi.fn()} onState={vi.fn()} />,
      { wrapper: queryWrapper() });

    fireEvent.change(screen.getByRole("combobox", { name: LABEL }), { target: { value: '0' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(api.saveRepository).toHaveBeenCalledWith(
      expect.objectContaining({ majorBlocksFromRound: 0 }), github));
  });
});
