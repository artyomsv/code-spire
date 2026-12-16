import { screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { expect, vi } from 'vitest';
import * as api from '../api';
import type { ReviewPage, ReviewSummary } from '../api';
import ReviewsList from '../components/ReviewsList';
import { renderWithQuery } from './queryWrapper';
import { reviewPage } from './reviewPage';

/** The URL's query, shown so a test can read what the list wrote there. */
function Where() {
  return <output data-testid="where">{useLocation().search}</output>;
}

export const where = () => screen.getByTestId('where').textContent;

/** The list at `url`, once the server's answer of `reviews` (and `over`) is on screen. */
export async function renderList(reviews: ReviewSummary[], url = '/', over: Partial<ReviewPage> = {}) {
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

export const rowFor = (pr: number) => document.querySelector(`[data-id="review::TEST-WS/TEST-REPO#${pr}"]`) as HTMLElement;
