import { beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest';
import { fireEvent, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { renderWithQuery } from '../test/queryWrapper';
import * as api from '../api';
import type { Me } from '../session';
import WhatsNewDialog from './WhatsNewDialog';
import * as whatsNew from './whatsNew';
import type { ChangelogEntry, ChangelogRelease } from './whatsNew';

const fixed = (headline: string): ChangelogEntry => ({ type: 'fixed', headline, refs: [] });

const RELEASES: ChangelogRelease[] = [
  { version: '0.2.18', date: '1970-01-03', entries: [fixed('TEST newest fix'), { type: 'added', headline: 'TEST added', refs: [] }] },
  { version: '0.2.17', date: '1970-01-02', entries: [fixed('TEST middle fix')] },
  { version: '0.2.16', date: '1970-01-01', entries: [fixed('TEST seen fix')] },
];

const signedIn = (seen: string | null | undefined): Me => ({
  authEnabled: true, authenticated: true, user: 'TEST-operator', roles: ['spire-viewer'], changelogSeenVersion: seen,
});

let mark: MockInstance<typeof api.markChangelogSeen>;

function renderDialog(me: Me | null, { path = '/', releases = RELEASES } = {}) {
  vi.spyOn(whatsNew, 'loadReleases').mockResolvedValue(releases);
  return renderWithQuery(
    <MemoryRouter initialEntries={[path]}>
      <button type="button">TEST page button</button>
      <WhatsNewDialog me={me} />
    </MemoryRouter>,
  );
}

beforeEach(() => {
  mark = vi.spyOn(api, 'markChangelogSeen').mockResolvedValue(undefined);
});

describe('WhatsNewDialog', () => {
  it('empty marker sends the PUT and shows nothing', async () => {
    renderDialog(signedIn(''));
    await waitFor(() => expect(mark).toHaveBeenCalledWith('0.2.18'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('seen equals newest shows nothing and sends nothing', async () => {
    renderDialog(signedIn('0.2.18'));
    await waitFor(() => expect(whatsNew.loadReleases).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).not.toHaveBeenCalled();
  });

  it('newer releases open the dialog with the range line', async () => {
    renderDialog(signedIn('0.2.16'));
    const dialog = await screen.findByRole('dialog', { name: "What's new" });
    expect(dialog).toHaveTextContent('0.2.16 → 0.2.18 · 2 releases');
    expect(dialog).toHaveTextContent('TEST newest fix');
    expect(dialog).toHaveTextContent('TEST middle fix');
    expect(dialog).not.toHaveTextContent('TEST seen fix');
    expect(screen.getAllByRole('heading', { level: 4 }).map((h) => h.textContent)).toEqual(['Added', 'Fixed']);
    expect(mark).not.toHaveBeenCalled();
  });

  it('is drawn on the body, not inside the top bar that would misplace its fixed overlay', async () => {
    vi.spyOn(whatsNew, 'loadReleases').mockResolvedValue(RELEASES);
    renderWithQuery(
      <MemoryRouter>
        <header className="topbar"><WhatsNewDialog me={signedIn('0.2.16')} /></header>
      </MemoryRouter>,
    );
    const dialog = await screen.findByRole('dialog', { name: "What's new" });
    expect(dialog.closest('.topbar')).toBeNull();
    expect(dialog.closest('.modal-overlay')?.parentElement).toBe(document.body);
  });

  it('not shown on /changelog', async () => {
    renderDialog(signedIn('0.2.16'), { path: '/changelog' });
    await waitFor(() => expect(whatsNew.loadReleases).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });

  it('noDialogWhenAuthDisabled', async () => {
    renderDialog({ authEnabled: false, authenticated: false, user: '', roles: [], changelogSeenVersion: '' });
    await waitFor(() => expect(whatsNew.loadReleases).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).not.toHaveBeenCalled();
  });

  it('an older backend with no marker shows nothing and sends nothing', async () => {
    renderDialog(signedIn(undefined));
    await waitFor(() => expect(whatsNew.loadReleases).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).not.toHaveBeenCalled();
  });

  it('an unreadable marker shows nothing and sends nothing', async () => {
    renderDialog(signedIn(null));
    await waitFor(() => expect(whatsNew.loadReleases).toHaveBeenCalled());
    await new Promise((r) => setTimeout(r, 0));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).not.toHaveBeenCalled();
  });

  it('Got it closes it and sends the PUT with the newest version', async () => {
    renderDialog(signedIn('0.2.16'));
    fireEvent.click(await screen.findByRole('button', { name: 'Got it' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).toHaveBeenCalledWith('0.2.18');
  });

  it('Esc closes it and sends the PUT with the newest version', async () => {
    renderDialog(signedIn('0.2.16'));
    fireEvent.keyDown(await screen.findByRole('dialog'), { key: 'Escape' });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).toHaveBeenCalledWith('0.2.18');
  });

  it('the close icon closes it and sends the PUT with the newest version', async () => {
    renderDialog(signedIn('0.2.16'));
    fireEvent.click(await screen.findByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).toHaveBeenCalledWith('0.2.18');
  });

  it('All changes closes it, links to /changelog and sends the PUT', async () => {
    renderDialog(signedIn('0.2.16'));
    const link = await screen.findByRole('link', { name: 'All changes' });
    expect(link).toHaveAttribute('href', '/changelog');
    fireEvent.click(link);
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(mark).toHaveBeenCalledWith('0.2.18');
  });

  it('an overlay click does not close it', async () => {
    renderDialog(signedIn('0.2.16'));
    await screen.findByRole('dialog');
    fireEvent.click(document.querySelector('.modal-overlay') as HTMLElement);
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(mark).not.toHaveBeenCalled();
  });

  it('focus moves to Got it, Tab stays inside, and focus returns on close', async () => {
    renderDialog(signedIn('0.2.16'));
    const pageButton = screen.getByRole('button', { name: 'TEST page button' });
    pageButton.focus();
    const gotIt = await screen.findByRole('button', { name: 'Got it' });
    await waitFor(() => expect(gotIt).toHaveFocus());

    fireEvent.keyDown(gotIt, { key: 'Tab' });
    expect(screen.getByRole('button', { name: 'Close' })).toHaveFocus();
    fireEvent.keyDown(screen.getByRole('button', { name: 'Close' }), { key: 'Tab', shiftKey: true });
    expect(gotIt).toHaveFocus();

    fireEvent.click(gotIt);
    expect(pageButton).toHaveFocus();
  });

  it('a group shows at most 8 lines then and N more', async () => {
    const many = Array.from({ length: 11 }, (_, i) => fixed(`TEST fix ${i}`));
    renderDialog(signedIn('0.2.17'), { releases: [{ version: '0.2.18', date: '1970-01-03', entries: many }, RELEASES[1]] });
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveTextContent('TEST fix 7');
    expect(dialog).not.toHaveTextContent('TEST fix 8');
    expect(dialog).toHaveTextContent('and 3 more');
  });

  it('a failed PUT is swallowed, so closing never shows an error', async () => {
    mark.mockRestore();
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('TEST failure')));
    try {
      await expect(api.markChangelogSeen('0.2.18')).resolves.toBeUndefined();
    } finally {
      vi.unstubAllGlobals();
    }
  });
});
