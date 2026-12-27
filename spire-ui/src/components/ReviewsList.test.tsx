import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { renderList, rowFor, where } from '../test/renderReviewsList';
import { reviewSummary as summary } from '../test/reviewSummary';

describe('ReviewsList — archived rows', () => {
  /**
   * Archived rows sit inline in the same table as live work, so the row itself has to say which it
   * is. Unmarked, a frozen review reads as a current one that simply stopped updating.
   */
  it('marks an archived row so it cannot be mistaken for live work', async () => {
    await renderList([summary({ archivedAt: '2026-08-09T01:00:00Z' })]);

    expect(within(rowFor(1)).getByText(/archived/i)).toBeInTheDocument();
  });

  /** The discriminating half: the marker must be the archival, not something every row carries. */
  it('leaves a live row unmarked', async () => {
    await renderList([summary()]);

    expect(within(rowFor(1)).queryByText(/archived/i)).not.toBeInTheDocument();
  });
});

describe('ReviewsList — the Show archived control', () => {
  /** Archived rows are a different request, not a different filter over the same rows; the URL keeps the choice. */
  it('asks the server for archived rows and keeps the choice in the URL', async () => {
    const read = await renderList([summary()], '/?page=2');

    fireEvent.click(screen.getByLabelText(/show archived/i));

    expect(where()).toBe('?archived=1');
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ includeArchived: true, offset: 0 })));
  });

  it('reflects the URL it opens on', async () => {
    await renderList([summary()], '/?archived=1');

    expect(screen.getByLabelText(/show archived/i)).toBeChecked();
  });
});

describe('ReviewsList — merged and closed pull requests', () => {
  it('asks for open pull requests only until the box is checked, and keeps the choice in the URL', async () => {
    const read = await renderList([summary()], '/?page=2');
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ openOnly: true }));

    fireEvent.click(screen.getByLabelText('Show merged and closed'));

    expect(where()).toBe('?closed=1');
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ openOnly: false, offset: 0 })));
  });

  it('offers them when no open pull request matches, and keeps the search', async () => {
    await renderList([], '/?q=784');

    fireEvent.click(screen.getByRole('button', { name: 'Look in merged and closed too' }));

    expect(where()).toBe('?q=784&closed=1');
    expect(await screen.findByText('No reviews match.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Look in merged and closed too' })).not.toBeInTheDocument();
  });

  it('restores every filter from the URL', async () => {
    const read = await renderList([summary()], '/?q=784&repo=github%3ATEST-WS%2FTEST-REPO&filter=failed&closed=1&archived=1');

    expect(screen.getByLabelText('Filter reviews')).toHaveValue('784');
    expect(screen.getByLabelText('Show merged and closed')).toBeChecked();
    expect(screen.getByLabelText('Show archived')).toBeChecked();
    expect(screen.getByRole('button', { name: /^Needs attention/ })).toHaveAttribute('aria-pressed', 'true');
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({
      q: '784', repo: 'github:TEST-WS/TEST-REPO', filter: 'failed', openOnly: false, includeArchived: true,
    }));
  });
});

describe('ReviewsList — pages from the server', () => {
  it("shows the server's rows and chip counts", async () => {
    await renderList([summary()], '/', {
      total: 9,
      counts: { all: 9, reviewing: 2, completed: 3, failed: 1, closed: 3 },
    });

    expect(rowFor(1)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Completed 3' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Needs attention 1' })).toBeInTheDocument();
    expect(screen.getByText('1–1 of 9')).toBeInTheDocument();
  });

  it('asks for the first page of a chip it is moved to', async () => {
    const read = await renderList([summary()], '/?page=2', { total: 60, offset: 50 });

    fireEvent.click(screen.getByRole('button', { name: /^Completed/ }));

    expect(where()).toBe('?filter=completed');
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ filter: 'completed', offset: 0 })));
  });

  it('sends the search once typing pauses', async () => {
    const read = await renderList([summary()]);

    fireEvent.change(screen.getByLabelText('Filter reviews'), { target: { value: 'TEST-repo' } });

    expect(read).not.toHaveBeenCalledWith(expect.objectContaining({ q: 'TEST-repo' }));
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ q: 'TEST-repo', offset: 0 })));
    expect(where()).toBe('?q=TEST-repo');
  });

  it('moves a page past the end back to the last page', async () => {
    const read = await renderList([], '/?page=3', { total: 60, offset: 100 });

    await waitFor(() => expect(where()).toBe('?page=2'));
    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 50 })));
  });

  it('keeps its rows on screen while the next page is read', async () => {
    const read = await renderList([summary()], '/', { total: 60 });
    read.mockReturnValue(new Promise(() => {}));

    fireEvent.click(screen.getByRole('button', { name: 'Next page' }));

    await waitFor(() => expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ offset: 50 })));
    expect(rowFor(1)).toBeInTheDocument();
  });
});

/**
 * A row is the list's one keyboard stop; its marks are not tab stops. So the row's own accessible name must carry the
 * words its icons and strips dropped (status, pull request state, responding, the findings split), for a keyboard or
 * screen-reader user who cannot hover. Enter opens the detail, where they are shown in full.
 */
describe('ReviewsList — the row names what its marks show', () => {
  it('names the status, the pull request state, the reply in progress and the findings split', async () => {
    await renderList([summary({ prState: 'MERGED', answering: true, findings: 3, carriedOverFindings: 1, blockerCount: 1 })]);

    const row = rowFor(1);
    expect(row).toHaveAttribute('role', 'button');
    expect(row).toHaveAccessibleName(/Changes/);
    expect(row).toHaveAccessibleName(/Responding to a reply…/);
    expect(row).toHaveAccessibleName(/Pull request merged/);
    expect(row).toHaveAccessibleName(/3 open: 2 new, 1 carried/);
    expect(row).toHaveAccessibleName(/Pipeline: done/);
    expect(row).toHaveAttribute('tabindex', '0');
    expect(row.querySelectorAll('[role="img"][tabindex]')).toHaveLength(0);
  });
});

/**
 * A sighted keyboard user cannot hover the marks, and the row, not each mark, is the tab stop. So the row carries one
 * line with the marks' words, which index.css shows only while the row has keyboard focus (`.row:focus-visible`).
 * The last cases apply index.css: the line's own rules, and its computed style around focus.
 */
describe('ReviewsList — the row shows its marks\' words on keyboard focus', () => {
  it('holds one line with every dropped word, hidden from assistive technology, and stays the only stop', async () => {
    await renderList([summary({ prState: 'MERGED', answering: true, findings: 3, carriedOverFindings: 1, blockerCount: 1 })]);

    const row = rowFor(1);
    row.focus();
    expect(document.activeElement).toBe(row);
    const line = row.querySelector('.row-focus-summary') as HTMLElement;
    expect(line).toHaveAttribute('aria-hidden', 'true');
    expect(line.textContent).toBe(
      'Changes · Responding to a reply… · Pull request merged · GitHub · Pipeline: done · 3 open: 2 new, 1 carried',
    );
    expect(line.querySelectorAll('[tabindex]')).toHaveLength(0);
  });

  it('says the full status word a short mark stands for, and no count where the cell is a dash', async () => {
    await renderList([summary({ status: 'skipped', providerType: '' })]);

    expect(rowFor(1).querySelector('.row-focus-summary')?.textContent).toBe(
      'Skipped: checks failed · Pull request open · Pipeline: skipped — checks failed',
    );
  });

  /**
   * The rules index.css gives the line, read from the parsed stylesheet: one reveal rule on the row's
   * `:focus-visible`, and no rule that clips, shrinks or hides it (as `.sr-only` would).
   */
  it('is revealed by one focus-visible rule, and no rule of the line clips or hides it', () => {
    const rules = withStylesheet((sheet) => lineRules(sheet.cssRules));

    const reveal = rules.filter((rule) => rule.selectorText === '.row:focus-visible .row-focus-summary');
    expect(reveal).toHaveLength(1);
    expect(reveal[0].style.display).toBe('block');
    for (const rule of rules) expectUnclipped(rule.style);
  });

  /**
   * With index.css applied, the line is hidden, shown while the row has focus, and hidden once focus leaves, and while
   * shown its computed style is neither clipped nor shrunk. jsdom 31 matches `:focus-visible` on any focus (it does
   * not tell a Tab from a click), so this proves the rule applies to the focused row, not that a click leaves it hidden.
   * jsdom keeps computed styles until the DOM changes; `styleOf` changes an attribute first so each read is fresh.
   */
  it('is shown, unclipped, by the applied stylesheet only while the row has focus', async () => {
    await renderList([summary({ answering: true, findings: 3, carriedOverFindings: 1 })]);
    withStylesheet(() => {
      const row = rowFor(1);
      const line = row.querySelector('.row-focus-summary') as HTMLElement;
      expect(row.tabIndex).toBe(0);
      expect(row).toHaveAttribute('role', 'button');
      expect(line).not.toHaveClass('sr-only');
      expect(styleOf(line).display).toBe('none');

      row.focus();
      expect(document.activeElement).toBe(row);
      expect(styleOf(line).display).toBe('block');
      expectUnclipped(styleOf(line));
      expect(line).toHaveTextContent('Responding to a reply… · Pull request open · GitHub · Pipeline: done');
      expect(line).toHaveTextContent('3 open: 2 new, 1 carried');

      row.blur();
      expect(styleOf(line).display).toBe('none');
    });
  });
});

function withStylesheet<T>(use: (sheet: CSSStyleSheet) => T): T {
  const element = document.createElement('style');
  element.textContent = readFileSync(join(process.cwd(), 'src', 'index.css'), 'utf8');
  document.head.append(element);
  try {
    return use(element.sheet as CSSStyleSheet);
  } finally {
    element.remove();
  }
}

/** Every style rule of the sheet that names the focus line, nested ones included. */
function lineRules(rules: CSSRuleList): CSSStyleRule[] {
  return Array.from(rules).flatMap((rule) => {
    if ('selectorText' in rule) {
      const styleRule = rule as CSSStyleRule;
      return styleRule.selectorText.includes('row-focus-summary') ? [styleRule] : [];
    }
    return 'cssRules' in rule ? lineRules((rule as CSSGroupingRule).cssRules) : [];
  });
}

/** What `.sr-only` and its kind do to hide text from sight: clip it, shrink it, take it out of flow, or hide it. */
function expectUnclipped(style: CSSStyleDeclaration): void {
  const value = (property: string) => style.getPropertyValue(property);
  expect(['', 'auto']).toContain(value('clip'));
  expect(['', 'none']).toContain(value('clip-path'));
  expect(['absolute', 'fixed']).not.toContain(value('position'));
  expect(['1px', '0px', '0']).not.toContain(value('width'));
  expect(['1px', '0px', '0']).not.toContain(value('height'));
  expect(['hidden', 'collapse']).not.toContain(value('visibility'));
  expect(value('overflow')).not.toBe('hidden');
}

let restyles = 0;

function styleOf(element: HTMLElement): CSSStyleDeclaration {
  document.body.setAttribute('data-restyle', String((restyles += 1)));
  return getComputedStyle(element);
}
