import { describe, expect, it, vi } from 'vitest';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import * as api from '../api';
import type { ReviewPage, ReviewSummary } from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { reviewPage } from '../test/reviewPage';
import ReviewsList from './ReviewsList';

/**
 * Self-labelling fixture (TEST-* throughout): a review row can never be mistaken for a real one if
 * it leaks into a screenshot or a log.
 */
const summary = (over: Partial<ReviewSummary> = {}): ReviewSummary => ({
  id: 'review::TEST-WS/TEST-REPO#1',
  workspace: 'TEST-WS',
  slug: 'TEST-REPO',
  repo: 'TEST-REPO',
  pr: 1,
  title: 'TEST review',
  author: 'TEST-USER',
  authorId: 'TEST-1',
  branch: 'TEST-BRANCH',
  base: 'TEST-BASE',
  sha: 'TESTSHA00000',
  htmlUrl: 'https://example.invalid/pr/1',
  providerType: 'github',
  prState: 'OPEN',
  status: 'completed',
  stage: 6,
  findings: 0,
  blockerCount: 0,
  carriedOverFindings: 0,
  costMillicents: 0,
  model: '',
  llmType: '',
  updatedAt: '2026-08-09T00:00:00Z',
  unpricedCalls: 0,
  archivedAt: null,
  degraded: false,
  ...over,
});

/** The URL's query, shown so a test can read what the list wrote there. */
function Where() {
  return <output data-testid="where">{useLocation().search}</output>;
}

const where = () => screen.getByTestId('where').textContent;

/** The list at `url`, once the server's answer of `reviews` (and `over`) is on screen. */
async function renderList(reviews: ReviewSummary[], url = '/', over: Partial<ReviewPage> = {}) {
  const read = vi.spyOn(api, 'fetchReviewPage').mockResolvedValue(reviewPage(reviews, over));
  renderWithQuery(
    <MemoryRouter initialEntries={[url]}>
      <ReviewsList />
      <Where />
    </MemoryRouter>,
  );
  await waitFor(() => expect(screen.queryByText('Loading…')).not.toBeInTheDocument());
  return read;
}

const rowFor = (pr: number) => document.querySelector(`[data-id="review::TEST-WS/TEST-REPO#${pr}"]`) as HTMLElement;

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

describe('ReviewsList — a review paid by an API key and by a seat', () => {
  const bothWays = (over: Partial<ReviewSummary> = {}) => summary({
    model: 'TEST-SEAT-MODEL',
    costMillicents: 25_000,
    seatCost: { seatCalls: 1, apiCalls: 1, listCostMillicents: 69_000, unlistedSeatCalls: 0, unpricedApiCalls: 0 },
    payerModels: {
      api: { model: 'TEST-API-MODEL', llmType: 'anthropic' },
      seat: { model: 'TEST-SEAT-MODEL', llmType: 'openai' },
    },
    ...over,
  });
  const models = () => within(rowFor(1)).getAllByLabelText(/^Model: /).map((icon) => icon.getAttribute('aria-label'));
  const prices = () => [...rowFor(1).querySelectorAll('.cost')].map((cost) => [cost.textContent, cost.className]);

  it('shows both prices and both models, the API key first in each', async () => {
    await renderList([bothWays()]);

    expect(prices()).toEqual([['$0.250', 'cost cost-plain'], ['$0.690', 'cost cost-seat']]);
    expect(models()).toEqual(['Model: TEST-API-MODEL', 'Model: TEST-SEAT-MODEL']);
  });

  it('shows one icon when both payers ran the same model', async () => {
    const same = { model: 'TEST-SEAT-MODEL', llmType: 'openai' };
    await renderList([bothWays({ payerModels: { api: same, seat: same } })]);

    expect(models()).toEqual(['Model: TEST-SEAT-MODEL']);
  });

  it('keeps the newest model alone when an older server names no payers', async () => {
    await renderList([bothWays({ payerModels: undefined })]);

    expect(models()).toEqual(['Model: TEST-SEAT-MODEL']);
  });

  it('shows one price and one icon when only a seat paid', async () => {
    await renderList([bothWays({
      costMillicents: 0,
      seatCost: { seatCalls: 1, apiCalls: 0, listCostMillicents: 69_000, unlistedSeatCalls: 0, unpricedApiCalls: 0 },
      payerModels: { api: null, seat: { model: 'TEST-SEAT-MODEL', llmType: 'openai' } },
    })]);

    expect(prices()).toEqual([['$0.690', 'cost cost-seat']]);
    expect(models()).toEqual(['Model: TEST-SEAT-MODEL']);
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

describe('ReviewsList — pages from the server', () => {
  it("shows the server's rows, chip counts and tiles", async () => {
    await renderList([summary()], '/', {
      total: 9,
      counts: { all: 9, reviewing: 2, completed: 3, failed: 1, closed: 3 },
      tiles: { inFlight: 2, completedToday: 1, needsAttention: 4 },
    });

    expect(rowFor(1)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Completed 3' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Needs attention 1' })).toBeInTheDocument();
    expect(screen.getByText('In flight').nextElementSibling).toHaveTextContent('2');
    expect(screen.getByText('Completed · today').nextElementSibling).toHaveTextContent('1');
    expect(screen.getByText('Needs attention', { selector: '.k' }).nextElementSibling).toHaveTextContent('4');
    expect(screen.getByText('1–1 of 9')).toBeInTheDocument();
  });

  it("counts today from the viewer's local midnight", async () => {
    const read = await renderList([]);
    const midnight = new Date();
    midnight.setHours(0, 0, 0, 0);

    expect(read).toHaveBeenCalledWith(expect.objectContaining({ todayFrom: midnight.toISOString(), offset: 0, limit: 50 }));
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
