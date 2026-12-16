import { fireEvent, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { renderList, rowFor, where } from '../test/renderReviewsList';
import { reviewSummary as summary } from '../test/reviewSummary';

describe('ReviewsList — one repository', () => {
  const web = { key: 'github:TEST-WS/TEST-web', providerType: 'github', workspace: 'TEST-WS', slug: 'TEST-web' };
  const api2 = { key: 'github:TEST-WS/TEST-api', providerType: 'github', workspace: 'TEST-WS', slug: 'TEST-api' };
  const menu = () => screen.getByRole('combobox', { name: 'Repository' });
  const choices = () => {
    fireEvent.click(menu());
    return screen.getAllByRole('option').map((o) => o.textContent);
  };

  it('asks the server for the chosen repository, from page 1, and keeps it in the URL', async () => {
    const read = await renderList([summary()], '/?page=2&filter=completed', { repositories: [api2, web] });

    expect(menu()).toHaveTextContent('All repositories');
    expect(choices()).toEqual(['All repositories', 'TEST-WS/TEST-api', 'TEST-WS/TEST-web']);
    fireEvent.click(screen.getByRole('option', { name: 'TEST-WS/TEST-web' }));

    expect(new URLSearchParams(where() ?? '').get('repo')).toBe(web.key);
    expect(new URLSearchParams(where() ?? '').get('page')).toBeNull();
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(
      expect.objectContaining({ repo: web.key, filter: 'completed', offset: 0 })));
    expect(menu()).toHaveTextContent('TEST-WS/TEST-web');

    fireEvent.click(menu());
    fireEvent.click(screen.getByRole('option', { name: 'All repositories' }));
    expect(where()).toBe('?filter=completed');
  });

  it('names the forge when two repositories share a name', async () => {
    await renderList([], '/', { repositories: [web, { ...web, key: 'gitlab:TEST-WS/TEST-web', providerType: 'gitlab' }] });

    expect(choices()).toEqual(['All repositories', 'TEST-WS/TEST-web · github', 'TEST-WS/TEST-web · gitlab']);
  });

  it('still shows a chosen repository the list no longer holds', async () => {
    await renderList([], '/?repo=github:TEST-WS/TEST-gone', { repositories: [web] });

    expect(menu()).toHaveTextContent('TEST-WS/TEST-gone');
  });

  it('draws a page from a server that names no repositories', async () => {
    await renderList([summary()], '/', { repositories: undefined });

    expect(rowFor(1)).toBeInTheDocument();
    expect(choices()).toEqual(['All repositories']);
  });
});

describe('ReviewsList — check numbers', () => {
  it('says how far the checks are in the row name and the focus line', async () => {
    await renderList([summary({ status: 'waiting_for_checks', checks: { done: 5, failed: 1, total: 9 } })]);

    const words = 'Waiting for checks: 4 of 9 passed, 1 failed';
    expect(rowFor(1)).toHaveAccessibleName(new RegExp(words));
    expect(rowFor(1).querySelector('.row-focus-summary')).toHaveTextContent(words);
  });
});
