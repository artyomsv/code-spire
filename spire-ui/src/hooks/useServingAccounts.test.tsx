import { describe, it, expect, vi, beforeEach } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import * as api from '../api';
import { ownerOf, useServingAccounts } from './useServingAccounts';
import { renderWithQuery } from '../test/queryWrapper';

const repo = (over: Partial<api.WebhookRepoView>): api.WebhookRepoView => ({
  id: 'TEST-w1',
  providerType: 'github',
  scope: 'repo',
  target: 'TEST-acme/widgets',
  webhookKey: 'TEST-key',
  hasSecret: true,
  enabled: true,
  createdAt: '2026-09-07T00:00:00Z',
  repositoryId: over.target ?? 'TEST-acme',
  ...over,
});

const serving = (workspace: string): api.ServingAccounts => ({
  type: 'github',
  workspace,
  reviewer: { state: 'ok', id: 'TEST-r', name: 'TEST reviewer', botUsername: 'r', botAccountId: 'TEST-a' },
  factory: { state: 'missing', id: null, name: null, botUsername: null, botAccountId: null },
});

function Probe({ repos }: { repos: api.WebhookRepoView[] }) {
  const lookups = useServingAccounts(repos);
  return <pre data-testid="lookups">{JSON.stringify(lookups)}</pre>;
}

describe('ownerOf', () => {
  it('is the owner segment for a repository and the whole target for an organization', () => {
    expect(ownerOf({ scope: 'repo', target: 'TEST-acme/widgets' })).toBe('TEST-acme');
    expect(ownerOf({ scope: 'org', target: 'TEST-acme' })).toBe('TEST-acme');
  });
});

describe('useServingAccounts', () => {
  beforeEach(() => vi.restoreAllMocks());

  /** Two rows in one workspace ask once: the answer is per (forge, workspace), not per repository. */
  it('asks once per distinct repository even with multiple webhook kinds', async () => {
    const fetch = vi.spyOn(api, 'fetchServingAccounts').mockImplementation(async id => serving(id));
    const repos = [
      repo({ id: 'TEST-w1', target: 'TEST-acme/widgets', repositoryId: 'TEST-acme' }),
      repo({ id: 'TEST-w2', target: 'TEST-acme/widgets', repositoryId: 'TEST-acme' }),
      repo({ id: 'TEST-w3', scope: 'org', target: 'TEST-other' }),
    ];
    renderWithQuery(<Probe repos={repos} />);

    await waitFor(() => expect(JSON.parse(screen.getByTestId('lookups').textContent ?? '{}')).toHaveProperty(['TEST-other']));
    expect(fetch).toHaveBeenCalledTimes(2);
    expect(fetch).toHaveBeenCalledWith('TEST-acme');
    expect(fetch).toHaveBeenCalledWith('TEST-other');
    const lookups = JSON.parse(screen.getByTestId('lookups').textContent ?? '{}');
    expect(lookups['TEST-acme'].data.reviewer.state).toBe('ok');
  });

  /**
   * The effect's input is the SET of pairs, not the array carrying them. A caller that rebuilds its
   * array — a save, a delete, an inline literal — must not re-ask, and must not loop.
   */
  it('does not re-ask when the same rows arrive in a new array', async () => {
    const fetch = vi.spyOn(api, 'fetchServingAccounts').mockImplementation(async id => serving(id));
    const repos = [
      repo({ id: 'TEST-w1', target: 'TEST-acme/widgets', repositoryId: 'TEST-acme' }),
      repo({ id: 'TEST-w2', scope: 'org', target: 'TEST-other' }),
    ];
    const { rerender } = renderWithQuery(<Probe repos={repos} />);
    await waitFor(() => expect(fetch).toHaveBeenCalledTimes(2));

    rerender(<Probe repos={[...repos]} />);
    expect(fetch).toHaveBeenCalledTimes(2);

    // A genuinely new owner is asked — once. The owners already answered keep their answers: each has its own cache
    // entry, so a row added beside them does not send them back to "loading…".
    rerender(<Probe repos={[...repos, repo({ id: 'TEST-w3', target: 'TEST-third/thing', repositoryId: 'TEST-third' })]} />);
    await waitFor(() => expect(fetch).toHaveBeenCalledWith('TEST-third'));
    expect(fetch.mock.calls.filter(([ws]) => ws === 'TEST-third')).toHaveLength(1);
    expect(fetch).toHaveBeenCalledTimes(3);
  });

  it('keeps a failed lookup as an error, not as an empty answer', async () => {
    vi.spyOn(api, 'fetchServingAccounts').mockRejectedValue(new Error('Failed to load the accounts serving this workspace'));
    renderWithQuery(<Probe repos={[repo({})]} />);

    await waitFor(() => {
      const lookups = JSON.parse(screen.getByTestId('lookups').textContent ?? '{}');
      expect(lookups['TEST-acme'].error).toMatch(/failed to load/i);
    });
  });
});
