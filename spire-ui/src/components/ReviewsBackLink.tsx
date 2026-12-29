import { Link, useLocation } from 'react-router';

interface FromList {
  reviewsSearch: string;
}

/** What the reviews list hands to a review it opens: its own query. It is kept with the history entry, so a refresh keeps it. */
export function fromList(reviewsSearch: string): { state: FromList } {
  return { state: { reviewsSearch } };
}

/** Back to the reviews list with the filters it had; a review opened from anywhere else goes to the plain list. */
export default function ReviewsBackLink() {
  const state = useLocation().state as Partial<FromList> | null;
  return (
    <Link className="back" to={{ pathname: '/reviews', search: state?.reviewsSearch ?? '' }}>
      ← All reviews
    </Link>
  );
}
