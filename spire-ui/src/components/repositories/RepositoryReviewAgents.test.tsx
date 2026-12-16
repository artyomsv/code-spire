import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import * as accounts from '../../api';
import * as api from './repositoriesApi';
import RepositoryReviewAgents, { HARNESS_AGENTS_LINE } from './RepositoryReviewAgents';
import RepositorySettings from './RepositorySettings';
import { queryWrapper } from '../../test/queryWrapper';

const fields: api.RepositoryInput = {
  scmType: 'gitlab', forgeOrigin: 'https://forge.example.test', workspace: 'TEST-owner', slug: 'TEST-repo', enabled: true,
  reviewerAccountId: null, factoryAccountId: null, reviewerMayApprove: true, blockApprovalAt: 'BLOCKER', verdictLabels: false,
  reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null,
};

const repository: api.Repository = {
  id: 'TEST-repo-id', scmType: 'gitlab', forgeOrigin: 'https://forge.example.test', workspace: 'TEST-owner',
  slug: 'TEST-repo', enabled: true, revision: 3, reviewer: null, factory: null, reviewerMayApprove: true,
  blockApprovalAt: 'BLOCKER', verdictLabels: false, reviewLlmProviderId: null, reviewLlmModel: null, reviewHarness: null,
};

/** V130 "Review depth" and "When an agent fails": Economy and Post what finished by default, saved from Settings. */
describe('Review agents settings', () => {
  beforeEach(() => {
    vi.spyOn(accounts, 'fetchLlmProviders').mockResolvedValue([]);
    vi.spyOn(accounts, 'fetchLlmModels').mockResolvedValue([]);
    vi.spyOn(accounts, 'fetchLlmDefaultModel').mockResolvedValue({ provider: null, model: null });
    vi.spyOn(api, 'saveRepository').mockResolvedValue({ ...repository, reviewDepth: 'THOROUGH', revision: 4 });
  });

  it('savesTheDepth: a repository from an older server reads as Economy, and a new depth is saved', async () => {
    render(<RepositorySettings repository={repository} providers={[]} hidden={false} onSaved={vi.fn()} onState={vi.fn()} />,
      { wrapper: queryWrapper() });

    expect(screen.getByRole('combobox', { name: 'Review depth' })).toHaveValue('ECONOMY');
    expect(screen.getByRole('combobox', { name: 'When an agent fails' })).toHaveValue('POST_WHAT_FINISHED');
    fireEvent.change(screen.getByRole('combobox', { name: 'Review depth' }), { target: { value: 'THOROUGH' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(api.saveRepository).toHaveBeenCalledWith(
      expect.objectContaining({ reviewDepth: 'THOROUGH', agentFailure: 'POST_WHAT_FINISHED' }), repository));
  });

  it('a failure policy choice changes it', () => {
    const onChange = vi.fn();
    render(<RepositoryReviewAgents fields={fields} harness={false} onChange={onChange} />);

    fireEvent.change(screen.getByRole('combobox', { name: 'When an agent fails' }), { target: { value: 'FAIL_REVIEW' } });

    expect(onChange).toHaveBeenCalledWith({ agentFailure: 'FAIL_REVIEW' });
    expect(screen.queryByText(HARNESS_AGENTS_LINE)).not.toBeInTheDocument();
  });

  it('showsTheHarnessLine when the repository reviews on a harness', () => {
    render(<RepositoryReviewAgents fields={fields} harness={true} onChange={vi.fn()} />);

    expect(screen.getByText(HARNESS_AGENTS_LINE)).toBeInTheDocument();
  });
});
