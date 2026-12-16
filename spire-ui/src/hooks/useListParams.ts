import { useEffect, useState } from 'react';
import { useSearchParams } from 'react-router';

/** Rows a page of a server-paged list holds. */
export const PAGE_SIZE = 50;

export interface ListParams<F extends string> {
  filter: F;
  /** The search, trimmed; empty means none. */
  q: string;
  /** The first row of the page, counted from 0. */
  offset: number;
  archived: boolean;
  /** The one repository shown (`?repo=`), or empty for all. */
  repo: string;
  setFilter: (filter: F) => void;
  setQuery: (q: string) => void;
  setOffset: (offset: number) => void;
  setArchived: (on: boolean) => void;
  setRepo: (repo: string) => void;
  /** Moves a page that is past the end of `total` rows back onto the list. */
  clampTo: (total: number) => void;
}

interface ListParamsOptions<F extends string> {
  filters: readonly F[];
  fallback: F;
  /** Other URL keys a new filter, search or archive choice clears, such as an open panel's. */
  resetKeys?: readonly string[];
}

/**
 * A list's filter, search and page, kept in the URL so Back and a shared link land on the same rows. The page is
 * 1-based in the URL and an offset here; a default value is left out of the URL. A new filter, search, repository or archive choice
 * starts at page 1. A page change is a history entry; a search keystroke and a clamp replace the current one.
 */
export function useListParams<F extends string>({ filters, fallback, resetKeys = [] }: ListParamsOptions<F>): ListParams<F> {
  const [params, setParams] = useSearchParams();
  const asked = params.get('filter');
  const filter = filters.find((f) => f === asked) ?? fallback;
  const pageNumber = Number(params.get('page'));
  const offset = Number.isInteger(pageNumber) && pageNumber > 1 ? (pageNumber - 1) * PAGE_SIZE : 0;

  function change(edit: (next: URLSearchParams) => void, replace: boolean, restart: boolean) {
    const next = new URLSearchParams(params);
    edit(next);
    if (restart) {
      next.delete('page');
      resetKeys.forEach((key) => next.delete(key));
    }
    setParams(next, { replace });
  }
  const put = (next: URLSearchParams, key: string, value: string | null) => (value ? next.set(key, value) : next.delete(key));

  return {
    filter,
    q: (params.get('q') ?? '').trim(),
    offset,
    archived: params.get('archived') === '1',
    repo: params.get('repo') ?? '',
    setFilter: (f) => change((next) => put(next, 'filter', f === fallback ? null : f), false, true),
    setQuery: (q) => change((next) => put(next, 'q', q.trim() || null), true, true),
    setOffset: (o) => change((next) => put(next, 'page', o > 0 ? String(Math.floor(o / PAGE_SIZE) + 1) : null), false, false),
    setArchived: (on) => change((next) => put(next, 'archived', on ? '1' : null), false, true),
    setRepo: (repo) => change((next) => put(next, 'repo', repo || null), false, true),
    clampTo: (total) => {
      if (offset === 0 || offset < total) return;
      const last = total === 0 ? 0 : Math.floor((total - 1) / PAGE_SIZE) * PAGE_SIZE;
      change((next) => put(next, 'page', last > 0 ? String(last / PAGE_SIZE + 1) : null), true, false);
    },
  };
}

/** `value`, once it has stopped changing for `ms`: a search waits for the typing to pause. */
export function useDebounced<T>(value: T, ms: number): T {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setSettled(value), ms);
    return () => clearTimeout(timer);
  }, [value, ms]);
  return settled;
}
