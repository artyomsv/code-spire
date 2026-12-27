import { fireEvent, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { expect, it, vi } from 'vitest';
import * as api from '../api';
import { renderWithQuery } from '../test/queryWrapper';
import { reviewPage } from '../test/reviewPage';
import { reviewSummary } from '../test/reviewSummary';
import ReviewsBackLink from './ReviewsBackLink';
import ReviewsList from './ReviewsList';

function renderAt(url: string) {
  vi.spyOn(api, 'fetchReviewPage').mockResolvedValue(reviewPage([reviewSummary()]));
  renderWithQuery(
    <MemoryRouter initialEntries={[url]}>
      <Routes>
        <Route path="/reviews" element={<ReviewsList />} />
        <Route path="/r/:workspace/:slug/:pr" element={<ReviewsBackLink />} />
      </Routes>
    </MemoryRouter>,
  );
}

it('returns to the list with the filters it was opened from', async () => {
  renderAt('/reviews?q=TEST&closed=1');

  fireEvent.click(await screen.findByText('#1'));

  expect(screen.getByRole('link', { name: '← All reviews' })).toHaveAttribute('href', '/reviews?q=TEST&closed=1');
});

it('returns to the query of the row on screen while another one is still read', async () => {
  renderAt('/reviews?closed=1');
  await screen.findByText('#1');
  vi.mocked(api.fetchReviewPage).mockReturnValue(new Promise(() => {}));

  fireEvent.click(screen.getByLabelText('Show merged and closed'));
  fireEvent.click(screen.getByText('#1'));

  expect(screen.getByRole('link', { name: '← All reviews' })).toHaveAttribute('href', '/reviews?closed=1');
});

it('goes to the plain list from a review opened by its own address', () => {
  renderAt('/r/TEST-WS/TEST-REPO/1');

  expect(screen.getByRole('link', { name: '← All reviews' })).toHaveAttribute('href', '/reviews');
});
