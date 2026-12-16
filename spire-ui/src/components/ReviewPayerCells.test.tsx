import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import * as api from '../api';
import type { ReviewSummary } from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { reviewPage } from '../test/reviewPage';
import { reviewSummary } from '../test/reviewSummary';
import ReviewsList from './ReviewsList';

const API_MODEL = { model: 'TEST-API-MODEL', modelId: 'TEST-API-MODEL', llmType: 'anthropic' };
const SEAT_MODEL = { model: 'TEST-SEAT-MODEL', modelId: 'TEST-SEAT-MODEL', llmType: 'openai' };
const BOTH_PRICES = [['$0.250', 'cost cost-plain'], ['$0.690', 'cost cost-seat']];

/** A review an API key and a seat both paid for, the seat last. */
const bothWays = (over: Partial<ReviewSummary> = {}) => reviewSummary({
  model: 'TEST-SEAT-MODEL',
  llmType: 'openai',
  costMillicents: 25_000,
  seatCost: { seatCalls: 1, apiCalls: 1, listCostMillicents: 69_000, unlistedSeatCalls: 0, unpricedApiCalls: 0 },
  payerModels: { api: API_MODEL, seat: SEAT_MODEL },
  ...over,
});

async function renderRow(review: ReviewSummary): Promise<HTMLElement> {
  vi.spyOn(api, 'fetchReviewPage').mockResolvedValue(reviewPage([review]));
  renderWithQuery(<MemoryRouter><ReviewsList /></MemoryRouter>);
  await waitFor(() => expect(screen.queryByText('Loading…')).not.toBeInTheDocument());
  return document.querySelector(`[data-id="${review.id}"]`) as HTMLElement;
}

/** Each icon's model and vendor class: the class names the vendor whose logo is drawn. */
const icons = (row: HTMLElement) =>
  [...row.querySelectorAll('.model-cell .llm-icon')].map((icon) => [icon.getAttribute('title'), icon.className]);
const prices = (row: HTMLElement) => [...row.querySelectorAll('.cost')].map((cost) => [cost.textContent, cost.className]);

describe('a review paid by an API key and by a seat', () => {
  it('shows both prices and both models with their vendors, the API key first in each', async () => {
    const row = await renderRow(bothWays());

    expect(prices(row)).toEqual(BOTH_PRICES);
    expect(icons(row)).toEqual([
      ['TEST-API-MODEL', 'llm-icon llm-anthropic'],
      ['TEST-SEAT-MODEL', 'llm-icon llm-openai'],
    ]);
  });

  it('shows one icon when an alias and its model paid', async () => {
    const alias = { ...SEAT_MODEL, model: 'TEST-SEAT-ALIAS' };
    const row = await renderRow(bothWays({ payerModels: { api: alias, seat: SEAT_MODEL } }));

    expect(icons(row)).toEqual([['TEST-SEAT-MODEL', 'llm-icon llm-openai']]);
  });

  it('keeps both prices and the newest model when an older server names no payers', async () => {
    const row = await renderRow(bothWays({ payerModels: undefined }));

    expect(prices(row)).toEqual(BOTH_PRICES);
    expect(icons(row)).toEqual([['TEST-SEAT-MODEL', 'llm-icon llm-openai']]);
    expect(row).toHaveAccessibleName(/API key spent a total of \$0\.250; Subscription seat used a total of \$0\.690 at API price, not spent/);
  });

  it('puts each model beside its own price, for the layout that hides the Model column', async () => {
    const lines = [...(await renderRow(bothWays())).querySelectorAll('.cost-line')];

    expect(lines.map((line) => [line.querySelector('.cost-mark .llm-icon')?.getAttribute('title'), line.textContent]))
      .toEqual([['TEST-API-MODEL', '$0.250'], ['TEST-SEAT-MODEL', '$0.690']]);
  });

  /** jsdom lays nothing out, so the breakpoint is read from the stylesheet. */
  it('stacks the icons in the Model column, and shows them by the prices exactly where that column is hidden', () => {
    const css = readFileSync(join(process.cwd(), 'src', 'index.css'), 'utf8');
    const [wide, narrow] = css.split(/@media \(max-width: 900px\) \{\s*\.app \{/);

    expect(wide).toMatch(/\.model-cell\s*\{[^}]*display:\s*flex;[^}]*flex-direction:\s*column/);
    expect(wide).toMatch(/\.cost-mark \{ display: none; \}/);
    expect(narrow).toMatch(/\.row \.model-cell,[^}]*\{ display: none; \}\s*\.cost-mark \{ display: inline-flex; \}/);
  });

  it('says in words what each price is, in the row name and on keyboard focus', async () => {
    const row = await renderRow(bothWays());
    const spent = 'API key spent a total of $0.250, latest model TEST-API-MODEL';
    const used = 'Subscription seat used a total of $0.690 at API price, not spent, latest model TEST-SEAT-MODEL';

    expect(row).toHaveAccessibleName(expect.stringContaining(`${spent}; ${used}`));
    expect(row.querySelector('.row-focus-summary')).toHaveTextContent(`${spent} · ${used}`);
  });

  it('says when a price is partial or unknown', async () => {
    const row = await renderRow(bothWays({
      seatCost: { seatCalls: 1, apiCalls: 2, listCostMillicents: 0, unlistedSeatCalls: 1, unpricedApiCalls: 1 },
    }));

    expect(row).toHaveAccessibleName(/API key spent a subtotal of about \$0\.250 for priced calls \(other calls have no price\), .*Subscription seat used an unknown amount/);
  });
});

describe('a review with one payer', () => {
  it('shows one price, one icon and no second sentence', async () => {
    const row = await renderRow(bothWays({
      costMillicents: 0,
      seatCost: { seatCalls: 1, apiCalls: 0, listCostMillicents: 69_000, unlistedSeatCalls: 0, unpricedApiCalls: 0 },
      payerModels: { api: null, seat: SEAT_MODEL },
    }));

    expect(prices(row)).toEqual([['$0.690', 'cost cost-seat']]);
    expect(icons(row)).toEqual([['TEST-SEAT-MODEL', 'llm-icon llm-openai']]);
    expect(row.querySelector('.cost-mark')).toBeNull();
    expect(row.textContent).not.toMatch(/API key spent/);
  });
});
