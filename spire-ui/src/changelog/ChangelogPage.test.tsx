import { describe, expect, it, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import { renderWithQuery } from '../test/queryWrapper';
import ChangelogPage from './ChangelogPage';
import * as whatsNew from './whatsNew';
import type { ChangelogRelease } from './whatsNew';

const RELEASES: ChangelogRelease[] = [
  { version: '0.2.10', date: '1970-01-02', entries: [
    { type: 'fixed', headline: 'TEST fixed headline', refs: ['artyomsv/code-spire#1'] },
    { type: 'added', headline: 'TEST added headline', refs: [] },
  ] },
  { version: '0.2.9', date: '1970-01-01', entries: [] },
];

function renderWith(releases: ChangelogRelease[], onSeen?: (v: string) => void) {
  vi.spyOn(whatsNew, 'loadReleases').mockResolvedValue(releases);
  return renderWithQuery(<ChangelogPage onSeen={onSeen} />);
}

describe('ChangelogPage', () => {
  it('shows releases newest first with version and date', async () => {
    renderWith(RELEASES);
    const versions = await screen.findAllByRole('heading', { level: 2, name: /^0\.2\./ });
    expect(versions.map((h) => h.textContent)).toEqual(['0.2.10', '0.2.9']);
    expect(screen.getByText('1970-01-02')).toBeInTheDocument();
  });

  it('groups a release Added before Fixed', async () => {
    renderWith(RELEASES);
    await screen.findByText('TEST fixed headline');
    const groups = screen.getAllByRole('heading', { level: 3 }).map((h) => h.textContent);
    expect(groups).toEqual(['Added', 'Fixed']);
  });

  it('shows No releases recorded yet for an empty file', async () => {
    renderWith([]);
    expect(await screen.findByText('No releases recorded yet')).toBeInTheDocument();
  });

  it('a release with no entries reads No user-facing changes', async () => {
    renderWith(RELEASES);
    expect(await screen.findByText('No user-facing changes')).toBeInTheDocument();
  });

  it('a ref renders as its text and links to its GitHub issue', async () => {
    renderWith(RELEASES);
    const link = await screen.findByRole('link', { name: 'artyomsv/code-spire#1' });
    expect(link).toHaveAttribute('href', 'https://github.com/artyomsv/code-spire/issues/1');
  });

  it('calls onSeen with the newest version once', async () => {
    const onSeen = vi.fn();
    const { rerender } = renderWith(RELEASES, onSeen);
    await waitFor(() => expect(onSeen).toHaveBeenCalledWith('0.2.10'));
    rerender(<ChangelogPage onSeen={onSeen} />);
    expect(onSeen).toHaveBeenCalledTimes(1);
  });

  it('an empty file reports nothing seen', async () => {
    const onSeen = vi.fn();
    renderWith([], onSeen);
    await screen.findByText('No releases recorded yet');
    expect(onSeen).not.toHaveBeenCalled();
  });
});
