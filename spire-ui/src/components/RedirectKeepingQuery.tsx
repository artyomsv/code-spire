import { Navigate, useLocation } from 'react-router';

/**
 * A route that moved. `Navigate` alone drops the query, and the query is load-bearing here: the
 * attention panel deep-links to one record with `?edit=<id>`, which the settings screens consume
 * through `useEditDeepLink`. `replace` keeps the dead address out of history so Back does not walk
 * into a second redirect. `to` may name parameters of its own (`?tab=…`); they are added to the query.
 */
export default function RedirectKeepingQuery({ to }: { to: string }) {
  const { search } = useLocation();
  const [pathname, own] = to.split('?');
  if (!own) return <Navigate to={{ pathname, search }} replace />;
  const params = new URLSearchParams(search);
  new URLSearchParams(own).forEach((value, name) => params.set(name, value));
  return <Navigate to={{ pathname, search: `?${params}` }} replace />;
}
