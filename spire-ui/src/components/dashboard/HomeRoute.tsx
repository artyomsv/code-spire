import { Navigate, useLocation } from 'react-router';
import Dashboard from './Dashboard';

/** The keys the reviews list kept in the address while it lived at `/` (useListParams). */
const REVIEW_LIST_KEYS = ['filter', 'q', 'page', 'archived'] as const;

/**
 * The start page. Reviews lived at `/` until 2026-12-10, so a saved or shared review-list link (`#/?filter=failed`)
 * still opens the reviews list with its filters; any other `/` is the dashboard.
 */
export default function HomeRoute() {
  const { search } = useLocation();
  const params = new URLSearchParams(search);
  if (REVIEW_LIST_KEYS.some(key => params.has(key))) return <Navigate to={`/reviews${search}`} replace />;
  return <Dashboard />;
}
